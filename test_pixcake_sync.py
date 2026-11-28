import json
import shutil
import sqlite3
import tempfile
import unittest
from contextlib import closing
from pathlib import Path, PureWindowsPath

import pixcake_sync as ps


def create_user_base(db_path: Path, *, include_is_unify: bool = False):
    db_path.parent.mkdir(parents=True, exist_ok=True)
    extra_col = ', isUnify int default 0' if include_is_unify else ''
    with closing(sqlite3.connect(db_path)) as conn, conn:
        conn.execute(
            f"""
            CREATE TABLE project (
                id int,
                userId int,
                name char,
                projectIcon char,
                type int,
                path TEXT,
                update_time TIMESTAMP,
                created_time TIMESTAMP,
                temporaryStoragePath char,
                visit_time TIMESTAMP default null,
                disable boolean,
                appVersion char default null,
                lastSelectImagePath char,
                cloudProjectType int default -1,
                thumbnailCount int default 0,
                editedCount int default -1,
                extraBlob BLOB{extra_col},
                constraint un_id unique(id)
            )
            """
        )
        conn.execute('CREATE TABLE recycle_bin_project (id int, name char)')
        conn.execute('CREATE TABLE craft_project (userId INTEGER, projectId INTEGER PRIMARY KEY)')


def create_project_db(
    db_path: Path,
    *,
    project_id: int,
    user_id: int,
    originals: list[str],
    active_preset: str,
    active_palette: str,
    archived_bak_preset: str,
    face_icon: str,
):
    db_path.parent.mkdir(parents=True, exist_ok=True)
    with closing(sqlite3.connect(db_path)) as conn, conn:
        conn.execute(
            """
            CREATE TABLE thumbnail (
                id INTEGER PRIMARY KEY,
                projectId INTEGER,
                userId INTEGER,
                originalImagePath TEXT,
                extendId TEXT,
                importParentPath TEXT,
                thumbnailImagePath TEXT,
                smallOriginPath TEXT,
                starLevel INTEGER DEFAULT 0,
                uuidKey TEXT
            )
            """
        )
        conn.execute(
            """
            CREATE TABLE thumb_opt_record (
                id INTEGER PRIMARY KEY,
                thumbnailId INTEGER,
                presetJsonPath TEXT,
                paletteJsonPath TEXT
            )
            """
        )
        conn.execute(
            """
            CREATE TABLE thumb_opt_record_bak (
                id INTEGER PRIMARY KEY,
                thumbnailId INTEGER,
                presetJsonPath TEXT,
                paletteJsonPath TEXT
            )
            """
        )
        conn.execute(
            """
            CREATE TABLE presets_config_detail (
                id INTEGER PRIMARY KEY,
                projectId INTEGER,
                thumbId INTEGER,
                beautifyCfg TEXT,
                paletteCfg TEXT
            )
            """
        )
        conn.execute(
            """
            CREATE TABLE fr_cluster2thumb (
                id INTEGER PRIMARY KEY,
                thumb_id INTEGER,
                project_id TEXT,
                icon TEXT
            )
            """
        )
        for idx, ori in enumerate(originals, start=1):
            parent = str(PureWindowsPath(ori).parent).replace('\\', '/')
            conn.execute(
                'INSERT INTO thumbnail (id, projectId, userId, originalImagePath, extendId, importParentPath, starLevel, uuidKey) '
                'VALUES (?, ?, ?, ?, ?, ?, ?, ?)',
                (idx, project_id, user_id, ori, f'{ori}_{project_id}', parent, 5 if idx == 1 else 0, f'{user_id}_u{idx:031d}'),
            )
        conn.execute(
            'INSERT INTO thumb_opt_record (id, thumbnailId, presetJsonPath, paletteJsonPath) VALUES (1, 1, ?, ?)',
            (active_preset, active_palette),
        )
        conn.execute(
            'INSERT INTO thumb_opt_record_bak (id, thumbnailId, presetJsonPath, paletteJsonPath) VALUES (1, 1, ?, ?)',
            (archived_bak_preset, ''),
        )
        conn.execute(
            'INSERT INTO presets_config_detail (id, projectId, thumbId, beautifyCfg, paletteCfg) VALUES (1, ?, 1, ?, ?)',
            (project_id, '{"ok":1}', '{"ok":2}'),
        )
        conn.execute(
            'INSERT INTO fr_cluster2thumb (id, thumb_id, project_id, icon) VALUES (1, 1, ?, ?)',
            (str(project_id), face_icon),
        )


class PixCakeSyncMacTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.base = Path(self.tmp.name)
        self.win_data = self.base / 'win_data'
        self.win_ws = self.base / 'win_ws'
        self.photos = self.base / 'mac_photos'
        self.mac_data = self.base / 'mac_data'
        self.out_dir = self.base / 'snapshots'

        self.uid = 8149099
        self.account = f'user_{self.uid}'
        self.pid = 470999001
        self.existing_mac_pid = 474214753

        # Create sample original photos on local Mac disk (mapped from V:/)
        (self.photos / 'Shoot').mkdir(parents=True)
        (self.photos / 'Shoot/IMG_001.JPG').write_bytes(b'jpg-1')
        (self.photos / 'Shoot/IMG_002.JPG').write_bytes(b'jpg-2')

        # Create Windows workspace files (mapped from D:/WS)
        ws_proj = self.win_ws / 'project' / self.account / str(self.pid)
        tcache = ws_proj / f'thumbnail_cache/thumbnail_1_u{1:031d}'
        (tcache / 'opt_record/preset').mkdir(parents=True)
        (tcache / 'opt_record/palette').mkdir(parents=True)
        (tcache / 'config_cache/fr/c_0').mkdir(parents=True)
        (ws_proj / 'albumnThumbnail').mkdir(parents=True)
        (ws_proj / 'archive/2026-11-28').mkdir(parents=True)

        (tcache / 'opt_record/preset/p1').write_text('{"Params":{}}', encoding='utf-8')
        (tcache / 'opt_record/palette/c1').write_text('{"Version":"5.1.0"}', encoding='utf-8')
        (tcache / 'config_cache/fr/c_0/face').write_bytes(b'face-jpg')
        (ws_proj / 'albumnThumbnail/cover1.jpg').write_bytes(b'cover-jpg')
        (ws_proj / 'archive/2026-11-28/opt_record_archive_1.zip').write_bytes(b'PK\x05\x06' + b'\x00' * 18)

        # Create Windows DBs
        win_index = self.win_data / 'db' / self.account / 'db/personal/user-base.db'
        create_user_base(win_index, include_is_unify=True)
        win_oris = ['V:/Shoot/IMG_001.JPG', 'V:/Shoot/IMG_002.JPG']
        win_preset = f'D:/WS/project/{self.account}/{self.pid}/thumbnail_cache/thumbnail_1_u{1:031d}/opt_record/preset/p1'
        win_palette = f'D:/WS/project/{self.account}/{self.pid}/thumbnail_cache/thumbnail_1_u{1:031d}/opt_record/palette/c1'
        win_bak_archived = f'D:/WS/project/{self.account}/{self.pid}/thumbnail_cache/thumbnail_1_u{1:031d}/opt_record/preset/archived_missing'
        face_icon = f'project/{self.account}/{self.pid}/thumbnail_cache/thumbnail_1_u{1:031d}/config_cache/fr/c_0/face'
        project_icon = f'project/{self.account}/{self.pid}/albumnThumbnail/cover1.jpg'

        with closing(sqlite3.connect(win_index)) as conn, conn:
            conn.execute(
                'INSERT INTO project (id, userId, name, projectIcon, type, path, update_time, created_time, '
                'temporaryStoragePath, visit_time, disable, appVersion, lastSelectImagePath, cloudProjectType, '
                'thumbnailCount, editedCount, extraBlob, isUnify) '
                'VALUES (?, ?, ?, ?, 1, ?, 1000, 1000, ?, 2000, 0, ?, ?, -1, 2, 1, ?, 0)',
                (
                    self.pid,
                    self.uid,
                    'WinTestProj',
                    project_icon,
                    ','.join(win_oris),
                    'Y:/NonExistentExport',
                    '10.1.0-331',
                    win_oris[1],
                    b'\x01\x02\x03\xff',
                ),
            )
        create_project_db(
            self.win_data / 'db' / self.account / f'project_{self.pid}/project.db',
            project_id=self.pid,
            user_id=self.uid,
            originals=win_oris,
            active_preset=win_preset,
            active_palette=win_palette,
            archived_bak_preset=win_bak_archived,
            face_icon=face_icon,
        )

        # Create Mac DBs with one pre-existing Mac project
        mac_index = self.mac_data / 'db' / self.account / 'db/personal/user-base.db'
        create_user_base(mac_index, include_is_unify=False)
        with closing(sqlite3.connect(mac_index)) as conn, conn:
            conn.execute(
                'INSERT INTO project (id, userId, name, projectIcon, type, path, disable, cloudProjectType, thumbnailCount) '
                'VALUES (?, ?, ?, ?, 1, ?, 0, -1, 1)',
                (self.existing_mac_pid, self.uid, 'ExistingMacProj', '', '/Volumes/3T-1/existing.jpg'),
            )
        (self.mac_data / 'db' / self.account / f'project_{self.existing_mac_pid}').mkdir(parents=True)
        (self.mac_data / 'db' / self.account / f'project_{self.existing_mac_pid}/project.db').write_bytes(b'existing-db')

        self.export_mappings = [(PureWindowsPath('D:/WS'), self.win_ws.resolve())]
        self.mac_mappings = [(PureWindowsPath('V:/'), self.photos.resolve())]

    def tearDown(self):
        self.tmp.cleanup()

    def _export(self, *, include_originals=False):
        mappings = list(self.export_mappings)
        if include_originals:
            mappings.extend(self.mac_mappings)
        snap, missing_active, missing_hist = ps.export_project(
            self.win_data,
            self.pid,
            self.account,
            self.out_dir,
            include_originals=include_originals,
            mappings=mappings,
        )
        self.assertEqual(missing_active, 0)
        self.assertEqual(missing_hist, 1)
        return snap

    def test_full_import_dry_run_apply_and_rollback(self):
        snap = self._export()
        manifest = ps.verify(snap)
        self.assertEqual(manifest['project_id'], self.pid)
        self.assertEqual(len(manifest.get('workspace_assets', [])), 3)

        # Dry-run must not modify Mac data
        dry = ps.import_snapshot(
            snap, self.mac_data, self.mac_mappings, apply=False, check_closed=lambda: None
        )
        self.assertTrue(dry['ready'])
        self.assertEqual(dry['mode'], 'dry-run')
        self.assertFalse((self.mac_data / 'db' / self.account / f'project_{self.pid}').exists())

        # Apply import
        applied = ps.import_snapshot(
            snap, self.mac_data, self.mac_mappings, apply=True, check_closed=lambda: None
        )
        self.assertEqual(applied['mode'], 'applied')

        # Verify Mac project dir, workspace assets, rewritten DB paths, BLOB preservation, and existing Mac project intact
        mac_proj_db = self.mac_data / 'db' / self.account / f'project_{self.pid}/project.db'
        self.assertTrue(mac_proj_db.is_file())
        ws_proj = self.mac_data / 'project' / self.account / str(self.pid)
        self.assertTrue((ws_proj / 'albumnThumbnail/cover1.jpg').is_file())
        self.assertTrue((ws_proj / 'archive/2026-11-28/opt_record_archive_1.zip').is_file())

        with closing(sqlite3.connect(mac_proj_db)) as conn:
            rows = conn.execute(
                'SELECT originalImagePath, extendId, importParentPath, starLevel FROM thumbnail ORDER BY id'
            ).fetchall()
            expected_1 = str((self.photos / 'Shoot/IMG_001.JPG').resolve())
            expected_parent = str((self.photos / 'Shoot').resolve())
            self.assertEqual(rows[0][0], expected_1)
            self.assertEqual(rows[0][1], f'{expected_1}_{self.pid}')
            self.assertEqual(rows[0][2], expected_parent)
            self.assertEqual(rows[0][3], 5)

            preset_p, palette_p = conn.execute(
                'SELECT presetJsonPath, paletteJsonPath FROM thumb_opt_record'
            ).fetchone()
            self.assertTrue(Path(preset_p).is_file())
            self.assertTrue(Path(palette_p).is_file())
            self.assertTrue(Path(preset_p).resolve().is_relative_to(ws_proj.resolve()))

        mac_index = self.mac_data / 'db' / self.account / 'db/personal/user-base.db'
        with closing(sqlite3.connect(mac_index)) as conn:
            conn.row_factory = sqlite3.Row
            ids = {r['id'] for r in conn.execute('SELECT id FROM project')}
            self.assertEqual(ids, {self.existing_mac_pid, self.pid})
            row = dict(conn.execute('SELECT * FROM project WHERE id=?', (self.pid,)).fetchone())
            self.assertEqual(row['extraBlob'], b'\x01\x02\x03\xff')
            self.assertIsNone(row['temporaryStoragePath'])
            self.assertEqual(row['lastSelectImagePath'], str((self.photos / 'Shoot/IMG_002.JPG').resolve()))
            self.assertEqual(row['projectIcon'], f'project/{self.account}/{self.pid}/albumnThumbnail/cover1.jpg')

        # Duplicate import must be rejected
        with self.assertRaisesRegex(ValueError, '已存在'):
            ps.import_snapshot(
                snap, self.mac_data, self.mac_mappings, apply=True, check_closed=lambda: None
            )

        # Explicit rollback must remove imported project while keeping existing Mac project intact
        rb = ps.rollback_import(applied['journal_dir'], check_closed=lambda: None)
        self.assertEqual(rb['status'], 'rolled_back')
        self.assertFalse((self.mac_data / 'db' / self.account / f'project_{self.pid}').exists())
        self.assertFalse(ws_proj.exists())
        self.assertTrue((self.mac_data / 'db' / self.account / f'project_{self.existing_mac_pid}/project.db').is_file())
        with closing(sqlite3.connect(mac_index)) as conn:
            ids = {r[0] for r in conn.execute('SELECT id FROM project')}
            self.assertEqual(ids, {self.existing_mac_pid})

    def test_missing_originals_blocked_and_allow_missing(self):
        snap = self._export()
        with self.assertRaisesRegex(ValueError, '未找到本机文件'):
            ps.import_snapshot(snap, self.mac_data, [], apply=True, check_closed=lambda: None)

        res = ps.import_snapshot(
            snap, self.mac_data, [], apply=True, allow_missing=True, check_closed=lambda: None
        )
        self.assertEqual(res['mode'], 'applied')

    def test_corrupt_snapshot_rejected(self):
        snap = self._export()
        (snap / 'index-row.json').write_text('{"tampered": true}', encoding='utf-8')
        with self.assertRaisesRegex(ValueError, 'SHA-256'):
            ps.import_snapshot(
                snap, self.mac_data, self.mac_mappings, apply=True, check_closed=lambda: None
            )

    def test_recycle_bin_conflict_rejected(self):
        snap = self._export()
        mac_index = self.mac_data / 'db' / self.account / 'db/personal/user-base.db'
        with closing(sqlite3.connect(mac_index)) as conn, conn:
            conn.execute('INSERT INTO recycle_bin_project (id, name) VALUES (?, ?)', (self.pid, 'deleted'))
        with self.assertRaisesRegex(ValueError, 'recycle_bin_project'):
            ps.import_snapshot(
                snap, self.mac_data, self.mac_mappings, apply=True, check_closed=lambda: None
            )

    def test_mid_import_failure_auto_rollbacks(self):
        snap = self._export()

        def crash_before_commit(journal_dir):
            raise RuntimeError('simulated crash after dir publish')

        with self.assertRaisesRegex(RuntimeError, 'simulated crash'):
            ps.import_snapshot(
                snap,
                self.mac_data,
                self.mac_mappings,
                apply=True,
                check_closed=lambda: None,
                before_commit=crash_before_commit,
            )

        # Both newly published dirs must be cleaned up, and existing Mac project untouched
        self.assertFalse((self.mac_data / 'db' / self.account / f'project_{self.pid}').exists())
        self.assertFalse((self.mac_data / 'project' / self.account / str(self.pid)).exists())
        self.assertTrue((self.mac_data / 'db' / self.account / f'project_{self.existing_mac_pid}/project.db').is_file())

    def test_post_commit_failure_auto_rollbacks(self):
        snap = self._export()

        def crash_after_commit(journal_dir):
            raise RuntimeError('simulated crash after commit')

        with self.assertRaisesRegex(RuntimeError, 'simulated crash'):
            ps.import_snapshot(
                snap,
                self.mac_data,
                self.mac_mappings,
                apply=True,
                check_closed=lambda: None,
                after_commit=crash_after_commit,
            )

        mac_index = self.mac_data / 'db' / self.account / 'db/personal/user-base.db'
        with closing(sqlite3.connect(mac_index)) as conn:
            ids = {r[0] for r in conn.execute('SELECT id FROM project')}
            self.assertEqual(ids, {self.existing_mac_pid})
        self.assertFalse((self.mac_data / 'db' / self.account / f'project_{self.pid}').exists())

    def test_legacy_v1_snapshot_without_workspace_assets(self):
        snap = self._export()
        # Strip workspace_assets & workspace/ dir to simulate an older Windows-exported v1 snapshot
        if (snap / 'workspace').exists():
            shutil.rmtree(snap / 'workspace')
        manifest = json.loads((snap / 'manifest.json').read_text(encoding='utf-8'))
        manifest.pop('workspace_assets', None)
        manifest['files'] = ps.file_checks(snap)
        ps.write_json(snap / 'manifest.json', manifest, overwrite=True)

        applied = ps.import_snapshot(
            snap, self.mac_data, self.mac_mappings, apply=True, check_closed=lambda: None
        )
        self.assertEqual(applied['mode'], 'applied')
        mac_index = self.mac_data / 'db' / self.account / 'db/personal/user-base.db'
        with closing(sqlite3.connect(mac_index)) as conn:
            icon = conn.execute('SELECT projectIcon FROM project WHERE id=?', (self.pid,)).fetchone()[0]
            self.assertEqual(icon, '')

    def test_stage_still_rewrites_derived_fields(self):
        snap = self._export()
        staged_out = self.base / 'staged_proj'
        resolved, missing = ps.stage_project(snap, staged_out, self.mac_mappings)
        self.assertGreaterEqual(resolved, 4)
        self.assertEqual(missing, 1)
        report = json.loads((staged_out / 'path-report.json').read_text(encoding='utf-8'))
        self.assertEqual(report['derived']['extendId_updated'], 2)
        self.assertEqual(report['derived']['importParentPath_updated'], 2)

    def test_bundled_originals_copied_into_workspace(self):
        snap = self._export(include_originals=True)
        # No --map needed because originals are bundled!
        applied = ps.import_snapshot(
            snap, self.mac_data, [], apply=True, check_closed=lambda: None
        )
        self.assertEqual(applied['mode'], 'applied')
        ws_proj = self.mac_data / 'project' / self.account / str(self.pid)
        mac_proj_db = self.mac_data / 'db' / self.account / f'project_{self.pid}/project.db'
        with closing(sqlite3.connect(mac_proj_db)) as conn:
            oris = [r[0] for r in conn.execute('SELECT originalImagePath FROM thumbnail')]
            for o in oris:
                self.assertTrue(Path(o).is_file())
                self.assertTrue(Path(o).resolve().is_relative_to((ws_proj / 'imported_originals').resolve()))


if __name__ == '__main__':
    unittest.main(verbosity=2)
