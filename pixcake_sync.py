import argparse
import base64
import hashlib
import json
import os
import re
import shutil
import sqlite3
import subprocess
import sys
import tempfile
from contextlib import closing
from datetime import datetime, timezone
from pathlib import Path, PurePosixPath, PureWindowsPath
from uuid import uuid4

FORMAT = 'pixcake-local-project-v1'
INDEX_RELATIVES = ('db/personal/user-base.db', 'db/user-base.db')
PATH_FIELDS = {
    'thumbnail': {
        'originalImagePath': 'original',
        'thumbnailImagePath': 'attachment',
        'smallOriginPath': 'attachment',
    },
    'sub_thumbnail': {'originalImagePath': 'original'},
    'thumb_opt_record': {'presetJsonPath': 'attachment', 'paletteJsonPath': 'attachment'},
    'thumb_opt_record_bak': {'presetJsonPath': 'attachment', 'paletteJsonPath': 'attachment'},
    'cloud_preset_record_v2': {'presetJsonPath': 'attachment', 'paletteJsonPath': 'attachment'},
    'scene_enhance_cache': {'cachePath': 'attachment'},
}
# Verified conflict-check tables in user-base.db: (table_name, id_column)
CONFLICT_TABLES = (
    ('project', 'id'),
    ('recycle_bin_project', 'id'),
    ('cloudTrash', 'id'),
    ('craft_project', 'projectId'),
    ('scene_enhance_project', 'localProjectId'),
    ('cheese_project_map', 'projectId'),
    ('typeset', 'projectId'),
    ('camera_custom_name', 'projectId'),
)
# Tables in project.db that may hold historical-only attachment paths (archived on exit)
NON_FATAL_ATTACHMENT_TABLES = {'thumb_opt_record_bak'}
SQL_IDENT_RE = re.compile(r'^[A-Za-z_][A-Za-z0-9_]*$')
ACCOUNT_RE = re.compile(r'^user_(\d+)$')


def default_data_dir():
    if sys.platform == 'darwin':
        return Path.home() / 'Library/Application Support/PixCake-qt_pro'
    if os.name == 'nt':
        return Path(os.environ.get('APPDATA', Path.home())) / 'PixCake-qt_pro'
    return Path.home() / 'PixCake-qt_pro'


def read_db(path):
    return closing(sqlite3.connect(path.resolve().as_uri() + '?mode=ro', uri=True, timeout=5))


def safe_ident(name):
    if not isinstance(name, str) or not SQL_IDENT_RE.fullmatch(name):
        raise ValueError(f'非法的 SQL 标识符：{name!r}')
    return name


def projects(data):
    seen = set()
    db_root = data / 'db'
    if not db_root.is_dir():
        return
    for user in sorted(db_root.glob('user_*')):
        for relative in INDEX_RELATIVES:
            index = user / relative
            if not index.is_file():
                continue
            with read_db(index) as database:
                database.row_factory = sqlite3.Row
                columns = {row[1] for row in database.execute('PRAGMA table_info(project)')}
                if not {'id', 'name', 'disable', 'cloudProjectType'} <= columns:
                    continue
                for row in database.execute('SELECT * FROM project WHERE disable=0 AND cloudProjectType=-1'):
                    folder = user / f"project_{int(row['id'])}"
                    if folder not in seen:
                        seen.add(folder)
                        yield index, folder, dict(row)


def ensure_closed():
    if os.name == 'nt':
        output = subprocess.check_output(
            ['tasklist.exe', '/FI', 'IMAGENAME eq pixcake.exe', '/FO', 'CSV', '/NH']
        )
        if b'"pixcake.exe",' in output.lower():
            raise ValueError('请先正常退出像素蛋糕，再执行此操作。')
    elif sys.platform == 'darwin':
        for proc_name in ('pixcake', 'pix-worker'):
            result = subprocess.run(
                ['pgrep', '-x', proc_name],
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                check=False,
            )
            if result.returncode == 0:
                raise ValueError('请先正常退出像素蛋糕（Cmd+Q），再执行此操作。')


def check_db(database):
    if database.execute('PRAGMA quick_check').fetchall() != [('ok',)]:
        raise ValueError('数据库完整性检查失败。')


def reject_link(path):
    if path.is_symlink() or getattr(path.lstat(), 'st_file_attributes', 0) & 1024:
        raise ValueError(f'快照不接受文件链接或重解析点：{path}')


def safe_rel_posix(rel):
    pure = PurePosixPath(rel)
    if pure.is_absolute() or not pure.parts or '..' in pure.parts or '.' in pure.parts:
        raise ValueError(f'非法相对路径：{rel!r}')
    return pure.as_posix()


def backup_sqlite(source_path, destination_path):
    reject_link(source_path)
    destination_path.parent.mkdir(parents=True, exist_ok=True)
    with read_db(source_path) as origin, closing(sqlite3.connect(destination_path)) as copy:
        origin.backup(copy)
        copy.execute('PRAGMA journal_mode=DELETE')
        check_db(copy)


def copy_project(source, target):
    reject_link(source)
    target.mkdir()
    for child in sorted(source.iterdir()):
        reject_link(child)
        destination = target / child.name
        if child.is_dir():
            copy_project(child, destination)
        elif child.suffix.lower() == '.db':
            backup_sqlite(child, destination)
        elif child.is_file() and not re.search(r'\.db-(wal|shm|journal)$', child.name, re.I):
            shutil.copy2(child, destination)


def map_windows_path(win_path_str, mappings, *, require_file=False, require_dir=False):
    if not win_path_str:
        return None
    path = PureWindowsPath(win_path_str)
    if not path.is_absolute():
        return None
    for prefix, destination in mappings:
        if path.is_relative_to(prefix):
            parts = path.relative_to(prefix).parts
            if '..' in parts:
                continue
            candidate = destination.joinpath(*parts)
            if require_file and not candidate.is_file():
                continue
            if require_dir and not candidate.is_dir():
                continue
            return candidate
    return None


def resolve_export_source(value, mappings):
    if os.name == 'nt':
        direct = Path(value)
        if direct.is_absolute() and direct.is_file():
            return direct
    mapped = map_windows_path(value, mappings, require_file=True)
    if mapped is not None:
        return mapped
    direct = Path(value)
    if direct.is_absolute() and direct.is_file():
        return direct
    return None


def extract_workspace_relative(path_str, account, project_id):
    if not path_str:
        return None
    normalized = path_str.replace('\\', '/')
    marker = f'project/{account}/{project_id}/'
    idx = normalized.lower().find(marker.lower())
    if idx < 0:
        return None
    rel = normalized[idx + len(marker):].lstrip('/')
    try:
        return safe_rel_posix(rel)
    except ValueError:
        return None


def infer_workspace_roots(data, references, mappings, explicit_workspace=None):
    roots = []
    if explicit_workspace is not None:
        roots.append(explicit_workspace.resolve())
    for entry in references:
        win_path = entry.get('windows_path') or ''
        normalized = win_path.replace('\\', '/')
        match = re.search(r'^(.*?)/project/user_\d+/\d+/', normalized, re.I)
        if match:
            prefix_str = match.group(1)
            mapped = map_windows_path(prefix_str, mappings, require_dir=True)
            if mapped is not None and mapped not in roots:
                roots.append(mapped)
            elif os.name == 'nt' and Path(prefix_str).is_dir():
                p = Path(prefix_str).resolve()
                if p not in roots:
                    roots.append(p)
    if (data / 'project').is_dir() and data.resolve() not in roots:
        roots.append(data.resolve())
    return roots


def collect_assets(stage, include_originals, mappings=()):
    references, copied = [], {}
    with read_db(stage / 'project/project.db') as database:
        for table, fields in PATH_FIELDS.items():
            safe_ident(table)
            columns = {row[1] for row in database.execute(f'PRAGMA table_info("{table}")')}
            for field, kind in fields.items():
                safe_ident(field)
                if field not in columns:
                    continue
                sql = f'SELECT DISTINCT "{field}" FROM "{table}" WHERE typeof("{field}")=? AND "{field}" != ?'
                for value, in database.execute(sql, ('text', '')):
                    entry = {'table': table, 'field': field, 'kind': kind, 'windows_path': value}
                    if kind == 'original' and not include_originals:
                        entry['state'] = 'reference'
                    else:
                        source = resolve_export_source(value, mappings)
                        if source is None:
                            entry['state'] = 'missing'
                        else:
                            reject_link(source)
                            key = (kind, source.resolve())
                            if key not in copied:
                                suffix = source.suffix if re.fullmatch(r'\.[a-zA-Z0-9]{1,12}', source.suffix) else ''
                                folder = 'originals' if kind == 'original' else 'attachments'
                                relative = f'{folder}/{len(copied) + 1:08d}{suffix}'
                                destination = stage / relative
                                destination.parent.mkdir(exist_ok=True)
                                shutil.copy2(source, destination)
                                copied[key] = relative
                            entry.update(state='copied', file=copied[key])
                    references.append(entry)
    return references


def collect_workspace_assets(stage, row, account, project_id, workspace_roots):
    """Collect lightweight workspace assets (albumnThumbnail, opt_record archive, face icons)."""
    assets = []
    seen = set()
    proj_rel_prefix = f'project/{account}/{project_id}/'

    def try_copy(rel_under_project, kind):
        rel_under_project = safe_rel_posix(rel_under_project)
        if rel_under_project in seen:
            return
        for ws_root in workspace_roots:
            src = ws_root / 'project' / account / str(project_id) / rel_under_project
            if src.is_file():
                reject_link(src)
                snap_rel = f'workspace/{rel_under_project}'
                dst = stage / snap_rel
                dst.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(src, dst)
                seen.add(rel_under_project)
                assets.append({'kind': kind, 'relative': rel_under_project, 'file': snap_rel})
                return

    # 1. Cover thumbnails referenced by project.projectIcon
    project_icon = row.get('projectIcon')
    if isinstance(project_icon, str) and project_icon.strip():
        for item in project_icon.split(','):
            item = item.strip().replace('\\', '/')
            if item.lower().startswith(proj_rel_prefix.lower()):
                try_copy(item[len(proj_rel_prefix):], 'album_thumbnail')

    # 2. Face cluster icons referenced by fr_cluster2thumb.icon
    with read_db(stage / 'project/project.db') as database:
        cols = {r[1] for r in database.execute('PRAGMA table_info("fr_cluster2thumb")')}
        if 'icon' in cols:
            for (icon_val,) in database.execute(
                'SELECT DISTINCT "icon" FROM "fr_cluster2thumb" WHERE typeof("icon")=? AND "icon" != ?',
                ('text', ''),
            ):
                norm = icon_val.strip().replace('\\', '/')
                if norm.lower().startswith(proj_rel_prefix.lower()):
                    try_copy(norm[len(proj_rel_prefix):], 'face_icon')

    # 3. Historical opt_record archive zips (small compressed archives created by PixCake on exit)
    for ws_root in workspace_roots:
        archive_dir = ws_root / 'project' / account / str(project_id) / 'archive'
        if archive_dir.is_dir():
            for arc in sorted(archive_dir.rglob('*.zip')):
                if arc.is_file():
                    rel = arc.relative_to(ws_root / 'project' / account / str(project_id)).as_posix()
                    try_copy(rel, 'opt_archive')
            break

    return assets


def file_checks(root):
    files = {}
    for path in sorted(root.rglob('*')):
        reject_link(path)
        relative = path.relative_to(root).as_posix()
        if not path.is_file() or relative == 'manifest.json':
            continue
        digest = hashlib.sha256()
        with path.open('rb') as source:
            for chunk in iter(lambda: source.read(1024 * 1024), b''):
                digest.update(chunk)
        files[relative] = {'bytes': path.stat().st_size, 'sha256': digest.hexdigest()}
    return files


def write_json(path, value, *, overwrite=False):
    def encode_binary(item):
        if isinstance(item, bytes):
            return {'base64': base64.b64encode(item).decode('ascii')}
        raise TypeError(f'Unexpected value: {type(item)}')

    mode = 'w' if overwrite else 'x'
    with path.open(mode, encoding='utf-8', newline='\n') as output:
        json.dump(value, output, ensure_ascii=False, indent=2, allow_nan=False, default=encode_binary)
        output.write('\n')


def decode_index_row(raw_row):
    decoded = {}
    for key, value in raw_row.items():
        if isinstance(value, dict) and set(value.keys()) == {'base64'} and isinstance(value['base64'], str):
            decoded[key] = base64.b64decode(value['base64'])
        else:
            decoded[key] = value
    return decoded


def export_project(
    data,
    project_id,
    account,
    output,
    include_originals,
    before_publish=None,
    mappings=(),
    workspace=None,
):
    matches = [
        (index, folder, row)
        for index, folder, row in projects(data)
        if row['id'] == project_id and (not account or folder.parent.name == account)
    ]
    if len(matches) != 1:
        raise ValueError('项目不存在或编号不唯一。请核对项目编号，必要时用 --account 指定账号。')
    index, folder, row = matches[0]
    if not (folder / 'project.db').is_file():
        raise ValueError('该项目的项目数据库缺失。')
    output = output.resolve()
    if output.is_relative_to(data.resolve()):
        raise ValueError('请选择像素蛋糕数据目录以外的输出位置。')
    output.mkdir(parents=True, exist_ok=True)
    timestamp = datetime.now(timezone.utc)
    final = output / f'pixcake-{project_id}-{timestamp:%Y%m%dT%H%M%SZ}-{uuid4().hex[:8]}'
    with tempfile.TemporaryDirectory(prefix='.pixcake-', dir=output) as temporary:
        stage = Path(temporary) / 'snapshot'
        stage.mkdir()
        copy_project(folder, stage / 'project')
        refs = collect_assets(stage, include_originals, mappings=mappings)
        ws_roots = infer_workspace_roots(data, refs, mappings, explicit_workspace=workspace)
        ws_assets = collect_workspace_assets(stage, row, folder.parent.name, project_id, ws_roots)
        write_json(stage / 'index-row.json', row)
        manifest = {
            'format': FORMAT,
            'created_utc': timestamp.isoformat(),
            'source_os': 'windows',
            'project_id': project_id,
            'account': folder.parent.name,
            'source_index': index.relative_to(folder.parent).as_posix(),
            'app_version': row.get('appVersion'),
            'path_references': refs,
            'files': file_checks(stage),
        }
        if ws_assets:
            manifest['workspace_assets'] = ws_assets
        write_json(stage / 'manifest.json', manifest)
        if before_publish is not None:
            before_publish()
        stage.rename(final)
    missing_active = sum(
        ref['state'] == 'missing' and ref['table'] not in NON_FATAL_ATTACHMENT_TABLES for ref in refs
    )
    missing_hist = sum(
        ref['state'] == 'missing' and ref['table'] in NON_FATAL_ATTACHMENT_TABLES for ref in refs
    )
    return final, missing_active, missing_hist


def verify(root):
    reject_link(root)
    manifest_file = root / 'manifest.json'
    reject_link(manifest_file)
    manifest = json.loads(manifest_file.read_text(encoding='utf-8'))
    if manifest['format'] != FORMAT:
        raise ValueError('无法识别快照格式。')
    files = file_checks(root)
    if not {'index-row.json', 'project/project.db'} <= files.keys() or files != manifest['files']:
        raise ValueError('快照文件清单或 SHA-256 校验不匹配。')
    for entry in manifest['path_references']:
        if entry['state'] == 'copied' and entry.get('file') not in files:
            raise ValueError('清单引用的资产不在快照内。')
    for asset in manifest.get('workspace_assets', []):
        if asset.get('file') not in files:
            raise ValueError('清单引用的工作区资产不在快照内。')
        safe_rel_posix(asset['relative'])
    return manifest


def mapped_path(root, entry, mappings):
    if entry['state'] == 'copied':
        return root / entry['file']
    return map_windows_path(entry['windows_path'], mappings, require_file=True)


def parse_account_uid(account):
    match = ACCOUNT_RE.fullmatch(account or '')
    if not match:
        raise ValueError(f'无效的账号目录名：{account!r}')
    return int(match.group(1))


def find_target_index(data, account):
    user_dir = data / 'db' / account
    for relative in INDEX_RELATIVES:
        candidate = user_dir / relative
        if candidate.is_file():
            return candidate
    return None


def check_target_conflicts(index_db, data, workspace_root, account, project_id):
    conflicts = []
    project_db_dir = data / 'db' / account / f'project_{project_id}'
    workspace_project_dir = workspace_root / 'project' / account / str(project_id)
    if project_db_dir.exists() or project_db_dir.is_symlink():
        conflicts.append(f'项目数据库目录已存在：{project_db_dir}')
    if workspace_project_dir.exists() or workspace_project_dir.is_symlink():
        conflicts.append(f'工作区项目目录已存在：{workspace_project_dir}')
    if index_db is not None and index_db.is_file():
        with read_db(index_db) as database:
            existing_tables = {
                r[0] for r in database.execute("SELECT name FROM sqlite_master WHERE type='table'")
            }
            for table, id_col in CONFLICT_TABLES:
                safe_ident(table)
                safe_ident(id_col)
                if table not in existing_tables:
                    continue
                cols = {r[1] for r in database.execute(f'PRAGMA table_info("{table}")')}
                if id_col not in cols:
                    continue
                hit = database.execute(
                    f'SELECT 1 FROM "{table}" WHERE "{id_col}"=? LIMIT 1', (project_id,)
                ).fetchone()
                if hit is not None:
                    conflicts.append(f'索引库表 {table}.{id_col} 中已存在项目 {project_id}')
    return conflicts


def split_project_paths(raw_path, known_win_paths):
    """Split comma-separated Windows paths in project.path, preferring exact matches against known paths."""
    if not raw_path:
        return []
    if not known_win_paths:
        return [p for p in raw_path.split(',') if p]
    ordered = sorted(known_win_paths, key=len, reverse=True)
    result = []
    pos = 0
    total = len(raw_path)
    while pos < total:
        matched = None
        for candidate in ordered:
            if raw_path.startswith(candidate, pos):
                end = pos + len(candidate)
                if end == total or raw_path[end] == ',':
                    matched = candidate
                    pos = end + 1 if end < total else end
                    break
        if matched is not None:
            result.append(matched)
        else:
            comma = raw_path.find(',', pos)
            if comma < 0:
                token = raw_path[pos:]
                pos = total
            else:
                token = raw_path[pos:comma]
                pos = comma + 1
            if token:
                result.append(token)
    return result


def plan_attachment_target(entry, root, workspace_project_dir, account, project_id, mappings):
    """Decide source file (if available) and Mac workspace destination path for an attachment entry."""
    win_path = entry['windows_path']
    ws_rel = extract_workspace_relative(win_path, account, project_id)
    source = None
    if entry['state'] == 'copied':
        source = root / entry['file']
    else:
        source = map_windows_path(win_path, mappings, require_file=True)

    if ws_rel is not None:
        destination = workspace_project_dir / ws_rel
    elif entry['state'] == 'copied':
        destination = workspace_project_dir / 'imported_attachments' / Path(entry['file']).name
    elif source is not None:
        digest = hashlib.sha256(win_path.encode('utf-8')).hexdigest()[:16]
        destination = workspace_project_dir / 'imported_attachments' / f'{digest}_{source.name}'
    else:
        destination = None
    return source, destination


def transform_index_row(
    raw_row,
    target_columns,
    account,
    project_id,
    ori_map,
    mappings,
    available_album_thumbs,
):
    row = decode_index_row(raw_row)
    target_uid = parse_account_uid(account)
    row['id'] = project_id
    row['userId'] = target_uid

    index_path_report = {'path_mapped': 0, 'path_unmapped': 0, 'fields': {}}

    # 1. project.path (comma-separated original image paths)
    raw_path = row.get('path')
    if isinstance(raw_path, str) and raw_path:
        tokens = split_project_paths(raw_path, set(ori_map.keys()))
        mapped_tokens = []
        for token in tokens:
            if token in ori_map:
                mapped_tokens.append(ori_map[token])
                index_path_report['path_mapped'] += 1
            else:
                cand = map_windows_path(token, mappings, require_file=True)
                if cand is not None:
                    mapped_tokens.append(str(cand))
                    index_path_report['path_mapped'] += 1
                else:
                    index_path_report['path_unmapped'] += 1
        row['path'] = ','.join(mapped_tokens) if mapped_tokens else None

    # 2. project.lastSelectImagePath
    last_sel = row.get('lastSelectImagePath')
    if isinstance(last_sel, str) and last_sel:
        if last_sel in ori_map:
            row['lastSelectImagePath'] = ori_map[last_sel]
            index_path_report['fields']['lastSelectImagePath'] = 'mapped'
        else:
            cand = map_windows_path(last_sel, mappings, require_file=True)
            if cand is not None:
                row['lastSelectImagePath'] = str(cand)
                index_path_report['fields']['lastSelectImagePath'] = 'mapped'
            else:
                row['lastSelectImagePath'] = None
                index_path_report['fields']['lastSelectImagePath'] = 'cleared_unmapped'

    # 3. project.temporaryStoragePath (export target folder; clear if Windows path doesn't map on Mac)
    temp_path = row.get('temporaryStoragePath')
    if isinstance(temp_path, str) and temp_path:
        cand = map_windows_path(temp_path, mappings, require_dir=True)
        if cand is not None:
            row['temporaryStoragePath'] = str(cand)
            index_path_report['fields']['temporaryStoragePath'] = 'mapped'
        else:
            row['temporaryStoragePath'] = None
            index_path_report['fields']['temporaryStoragePath'] = 'cleared_unmapped'

    # 4. project.projectIcon (relative workspace paths: project/user_<uid>/<pid>/albumnThumbnail/...)
    icon_val = row.get('projectIcon')
    if isinstance(icon_val, str) and icon_val.strip():
        kept_icons = []
        for item in icon_val.split(','):
            item = item.strip().replace('\\', '/')
            rel = extract_workspace_relative(item, account, project_id)
            if rel is not None and rel in available_album_thumbs:
                kept_icons.append(f'project/{account}/{project_id}/{rel}')
        if kept_icons:
            row['projectIcon'] = ','.join(kept_icons)
            index_path_report['fields']['projectIcon'] = f'preserved ({len(kept_icons)})'
        else:
            row['projectIcon'] = ''
            index_path_report['fields']['projectIcon'] = 'cleared_missing_files'

    dropped_cols = sorted(set(row.keys()) - set(target_columns))
    filtered_row = {col: row[col] for col in target_columns if col in row}
    return filtered_row, dropped_cols, index_path_report


def update_derived_thumbnail_fields(database, project_id, ori_map, mappings):
    """Rewrite thumbnail.extendId and thumbnail.importParentPath to match mapped Mac paths."""
    columns = {r[1] for r in database.execute('PRAGMA table_info("thumbnail")')}
    stats = {'extendId_updated': 0, 'importParentPath_updated': 0}

    if 'extendId' in columns:
        for old_ori, new_ori in ori_map.items():
            old_ext = f'{old_ori}_{project_id}'
            new_ext = f'{new_ori}_{project_id}'
            cur = database.execute(
                'UPDATE "thumbnail" SET "extendId"=? WHERE "extendId"=?',
                (new_ext, old_ext),
            )
            stats['extendId_updated'] += cur.rowcount

    if 'importParentPath' in columns:
        parent_map = {}
        for old_ori, new_ori in ori_map.items():
            old_parent = str(PureWindowsPath(old_ori).parent).replace('\\', '/')
            parent_map[old_parent] = str(Path(new_ori).parent)
        distinct_parents = [
            r[0]
            for r in database.execute(
                'SELECT DISTINCT "importParentPath" FROM "thumbnail" '
                'WHERE typeof("importParentPath")=? AND "importParentPath" != ?',
                ('text', ''),
            )
        ]
        for raw_parent in distinct_parents:
            norm_parent = raw_parent.replace('\\', '/').rstrip('/')
            target_parent = parent_map.get(norm_parent)
            if target_parent is None:
                cand = map_windows_path(raw_parent, mappings, require_dir=True)
                if cand is not None:
                    target_parent = str(cand)
            if target_parent is not None:
                cur = database.execute(
                    'UPDATE "thumbnail" SET "importParentPath"=? WHERE "importParentPath"=?',
                    (target_parent, raw_parent),
                )
                stats['importParentPath_updated'] += cur.rowcount

    return stats


def stage_project(root, output, mappings):
    manifest = verify(root)
    if output.exists() or output.is_symlink():
        raise ValueError('请选择尚不存在的暂存目录。')
    root, output = root.resolve(), output.resolve()
    if output.is_relative_to(root):
        raise ValueError('暂存目录必须位于快照以外。')
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='.pixcake-stage-', dir=output.parent) as temporary:
        stage = Path(temporary) / 'project'
        shutil.copytree(root / 'project', stage)
        resolved, unresolved = [], []
        ori_map = {}
        with closing(sqlite3.connect(stage / 'project.db')) as database, database:
            for entry in manifest['path_references']:
                table, field = entry['table'], entry['field']
                if PATH_FIELDS.get(table, {}).get(field) != entry['kind']:
                    raise ValueError('快照包含未知的路径字段。')
                safe_ident(table)
                safe_ident(field)
                target = mapped_path(root, entry, mappings)
                if target is None:
                    unresolved.append(entry)
                    continue
                update = f'UPDATE "{table}" SET "{field}"=? WHERE "{field}"=?'
                result = database.execute(update, (str(target), entry['windows_path']))
                if result.rowcount == 0:
                    raise ValueError(f'路径字段与快照不匹配：{table}.{field}')
                if table == 'thumbnail' and field == 'originalImagePath':
                    ori_map[entry['windows_path']] = str(target)
                resolved.append({**entry, 'target': str(target)})
            derived = update_derived_thumbnail_fields(database, int(manifest['project_id']), ori_map, mappings)
            check_db(database)
        write_json(
            stage / 'path-report.json',
            {'resolved': resolved, 'unresolved': unresolved, 'derived': derived},
        )
        stage.rename(output)
    return len(resolved), len(unresolved)


def inspect_snapshot(root, data, mappings, account=None, workspace=None):
    root = root.resolve()
    manifest = verify(root)
    raw_row = json.loads((root / 'index-row.json').read_text(encoding='utf-8'))
    project_id = int(manifest['project_id'])
    if int(raw_row.get('id', -1)) != project_id:
        raise ValueError('manifest.json 与 index-row.json 中的项目编号不一致。')

    source_account = manifest['account']
    target_account = account or source_account
    parse_account_uid(target_account)
    data = data.resolve()
    workspace_root = workspace.resolve() if workspace is not None else data
    index_db = find_target_index(data, target_account)

    blockers = []
    warnings = []

    if raw_row.get('cloudProjectType') != -1:
        blockers.append(f"该项目不是本地项目（cloudProjectType={raw_row.get('cloudProjectType')}）。")
    if raw_row.get('disable') not in (0, False, None):
        blockers.append(f"该项目已被禁用/删除（disable={raw_row.get('disable')}）。")
    if target_account != source_account:
        blockers.append(
            f'目标账号 ({target_account}) 与快照源账号 ({source_account}) 不一致；当前仅支持同账号迁移。'
        )
    if index_db is None:
        blockers.append(f'在目标数据目录中找不到账号 {target_account} 的索引库：{data / "db" / target_account}')

    conflicts = check_target_conflicts(index_db, data, workspace_root, target_account, project_id)
    blockers.extend(conflicts)

    target_columns = []
    dropped_columns = []
    if index_db is not None:
        with read_db(index_db) as database:
            target_columns = [r[1] for r in database.execute('PRAGMA table_info(project)')]
            if not {'id', 'userId', 'name', 'disable', 'cloudProjectType'} <= set(target_columns):
                blockers.append('目标索引库缺少必需的 project 表字段。')
            dropped_columns = sorted(set(raw_row.keys()) - set(target_columns))
            if dropped_columns:
                warnings.append(f'目标索引库不含以下源字段，导入时将忽略：{", ".join(dropped_columns)}')

    with read_db(root / 'project/project.db') as pdb:
        check_db(pdb)
        thumb_count = pdb.execute('SELECT count(*) FROM thumbnail').fetchone()[0]
        star_count = pdb.execute('SELECT count(*) FROM thumbnail WHERE starLevel > 0').fetchone()[0]
        opt_count = pdb.execute('SELECT count(*) FROM thumb_opt_record').fetchone()[0]
        pcd_count = pdb.execute('SELECT count(*) FROM presets_config_detail').fetchone()[0]

    workspace_project_dir = workspace_root / 'project' / target_account / str(project_id)
    originals_resolved, originals_missing = [], []
    active_att_resolved, active_att_missing = [], []
    hist_att_resolved, hist_att_missing = [], []
    ori_map = {}

    for entry in manifest['path_references']:
        table, field, kind = entry['table'], entry['field'], entry['kind']
        if PATH_FIELDS.get(table, {}).get(field) != kind:
            raise ValueError(f'快照包含未知的路径字段：{table}.{field}')
        if kind == 'original':
            if entry['state'] == 'copied':
                target = workspace_project_dir / 'imported_originals' / Path(entry['file']).name
                originals_resolved.append({**entry, 'source': str(root / entry['file']), 'target': str(target)})
                if table == 'thumbnail' and field == 'originalImagePath':
                    ori_map[entry['windows_path']] = str(target)
            else:
                mapped = map_windows_path(entry['windows_path'], mappings, require_file=True)
                if mapped is not None:
                    originals_resolved.append({**entry, 'target': str(mapped)})
                    if table == 'thumbnail' and field == 'originalImagePath':
                        ori_map[entry['windows_path']] = str(mapped)
                else:
                    originals_missing.append(entry)
        else:
            source, destination = plan_attachment_target(
                entry, root, workspace_project_dir, target_account, project_id, mappings
            )
            is_hist = table in NON_FATAL_ATTACHMENT_TABLES
            if source is not None and destination is not None:
                rec = {**entry, 'source': str(source), 'target': str(destination)}
                (hist_att_resolved if is_hist else active_att_resolved).append(rec)
            else:
                rec = {**entry, 'target': str(destination) if destination is not None else None}
                (hist_att_missing if is_hist else active_att_missing).append(rec)

    if originals_missing:
        blockers.append(
            f'有 {len(originals_missing)} 条原图引用未找到本机文件（请提供 --map 或使用 --allow-missing）。'
        )
    if active_att_missing:
        blockers.append(
            f'有 {len(active_att_missing)} 条当前编辑记录附件缺失（请检查工作区映射或使用 --allow-missing）。'
        )
    if hist_att_missing:
        warnings.append(
            f'有 {len(hist_att_missing)} 条历史备份记录（thumb_opt_record_bak）原文件已归档或不在盘上，不影响打开和继续编辑。'
        )

    ws_assets = manifest.get('workspace_assets', [])
    available_album_thumbs = {
        a['relative'] for a in ws_assets if a.get('kind') == 'album_thumbnail'
    }
    # Also check if projectIcon files can be discovered via --map when importing older v1 snapshots
    if not available_album_thumbs and isinstance(raw_row.get('projectIcon'), str):
        for item in raw_row['projectIcon'].split(','):
            rel = extract_workspace_relative(item.strip(), target_account, project_id)
            if rel is not None:
                for _, dest in mappings:
                    cand = dest / 'project' / target_account / str(project_id) / rel
                    if cand.is_file():
                        available_album_thumbs.add(rel)
                        break

    _, _, index_path_report = transform_index_row(
        raw_row,
        target_columns or list(raw_row.keys()),
        target_account,
        project_id,
        ori_map,
        mappings,
        available_album_thumbs,
    )

    return {
        'snapshot': str(root),
        'format': manifest['format'],
        'project_id': project_id,
        'project_name': raw_row.get('name'),
        'source_account': source_account,
        'target_account': target_account,
        'source_app_version': raw_row.get('appVersion'),
        'cloud_project_type': raw_row.get('cloudProjectType'),
        'counts': {
            'thumbnails': thumb_count,
            'starred': star_count,
            'active_opt_records': opt_count,
            'presets_config_detail': pcd_count,
            'originals_resolved': len(originals_resolved),
            'originals_missing': len(originals_missing),
            'active_attachments_resolved': len(active_att_resolved),
            'active_attachments_missing': len(active_att_missing),
            'history_attachments_resolved': len(hist_att_resolved),
            'history_attachments_missing': len(hist_att_missing),
            'workspace_assets': len(ws_assets),
        },
        'targets': {
            'data_dir': str(data),
            'workspace_root': str(workspace_root),
            'index_db': str(index_db) if index_db else None,
            'project_db_dir': str(data / 'db' / target_account / f'project_{project_id}'),
            'workspace_project_dir': str(workspace_project_dir),
        },
        'schema': {
            'dropped_source_columns': dropped_columns,
        },
        'index_paths': index_path_report,
        'missing_originals_sample': [e['windows_path'] for e in originals_missing[:5]],
        'missing_active_attachments_sample': [e['windows_path'] for e in active_att_missing[:5]],
        'ready': len(blockers) == 0,
        'blockers': blockers,
        'warnings': warnings,
        '_internal': {
            'manifest': manifest,
            'raw_row': raw_row,
            'target_columns': target_columns,
            'originals_resolved': originals_resolved,
            'originals_missing': originals_missing,
            'active_att_resolved': active_att_resolved,
            'active_att_missing': active_att_missing,
            'hist_att_resolved': hist_att_resolved,
            'hist_att_missing': hist_att_missing,
            'ori_map': ori_map,
            'available_album_thumbs': available_album_thumbs,
        },
    }


def _cleanup_created_dir(path):
    if path and path.exists() and not path.is_symlink():
        shutil.rmtree(path)


def rollback_import(journal_dir, check_closed=ensure_closed):
    journal_dir = Path(journal_dir).resolve()
    state_file = journal_dir / 'state.json'
    if not state_file.is_file():
        raise ValueError(f'找不到导入状态文件：{state_file}')
    state = json.loads(state_file.read_text(encoding='utf-8'))
    if state.get('status') == 'rolled_back':
        return state

    check_closed()
    index_db = Path(state['index_db'])
    project_id = int(state['project_id'])
    project_db_dir = Path(state['project_db_dir'])
    workspace_project_dir = Path(state['workspace_project_dir'])

    if index_db.is_file() and (
        state.get('registered_in_index') or state.get('status') in {'registering', 'committed'}
    ):
        with closing(sqlite3.connect(index_db, timeout=10)) as database:
            database.execute('BEGIN IMMEDIATE')
            try:
                database.execute('DELETE FROM "project" WHERE "id"=?', (project_id,))
                check_db(database)
                database.commit()
            except Exception:
                database.rollback()
                raise

    if state.get('created_project_dir'):
        _cleanup_created_dir(project_db_dir)
    if state.get('created_workspace_dir'):
        _cleanup_created_dir(workspace_project_dir)

    state['status'] = 'rolled_back'
    state['rolled_back_utc'] = datetime.now(timezone.utc).isoformat()
    write_json(state_file, state, overwrite=True)
    return state


def import_snapshot(
    root,
    data,
    mappings,
    *,
    account=None,
    workspace=None,
    apply=False,
    allow_missing=False,
    check_closed=ensure_closed,
    before_commit=None,
    after_commit=None,
):
    report = inspect_snapshot(root, data, mappings, account=account, workspace=workspace)
    internal = report.pop('_internal')

    # Filter blockers if --allow-missing was explicitly requested
    hard_blockers = []
    for msg in report['blockers']:
        if allow_missing and ('未找到本机文件' in msg or '当前编辑记录附件缺失' in msg):
            report['warnings'].append(f'[--allow-missing] {msg}')
        else:
            hard_blockers.append(msg)
    report['blockers'] = hard_blockers
    report['ready'] = len(hard_blockers) == 0

    if not apply:
        report['mode'] = 'dry-run'
        return report

    if hard_blockers:
        raise ValueError('无法执行导入：\n- ' + '\n- '.join(hard_blockers))

    check_closed()

    root = Path(report['snapshot'])
    data = Path(report['targets']['data_dir'])
    workspace_root = Path(report['targets']['workspace_root'])
    index_db = Path(report['targets']['index_db'])
    project_db_dir = Path(report['targets']['project_db_dir'])
    workspace_project_dir = Path(report['targets']['workspace_project_dir'])
    project_id = int(report['project_id'])
    target_account = report['target_account']
    manifest = internal['manifest']

    timestamp = datetime.now(timezone.utc)
    journal_dir = data / '.pixcake-sync/imports' / f'{project_id}-{timestamp:%Y%m%dT%H%M%SZ}-{uuid4().hex[:8]}'
    journal_dir.mkdir(parents=True, exist_ok=False)
    state_file = journal_dir / 'state.json'
    backup_db_path = journal_dir / 'user-base.backup.db'

    state = {
        'status': 'backing_up',
        'created_utc': timestamp.isoformat(),
        'snapshot': str(root),
        'project_id': project_id,
        'project_name': report['project_name'],
        'account': target_account,
        'index_db': str(index_db),
        'index_backup': str(backup_db_path),
        'project_db_dir': str(project_db_dir),
        'workspace_project_dir': str(workspace_project_dir),
        'created_project_dir': False,
        'created_workspace_dir': False,
        'registered_in_index': False,
    }
    write_json(state_file, state, overwrite=True)

    # 1. Consistent SQLite backup of target user-base.db
    backup_sqlite(index_db, backup_db_path)

    # 2. Stage project DB directory & workspace directory cleanly before publishing
    project_db_dir.parent.mkdir(parents=True, exist_ok=True)
    workspace_project_dir.parent.mkdir(parents=True, exist_ok=True)

    staged_db_tmp = tempfile.TemporaryDirectory(prefix='.pixcake-import-db-', dir=project_db_dir.parent)
    staged_ws_tmp = tempfile.TemporaryDirectory(prefix='.pixcake-import-ws-', dir=workspace_project_dir.parent)
    try:
        staged_db_dir = Path(staged_db_tmp.name) / f'project_{project_id}'
        staged_ws_dir = Path(staged_ws_tmp.name) / str(project_id)
        copy_project(root / 'project', staged_db_dir)
        staged_ws_dir.mkdir()

        # Copy workspace_assets (album thumbnails, archives, face icons)
        copied_ws_assets = []
        for asset in manifest.get('workspace_assets', []):
            rel = safe_rel_posix(asset['relative'])
            src = root / asset['file']
            reject_link(src)
            dst = staged_ws_dir / rel
            dst.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(src, dst)
            copied_ws_assets.append({'relative': rel, 'target': str(workspace_project_dir / rel)})

        # Also copy album thumbnails discovered via --map for older v1 snapshots without workspace_assets
        if not manifest.get('workspace_assets') and internal['available_album_thumbs']:
            for rel in sorted(internal['available_album_thumbs']):
                for _, dest in mappings:
                    cand = dest / 'project' / target_account / str(project_id) / rel
                    if cand.is_file():
                        reject_link(cand)
                        dst = staged_ws_dir / rel
                        dst.parent.mkdir(parents=True, exist_ok=True)
                        shutil.copy2(cand, dst)
                        copied_ws_assets.append({'relative': rel, 'target': str(workspace_project_dir / rel)})
                        break

        # Copy bundled originals into workspace imported_originals/
        for item in internal['originals_resolved']:
            if item['state'] == 'copied':
                src = Path(item['source'])
                reject_link(src)
                dst = staged_ws_dir / 'imported_originals' / Path(item['file']).name
                dst.parent.mkdir(parents=True, exist_ok=True)
                if not dst.exists():
                    shutil.copy2(src, dst)

        # Copy resolved attachments into staged workspace
        copied_att_paths = set()
        for item in internal['active_att_resolved'] + internal['hist_att_resolved']:
            src = Path(item['source'])
            reject_link(src)
            final_target = Path(item['target'])
            rel_to_ws = final_target.relative_to(workspace_project_dir)
            dst = staged_ws_dir / rel_to_ws
            if dst not in copied_att_paths:
                dst.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(src, dst)
                copied_att_paths.add(dst)

        # Rewrite paths in staged project.db using strict allowlist & parameter binding
        resolved_report = []
        unresolved_report = []
        with closing(sqlite3.connect(staged_db_dir / 'project.db')) as database, database:
            all_resolved = (
                internal['originals_resolved']
                + internal['active_att_resolved']
                + internal['hist_att_resolved']
            )
            for item in all_resolved:
                table, field = safe_ident(item['table']), safe_ident(item['field'])
                cur = database.execute(
                    f'UPDATE "{table}" SET "{field}"=? WHERE "{field}"=?',
                    (item['target'], item['windows_path']),
                )
                if cur.rowcount == 0:
                    raise ValueError(f'路径字段与快照不匹配：{table}.{field}')
                resolved_report.append(item)

            # For archived historical records whose workspace relative path is known, rewrite to Mac workspace path
            for item in internal['hist_att_missing']:
                if item.get('target'):
                    table, field = safe_ident(item['table']), safe_ident(item['field'])
                    database.execute(
                        f'UPDATE "{table}" SET "{field}"=? WHERE "{field}"=?',
                        (item['target'], item['windows_path']),
                    )
                unresolved_report.append(item)

            unresolved_report.extend(internal['originals_missing'])
            unresolved_report.extend(internal['active_att_missing'])

            derived_stats = update_derived_thumbnail_fields(
                database, project_id, internal['ori_map'], mappings
            )
            check_db(database)

        # Verify integrity of any other .db files in staged project dir (e.g. craft.db)
        for other_db in sorted(staged_db_dir.glob('*.db')):
            if other_db.name != 'project.db':
                with read_db(other_db) as odb:
                    check_db(odb)

        # Prepare filtered index row for Mac's user-base.db schema
        filtered_row, dropped_cols, index_path_report = transform_index_row(
            internal['raw_row'],
            internal['target_columns'],
            target_account,
            project_id,
            internal['ori_map'],
            mappings,
            internal['available_album_thumbs'],
        )
        insert_cols = [safe_ident(c) for c in filtered_row.keys()]
        placeholders = ', '.join('?' for _ in insert_cols)
        col_list = ', '.join(f'"{c}"' for c in insert_cols)
        insert_sql = f'INSERT INTO "project" ({col_list}) VALUES ({placeholders})'
        insert_vals = [filtered_row[c] for c in insert_cols]

        # Re-check client closed & no conflicts immediately before publishing
        check_closed()
        live_conflicts = check_target_conflicts(
            index_db, data, workspace_root, target_account, project_id
        )
        if live_conflicts:
            raise ValueError('发布前检测到冲突：' + '; '.join(live_conflicts))

        # 3. Publish directories atomically, journaling immediately upon each move
        state['status'] = 'publishing'
        write_json(state_file, state, overwrite=True)
        if project_db_dir.exists() or project_db_dir.is_symlink():
            raise ValueError(f'项目数据库目录已存在：{project_db_dir}')
        staged_db_dir.rename(project_db_dir)
        state['created_project_dir'] = True
        write_json(state_file, state, overwrite=True)

        if workspace_project_dir.exists() or workspace_project_dir.is_symlink():
            raise ValueError(f'工作区项目目录已存在：{workspace_project_dir}')
        staged_ws_dir.rename(workspace_project_dir)
        state['created_workspace_dir'] = True
        write_json(state_file, state, overwrite=True)

        if before_commit is not None:
            before_commit(journal_dir)

        # 4. Register in user-base.db inside BEGIN IMMEDIATE transaction
        state['status'] = 'registering'
        write_json(state_file, state, overwrite=True)
        with closing(sqlite3.connect(index_db, timeout=10)) as database:
            database.execute('BEGIN IMMEDIATE')
            try:
                existing = database.execute(
                    'SELECT 1 FROM "project" WHERE "id"=? LIMIT 1', (project_id,)
                ).fetchone()
                if existing is not None:
                    raise ValueError(f'索引库中已存在项目 {project_id}，拒绝覆盖。')
                database.execute(insert_sql, insert_vals)
                check_db(database)
                database.commit()
            except Exception:
                database.rollback()
                raise

        state['registered_in_index'] = True
        write_json(state_file, state, overwrite=True)

        if after_commit is not None:
            after_commit(journal_dir)

        write_json(
            journal_dir / 'path-report.json',
            {
                'resolved': resolved_report,
                'unresolved': unresolved_report,
                'derived': derived_stats,
                'workspace_assets': copied_ws_assets,
                'index_paths': index_path_report,
                'dropped_source_columns': dropped_cols,
            },
            overwrite=True,
        )
        state['status'] = 'committed'
        state['committed_utc'] = datetime.now(timezone.utc).isoformat()
        write_json(state_file, state, overwrite=True)

        report['mode'] = 'applied'
        report['journal_dir'] = str(journal_dir)
        report['index_backup'] = str(backup_db_path)
        report['derived'] = derived_stats
        return report
    except Exception as exc:
        # Automatic rollback on ANY failure during staging/publishing/registration
        state['error'] = str(exc)
        write_json(state_file, state, overwrite=True)
        try:
            rollback_import(journal_dir, check_closed=lambda: None)
        except Exception as rb_exc:
            raise ValueError(
                f'导入失败（{exc}），且自动回滚异常（{rb_exc}）。请检查日志目录：{journal_dir}'
            ) from exc
        raise
    finally:
        staged_db_tmp.cleanup()
        staged_ws_tmp.cleanup()


def parse_mapping(text):
    before, separator, after = text.partition('=')
    if re.fullmatch(r'[A-Za-z]:', before):
        before = before + '/'
    source, target = PureWindowsPath(before), Path(after)
    if not separator or not source.is_absolute() or not target.is_absolute():
        raise argparse.ArgumentTypeError('需要 Windows绝对目录=本机绝对目录。')
    return source, target.resolve()


def format_inspect_summary(report):
    counts = report['counts']
    mode_label = {
        'dry-run': '预演（未修改任何本机数据；加 --apply 执行导入）',
        'applied': '已导入完成',
    }.get(report.get('mode'), '检查结果')
    lines = [
        f"=== {mode_label} ===",
        f"项目：{report['project_id']}  {report['project_name']}",
        f"账号：{report['source_account']} -> {report['target_account']}（源版本：{report['source_app_version']}）",
        f"照片：{counts['thumbnails']} 张（标星 {counts['starred']} 张，活动编辑记录 {counts['active_opt_records']} 条，调色配置 {counts['presets_config_detail']} 条）",
        f"原图引用：已解析 {counts['originals_resolved']}，缺失 {counts['originals_missing']}",
        f"当前编辑附件：已解析 {counts['active_attachments_resolved']}，缺失 {counts['active_attachments_missing']}",
        f"历史备份附件：已解析 {counts['history_attachments_resolved']}，已归档/缺失 {counts['history_attachments_missing']}",
        f"工作区资产（封面/归档/人脸）：{counts['workspace_assets']} 个",
        f"目标索引库：{report['targets']['index_db']}",
        f"目标项目库：{report['targets']['project_db_dir']}",
        f"目标工作区：{report['targets']['workspace_project_dir']}",
    ]
    if report.get('journal_dir'):
        lines.append(f"导入记录与备份：{report['journal_dir']}")
    if report['warnings']:
        lines.append('提示：')
        lines.extend(f'  - {w}' for w in report['warnings'])
    if report['blockers']:
        lines.append('阻塞项：')
        lines.extend(f'  - {b}' for b in report['blockers'])
    else:
        lines.append('状态：就绪' if report.get('mode') != 'applied' else '状态：已成功注册到 Mac 像素蛋糕')
    return '\n'.join(lines)


def main():
    parser = argparse.ArgumentParser(description='像素蛋糕本地项目交接工具')
    parser.add_argument('--data', type=Path, default=default_data_dir())
    commands = parser.add_subparsers(dest='command', required=True)

    commands.add_parser('list', help='列出本地项目')

    export = commands.add_parser('export', help='导出一个项目的本地快照')
    export.add_argument('project_id', type=int)
    export.add_argument('output', type=Path)
    export.add_argument('--account')
    export.add_argument('--include-originals', action='store_true')
    export.add_argument('--map', type=parse_mapping, action='append', default=[])
    export.add_argument('--workspace', type=Path, default=None)

    check = commands.add_parser('verify', help='验证快照')
    check.add_argument('snapshot', type=Path)

    stage = commands.add_parser('stage', help='在开发副本中重连已知路径')
    stage.add_argument('snapshot', type=Path)
    stage.add_argument('output', type=Path)
    stage.add_argument('--map', type=parse_mapping, action='append', default=[])

    insp = commands.add_parser('inspect', help='检查快照与目标 Mac 环境的兼容性及冲突')
    insp.add_argument('snapshot', type=Path)
    insp.add_argument('--account')
    insp.add_argument('--workspace', type=Path, default=None)
    insp.add_argument('--map', type=parse_mapping, action='append', default=[])
    insp.add_argument('--json', action='store_true', dest='as_json')

    imp = commands.add_parser('import', help='导入快照到本机像素蛋糕（默认预演，加 --apply 写入）')
    imp.add_argument('snapshot', type=Path)
    imp.add_argument('--account')
    imp.add_argument('--workspace', type=Path, default=None)
    imp.add_argument('--map', type=parse_mapping, action='append', default=[])
    imp.add_argument('--apply', action='store_true')
    imp.add_argument('--allow-missing', action='store_true')
    imp.add_argument('--json', action='store_true', dest='as_json')

    rb = commands.add_parser('rollback', help='回滚一次导入或恢复中断的导入')
    rb.add_argument('journal_dir', type=Path)

    args = parser.parse_args()
    try:
        if args.command in {'list', 'export'} and not (args.data / 'db').is_dir():
            raise ValueError(f'找不到像素蛋糕数据目录：{args.data}')
        if args.command == 'list':
            rows = sorted(projects(args.data), key=lambda item: item[2].get('visit_time') or 0, reverse=True)
            for index, folder, row in rows:
                state = '' if (folder / 'project.db').is_file() else ' [项目库缺失]'
                print(f"{row['id']}  {folder.parent.name}  {row['name']}{state}")
            if not rows:
                print('没有找到受支持的本地项目。')
        elif args.command == 'export':
            ensure_closed()
            mappings = sorted(args.map, key=lambda entry: len(entry[0].parts), reverse=True)
            final, missing_active, missing_hist = export_project(
                args.data,
                args.project_id,
                args.account,
                args.output,
                args.include_originals,
                ensure_closed,
                mappings=mappings,
                workspace=args.workspace,
            )
            print(
                f'快照已保存：{final}\n'
                f'缺失活动文件引用：{missing_active}（历史归档/备份缺失：{missing_hist}）。详情见 manifest.json。'
            )
        elif args.command == 'verify':
            manifest = verify(args.snapshot)
            print(f"项目 {manifest['project_id']} 校验通过，共 {len(manifest['files'])} 个文件。")
        elif args.command == 'stage':
            mappings = sorted(args.map, key=lambda entry: len(entry[0].parts), reverse=True)
            resolved, missing = stage_project(args.snapshot, args.output, mappings)
            print(f'暂存完成。已改写 {resolved} 条路径引用，待处理 {missing} 条。')
        elif args.command == 'inspect':
            mappings = sorted(args.map, key=lambda entry: len(entry[0].parts), reverse=True)
            report = inspect_snapshot(
                args.snapshot, args.data, mappings, account=args.account, workspace=args.workspace
            )
            report.pop('_internal', None)
            if args.as_json:
                print(json.dumps(report, ensure_ascii=False, indent=2))
            else:
                print(format_inspect_summary(report))
            if not report['ready']:
                parser.exit(2)
        elif args.command == 'import':
            mappings = sorted(args.map, key=lambda entry: len(entry[0].parts), reverse=True)
            report = import_snapshot(
                args.snapshot,
                args.data,
                mappings,
                account=args.account,
                workspace=args.workspace,
                apply=args.apply,
                allow_missing=args.allow_missing,
            )
            if args.as_json:
                print(json.dumps(report, ensure_ascii=False, indent=2))
            else:
                print(format_inspect_summary(report))
            if not args.apply and not report['ready']:
                parser.exit(2)
        elif args.command == 'rollback':
            state = rollback_import(args.journal_dir)
            print(f"已回滚项目 {state['project_id']}（状态：{state['status']}）。")
    except (OSError, sqlite3.Error, ValueError, KeyError, TypeError, subprocess.SubprocessError) as error:
        parser.exit(1, f'错误：{error}\n')


if __name__ == '__main__':
    main()
