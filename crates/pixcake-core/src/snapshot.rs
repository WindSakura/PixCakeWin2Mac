use crate::config::{atomic_write_json, PathMappingRule};
use crate::db::{
    backup_sqlite, check_target_conflicts, existing_tables, extract_distinct_path_fields,
    find_target_index, is_non_fatal_attachment_table, json_to_sql_value, list_local_projects,
    lookup_path_field_kind, open_readonly, open_readwrite, quick_check, read_project_db_stats,
    table_columns, ProjectDbStats,
};
use crate::paths::{
    detect_unmapped_prefixes, ensure_safe_child, extract_workspace_relative, parent_dir_string,
    parse_account_uid, reject_symlink, resolve_local_dir, resolve_local_file, safe_rel_posix,
    safe_sql_ident, split_project_paths, translate_path, TargetOs,
};
use anyhow::{anyhow, Context, Result};
use rusqlite::types::Value as SqlValue;
use rusqlite::{params_from_iter, Connection};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value as JsonValue};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};
use tempfile::TempDir;
use uuid::Uuid;
use walkdir::WalkDir;

pub const SNAPSHOT_FORMAT: &str = "pixcake-local-project-v1";

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct FileCheck {
    pub bytes: u64,
    pub sha256: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PathReference {
    pub table: String,
    pub field: String,
    pub kind: String,
    /// Preserves the v1 JSON field name `windows_path` for backward compatibility with Python v1 snapshots,
    /// storing the source OS path (Windows or macOS).
    pub windows_path: String,
    pub state: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub file: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WorkspaceAsset {
    pub kind: String,
    pub relative: String,
    pub file: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SnapshotManifest {
    pub format: String,
    pub created_utc: String,
    pub source_os: String,
    pub project_id: i64,
    pub account: String,
    pub source_index: String,
    pub app_version: Option<String>,
    pub path_references: Vec<PathReference>,
    pub files: BTreeMap<String, FileCheck>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub workspace_assets: Vec<WorkspaceAsset>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ExportResult {
    pub snapshot_dir: PathBuf,
    pub project_id: i64,
    pub files_count: usize,
    pub workspace_assets_count: usize,
    pub missing_active: usize,
    pub missing_history: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct InspectReport {
    pub snapshot: PathBuf,
    pub format: String,
    pub source_os: String,
    pub target_os: String,
    pub project_id: i64,
    pub project_name: String,
    pub source_account: String,
    pub target_account: String,
    pub source_app_version: Option<String>,
    pub stats: ProjectDbStats,
    pub originals_resolved: usize,
    pub originals_missing: usize,
    pub active_attachments_resolved: usize,
    pub active_attachments_missing: usize,
    pub history_attachments_resolved: usize,
    pub history_attachments_missing: usize,
    pub workspace_assets: usize,
    pub dropped_source_columns: Vec<String>,
    pub index_db: Option<PathBuf>,
    pub project_db_dir: PathBuf,
    pub workspace_project_dir: PathBuf,
    pub ready: bool,
    pub blockers: Vec<String>,
    pub warnings: Vec<String>,
    #[serde(default)]
    pub unmapped_prefixes: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImportJournalState {
    pub status: String,
    pub mode: String, // "create" | "update"
    pub created_utc: String,
    pub committed_utc: Option<String>,
    pub rolled_back_utc: Option<String>,
    pub snapshot: PathBuf,
    pub project_id: i64,
    pub project_name: String,
    pub account: String,
    pub index_db: PathBuf,
    pub index_backup: PathBuf,
    pub project_db_dir: PathBuf,
    pub workspace_project_dir: PathBuf,
    pub old_project_db_backup: Option<PathBuf>,
    pub old_workspace_backup: Option<PathBuf>,
    #[serde(default)]
    pub pending_old_project_dir: Option<PathBuf>,
    #[serde(default)]
    pub pending_old_workspace_dir: Option<PathBuf>,
    pub created_project_dir: bool,
    pub created_workspace_dir: bool,
    pub replaced_project_dir: bool,
    pub replaced_workspace_dir: bool,
    pub registered_in_index: bool,
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImportOutcome {
    pub report: InspectReport,
    pub applied: bool,
    pub journal_dir: Option<PathBuf>,
    pub extend_id_updated: usize,
    pub import_parent_updated: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BackupSummary {
    pub journal_dir: PathBuf,
    pub state: ImportJournalState,
}

pub fn sha256_file(path: &Path) -> Result<FileCheck> {
    reject_symlink(path)?;
    let mut file = fs::File::open(path)?;
    let bytes = file.metadata()?.len();
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 64 * 1024];
    loop {
        let n = file.read(&mut buf)?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Ok(FileCheck {
        bytes,
        sha256: format!("{:x}", hasher.finalize()),
    })
}

pub fn compute_file_checks(root: &Path) -> Result<BTreeMap<String, FileCheck>> {
    reject_symlink(root)?;
    let mut files = BTreeMap::new();
    for entry in WalkDir::new(root).sort_by_file_name() {
        let entry = entry?;
        let path = entry.path();
        reject_symlink(path)?;
        if !entry.file_type().is_file() {
            continue;
        }
        let rel = path
            .strip_prefix(root)?
            .to_string_lossy()
            .replace('\\', "/");
        if rel == "manifest.json" {
            continue;
        }
        files.insert(rel, sha256_file(path)?);
    }
    Ok(files)
}

pub fn copy_project_dir(source: &Path, target: &Path) -> Result<()> {
    reject_symlink(source)?;
    fs::create_dir_all(target)?;
    let mut entries: Vec<_> = fs::read_dir(source)?
        .collect::<std::result::Result<Vec<_>, _>>()?;
    entries.sort_by_key(|e| e.file_name());
    for entry in entries {
        let child = entry.path();
        reject_symlink(&child)?;
        let name = entry.file_name().to_string_lossy().into_owned();
        let dest = target.join(&name);
        if child.is_dir() {
            copy_project_dir(&child, &dest)?;
        } else if name.to_ascii_lowercase().ends_with(".db") {
            backup_sqlite(&child, &dest)?;
        } else if child.is_file() {
            let lower = name.to_ascii_lowercase();
            if lower.ends_with(".db-wal")
                || lower.ends_with(".db-shm")
                || lower.ends_with(".db-journal")
            {
                continue;
            }
            fs::copy(&child, &dest)?;
        }
    }
    Ok(())
}

fn copy_dir_recursive(source: &Path, target: &Path) -> Result<()> {
    reject_symlink(source)?;
    fs::create_dir_all(target)?;
    for entry in fs::read_dir(source)? {
        let entry = entry?;
        let src = entry.path();
        reject_symlink(&src)?;
        let dst = target.join(entry.file_name());
        if src.is_dir() {
            copy_dir_recursive(&src, &dst)?;
        } else if src.is_file() {
            fs::copy(&src, &dst)?;
        }
    }
    Ok(())
}

fn infer_workspace_roots(
    data_dir: &Path,
    refs: &[PathReference],
    rules: &[PathMappingRule],
    explicit_ws: Option<&Path>,
) -> Vec<PathBuf> {
    let mut roots = Vec::new();
    if let Some(ws) = explicit_ws {
        if ws.is_dir() {
            roots.push(ws.to_path_buf());
        }
    }
    for r in refs {
        let norm = r.windows_path.replace('\\', "/");
        if let Some(idx) = norm.to_ascii_lowercase().find("/project/user_") {
            let prefix = &norm[..idx];
            if let Some(local) = resolve_local_dir(prefix, rules) {
                if !roots.contains(&local) {
                    roots.push(local);
                }
            }
        }
    }
    if data_dir.join("project").is_dir() {
        let d = data_dir.to_path_buf();
        if !roots.contains(&d) {
            roots.push(d);
        }
    }
    roots
}

fn collect_workspace_assets(
    stage_dir: &Path,
    index_row: &Map<String, JsonValue>,
    account: &str,
    project_id: i64,
    workspace_roots: &[PathBuf],
) -> Result<Vec<WorkspaceAsset>> {
    let mut assets = Vec::new();
    let mut seen: HashSet<String> = HashSet::new();

    let mut try_copy = |rel_raw: &str, kind: &str| -> Result<()> {
        let rel = safe_rel_posix(rel_raw)?;
        if !seen.insert(rel.clone()) {
            return Ok(());
        }
        for ws_root in workspace_roots {
            let src = ensure_safe_child(
                &ws_root.join("project").join(account).join(project_id.to_string()),
                &rel,
            )?;
            if src.is_file() {
                reject_symlink(&src)?;
                let snap_rel = format!("workspace/{rel}");
                let dst = ensure_safe_child(stage_dir, &snap_rel)?;
                if let Some(parent) = dst.parent() {
                    fs::create_dir_all(parent)?;
                }
                fs::copy(&src, &dst)?;
                assets.push(WorkspaceAsset {
                    kind: kind.to_string(),
                    relative: rel,
                    file: snap_rel,
                });
                return Ok(());
            }
        }
        Ok(())
    };

    if let Some(icon_str) = index_row.get("projectIcon").and_then(|v| v.as_str()) {
        for item in icon_str.split(',') {
            if let Some(rel) = extract_workspace_relative(item.trim(), account, project_id) {
                try_copy(&rel, "album_thumbnail")?;
            }
        }
    }

    let pdb = stage_dir.join("project/project.db");
    if pdb.is_file() {
        let conn = open_readonly(&pdb)?;
        if existing_tables(&conn)?.contains("fr_cluster2thumb") {
            let cols = table_columns(&conn, "fr_cluster2thumb")?;
            if cols.iter().any(|c| c == "icon") {
                let mut stmt = conn.prepare(
                    "SELECT DISTINCT \"icon\" FROM \"fr_cluster2thumb\" WHERE typeof(\"icon\")='text' AND \"icon\" != ''",
                )?;
                let icons: Vec<String> = stmt
                    .query_map([], |r| r.get::<_, String>(0))?
                    .collect::<std::result::Result<Vec<_>, _>>()?;
                for icon_val in icons {
                    if let Some(rel) =
                        extract_workspace_relative(icon_val.trim(), account, project_id)
                    {
                        try_copy(&rel, "face_icon")?;
                    }
                }
            }
        }
    }

    for ws_root in workspace_roots {
        let proj_ws = ws_root
            .join("project")
            .join(account)
            .join(project_id.to_string());
        let arc_dir = proj_ws.join("archive");
        if arc_dir.is_dir() {
            for entry in WalkDir::new(&arc_dir).sort_by_file_name() {
                let entry = entry?;
                if entry.file_type().is_file() {
                    let p = entry.path();
                    if p.extension()
                        .and_then(|s| s.to_str())
                        .map(|s| s.eq_ignore_ascii_case("zip"))
                        .unwrap_or(false)
                    {
                        let rel = p
                            .strip_prefix(&proj_ws)?
                            .to_string_lossy()
                            .replace('\\', "/");
                        try_copy(&rel, "opt_archive")?;
                    }
                }
            }
            break;
        }
    }

    Ok(assets)
}

pub fn export_snapshot(
    data_dir: &Path,
    project_id: i64,
    account_filter: Option<&str>,
    output_parent: &Path,
    include_originals: bool,
    rules: &[PathMappingRule],
    explicit_workspace: Option<&Path>,
    source_os_override: Option<TargetOs>,
) -> Result<ExportResult> {
    let matches: Vec<_> = list_local_projects(data_dir)?
        .into_iter()
        .filter(|p| {
            p.project_id == project_id
                && account_filter.map(|a| a == p.account).unwrap_or(true)
        })
        .collect();
    if matches.len() != 1 {
        return Err(anyhow!(
            "项目 {project_id} 不存在或跨账号不唯一，请指定账号。"
        ));
    }
    let proj = &matches[0];
    if !proj.has_project_db {
        return Err(anyhow!("项目 {project_id} 的 project.db 缺失。"));
    }

    fs::create_dir_all(output_parent)?;
    let canon_data = fs::canonicalize(data_dir).unwrap_or_else(|_| data_dir.to_path_buf());
    let canon_out = fs::canonicalize(output_parent).unwrap_or_else(|_| output_parent.to_path_buf());
    if canon_out.starts_with(&canon_data) {
        return Err(anyhow!("请选择像素蛋糕数据目录以外的输出位置。"));
    }

    let now = chrono::Utc::now();
    let final_dir = canon_out.join(format!(
        "pixcake-{}-{}-{}",
        project_id,
        now.format("%Y%m%dT%H%M%SZ"),
        &Uuid::new_v4().simple().to_string()[..8]
    ));

    let temp_dir = TempDir::new_in(&canon_out)?;
    let stage = temp_dir.path().join("snapshot");
    fs::create_dir_all(&stage)?;

    copy_project_dir(&proj.project_dir, &stage.join("project"))?;

    // Collect PATH_FIELDS references & copy attachments (and optionally originals)
    let raw_fields = extract_distinct_path_fields(&stage.join("project/project.db"))?;
    let mut references = Vec::new();
    let mut copied_map: HashMap<(String, PathBuf), String> = HashMap::new();

    for (table, field, kind, value) in raw_fields {
        let mut entry = PathReference {
            table,
            field,
            kind: kind.clone(),
            windows_path: value.clone(),
            state: "missing".to_string(),
            file: None,
        };
        if kind == "original" && !include_originals {
            entry.state = "reference".to_string();
        } else if let Some(src) = resolve_local_file(&value, rules) {
            reject_symlink(&src)?;
            let canon_src = fs::canonicalize(&src).unwrap_or(src);
            let key = (kind.clone(), canon_src.clone());
            let rel = if let Some(existing) = copied_map.get(&key) {
                existing.clone()
            } else {
                let suffix = canon_src
                    .extension()
                    .and_then(|e| e.to_str())
                    .filter(|e| e.len() <= 12 && e.chars().all(|c| c.is_ascii_alphanumeric()))
                    .map(|e| format!(".{e}"))
                    .unwrap_or_default();
                let folder = if kind == "original" {
                    "originals"
                } else {
                    "attachments"
                };
                let rel = format!("{folder}/{:08}{suffix}", copied_map.len() + 1);
                let dst = ensure_safe_child(&stage, &rel)?;
                if let Some(p) = dst.parent() {
                    fs::create_dir_all(p)?;
                }
                fs::copy(&canon_src, &dst)?;
                copied_map.insert(key, rel.clone());
                rel
            };
            entry.state = "copied".to_string();
            entry.file = Some(rel);
        }
        references.push(entry);
    }

    let ws_roots = infer_workspace_roots(data_dir, &references, rules, explicit_workspace);
    let ws_assets = collect_workspace_assets(
        &stage,
        &proj.index_row,
        &proj.account,
        project_id,
        &ws_roots,
    )?;

    atomic_write_json(&stage.join("index-row.json"), &proj.index_row)?;
    let files = compute_file_checks(&stage)?;
    let files_count = files.len();

    let source_index = proj
        .index_db
        .strip_prefix(data_dir.join("db").join(&proj.account))
        .unwrap_or(&proj.index_db)
        .to_string_lossy()
        .replace('\\', "/");

    // Infer source OS from actual paths if not explicitly overridden
    let inferred_os = source_os_override.unwrap_or_else(|| {
        for r in &references {
            if let Some(os) = crate::paths::detect_path_os(&r.windows_path) {
                return os;
            }
        }
        TargetOs::current()
    });

    let manifest = SnapshotManifest {
        format: SNAPSHOT_FORMAT.to_string(),
        created_utc: now.to_rfc3339(),
        source_os: inferred_os.as_str().to_string(),
        project_id,
        account: proj.account.clone(),
        source_index,
        app_version: proj.app_version.clone(),
        path_references: references,
        files,
        workspace_assets: ws_assets,
    };
    atomic_write_json(&stage.join("manifest.json"), &manifest)?;

    fs::rename(&stage, &final_dir)?;

    let missing_active = manifest
        .path_references
        .iter()
        .filter(|r| r.state == "missing" && !is_non_fatal_attachment_table(&r.table))
        .count();
    let missing_history = manifest
        .path_references
        .iter()
        .filter(|r| r.state == "missing" && is_non_fatal_attachment_table(&r.table))
        .count();

    Ok(ExportResult {
        snapshot_dir: final_dir,
        project_id,
        files_count,
        workspace_assets_count: manifest.workspace_assets.len(),
        missing_active,
        missing_history,
    })
}

pub fn verify_snapshot(root: &Path) -> Result<SnapshotManifest> {
    reject_symlink(root)?;
    let manifest_path = root.join("manifest.json");
    reject_symlink(&manifest_path)?;
    let text = fs::read_to_string(&manifest_path)
        .with_context(|| format!("读取清单失败：{}", manifest_path.display()))?;
    let manifest: SnapshotManifest = serde_json::from_str(&text)?;
    if manifest.format != SNAPSHOT_FORMAT {
        return Err(anyhow!("无法识别快照格式：{}", manifest.format));
    }
    let actual_files = compute_file_checks(root)?;
    if !actual_files.contains_key("index-row.json")
        || !actual_files.contains_key("project/project.db")
        || actual_files != manifest.files
    {
        return Err(anyhow!("快照文件清单或 SHA-256 校验不匹配。"));
    }
    for entry in &manifest.path_references {
        if lookup_path_field_kind(&entry.table, &entry.field) != Some(entry.kind.as_str()) {
            return Err(anyhow!("快照包含未知路径字段：{}.{}", entry.table, entry.field));
        }
        if entry.state == "copied" {
            let f = entry
                .file
                .as_deref()
                .ok_or_else(|| anyhow!("清单缺少复制文件路径"))?;
            if !actual_files.contains_key(f) {
                return Err(anyhow!("清单引用的资产不在快照内：{f}"));
            }
        }
    }
    for asset in &manifest.workspace_assets {
        safe_rel_posix(&asset.relative)?;
        if !actual_files.contains_key(&asset.file) {
            return Err(anyhow!("清单引用的工作区资产不在快照内：{}", asset.file));
        }
    }
    Ok(manifest)
}

#[derive(Debug, Clone)]
struct PlannedAsset {
    entry: PathReference,
    source: Option<PathBuf>,
    target: Option<String>,
}

#[allow(dead_code)]
struct InspectPlan {
    manifest: SnapshotManifest,
    raw_row: Map<String, JsonValue>,
    target_columns: Vec<String>,
    originals_resolved: Vec<PlannedAsset>,
    originals_missing: Vec<PathReference>,
    active_att_resolved: Vec<PlannedAsset>,
    active_att_missing: Vec<PlannedAsset>,
    hist_att_resolved: Vec<PlannedAsset>,
    hist_att_missing: Vec<PlannedAsset>,
    ori_map: HashMap<String, String>,
    available_album_thumbs: HashSet<String>,
    report: InspectReport,
}

pub(crate) fn is_ephemeral_cache_path(raw: &str) -> bool {
    let lower = raw.replace('\\', "/").to_ascii_lowercase();
    lower.contains("/thumbnail_cache/")
        || lower.contains("/craftexport/")
        || (lower.contains("/.photo_craft_") && lower.ends_with(".tsq"))
}

fn plan_attachment(
    entry: &PathReference,
    snapshot_root: &Path,
    workspace_project_dir: &Path,
    account: &str,
    project_id: i64,
    rules: &[PathMappingRule],
) -> Result<(Option<PathBuf>, Option<PathBuf>)> {
    let ws_rel = extract_workspace_relative(&entry.windows_path, account, project_id);
    let source = if entry.state == "copied" {
        let rel = entry
            .file
            .as_deref()
            .ok_or_else(|| anyhow!("copied 资产缺少 file 字段"))?;
        Some(ensure_safe_child(snapshot_root, rel)?)
    } else {
        resolve_local_file(&entry.windows_path, rules)
    };

    let dest = if let Some(rel) = ws_rel {
        Some(ensure_safe_child(workspace_project_dir, &rel)?)
    } else if let Some(rel) = entry.file.as_deref() {
        let name = Path::new(rel)
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("asset");
        Some(workspace_project_dir.join("imported_attachments").join(name))
    } else if let Some(src) = &source {
        let mut h = Sha256::new();
        h.update(entry.windows_path.as_bytes());
        let digest = format!("{:x}", h.finalize());
        let name = src
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("asset");
        Some(
            workspace_project_dir
                .join("imported_attachments")
                .join(format!("{}_{}", &digest[..16], name)),
        )
    } else {
        None
    };

    Ok((source, dest))
}

fn build_inspect_plan(
    snapshot_root: &Path,
    data_dir: &Path,
    rules: &[PathMappingRule],
    account_override: Option<&str>,
    workspace_override: Option<&Path>,
    allow_update: bool,
) -> Result<InspectPlan> {
    let snap = fs::canonicalize(snapshot_root).unwrap_or_else(|_| snapshot_root.to_path_buf());
    let manifest = verify_snapshot(&snap)?;
    let raw_row: Map<String, JsonValue> =
        serde_json::from_str(&fs::read_to_string(snap.join("index-row.json"))?)?;
    let project_id = manifest.project_id;
    if raw_row.get("id").and_then(|v| v.as_i64()) != Some(project_id) {
        return Err(anyhow!("manifest.json 与 index-row.json 项目编号不一致。"));
    }

    let target_account = account_override.unwrap_or(&manifest.account).to_string();
    parse_account_uid(&target_account)?;
    let target_os = TargetOs::current();
    let workspace_root = workspace_override
        .map(|p| p.to_path_buf())
        .unwrap_or_else(|| data_dir.to_path_buf());
    let index_db = find_target_index(data_dir, &target_account);

    let mut blockers = Vec::new();
    let mut warnings = Vec::new();

    if raw_row.get("cloudProjectType").and_then(|v| v.as_i64()) != Some(-1) {
        blockers.push("该项目不是本地项目（cloudProjectType != -1）。".to_string());
    }
    if matches!(raw_row.get("disable").and_then(|v| v.as_i64()), Some(v) if v != 0) {
        blockers.push("该项目处于禁用/已删除状态。".to_string());
    }
    if target_account != manifest.account {
        blockers.push(format!(
            "目标账号 ({target_account}) 与源账号 ({}) 不一致，仅支持同账号同步。",
            manifest.account
        ));
    }
    if index_db.is_none() {
        blockers.push(format!(
            "在目标数据目录中找不到账号 {target_account} 的索引库：{}",
            data_dir.join("db").join(&target_account).display()
        ));
    }

    let conflicts = check_target_conflicts(
        index_db.as_deref(),
        data_dir,
        &workspace_root,
        &target_account,
        project_id,
        allow_update,
    )?;
    blockers.extend(conflicts);

    let mut target_columns = Vec::new();
    let mut dropped_source_columns = Vec::new();
    if let Some(idx) = &index_db {
        let conn = open_readonly(idx)?;
        target_columns = table_columns(&conn, "project")?;
        let col_set: HashSet<&str> = target_columns.iter().map(|s| s.as_str()).collect();
        if !["id", "userId", "name", "disable", "cloudProjectType"]
            .iter()
            .all(|req| col_set.contains(req))
        {
            blockers.push("目标索引库缺少必需的 project 表字段。".to_string());
        }
        for k in raw_row.keys() {
            if !col_set.contains(k.as_str()) {
                dropped_source_columns.push(k.clone());
            }
        }
        dropped_source_columns.sort();
        if !dropped_source_columns.is_empty() {
            warnings.push(format!(
                "目标索引库不含源字段（将忽略）：{}",
                dropped_source_columns.join(", ")
            ));
        }
    }

    let stats = read_project_db_stats(&snap.join("project/project.db"))?;
    let project_db_dir = data_dir
        .join("db")
        .join(&target_account)
        .join(format!("project_{project_id}"));
    let workspace_project_dir = workspace_root
        .join("project")
        .join(&target_account)
        .join(project_id.to_string());

    let mut originals_resolved = Vec::new();
    let mut originals_missing = Vec::new();
    let mut ephemeral_orig_missing = 0usize;
    let mut active_att_resolved = Vec::new();
    let mut active_att_missing = Vec::new();
    let mut hist_att_resolved = Vec::new();
    let mut hist_att_missing = Vec::new();
    let mut ori_map = HashMap::new();

    for entry in &manifest.path_references {
        if entry.kind == "original" {
            if entry.state == "copied" {
                let rel = entry
                    .file
                    .as_deref()
                    .ok_or_else(|| anyhow!("copied 原图缺少 file"))?;
                let src = ensure_safe_child(&snap, rel)?;
                let fname = Path::new(rel)
                    .file_name()
                    .and_then(|s| s.to_str())
                    .unwrap_or("orig");
                let target_path = workspace_project_dir
                    .join("imported_originals")
                    .join(fname)
                    .to_string_lossy()
                    .replace('\\', "/");
                if entry.table == "thumbnail" && entry.field == "originalImagePath" {
                    ori_map.insert(entry.windows_path.clone(), target_path.clone());
                }
                originals_resolved.push(PlannedAsset {
                    entry: entry.clone(),
                    source: Some(src),
                    target: Some(target_path),
                });
            } else if let Some(local) = resolve_local_file(&entry.windows_path, rules) {
                let target_str = local.to_string_lossy().replace('\\', "/");
                if entry.table == "thumbnail" && entry.field == "originalImagePath" {
                    ori_map.insert(entry.windows_path.clone(), target_str.clone());
                }
                originals_resolved.push(PlannedAsset {
                    entry: entry.clone(),
                    source: None,
                    target: Some(target_str),
                });
            } else if is_ephemeral_cache_path(&entry.windows_path) {
                ephemeral_orig_missing += 1;
            } else {
                originals_missing.push(entry.clone());
            }
        } else {
            let (source, dest) = plan_attachment(
                entry,
                &snap,
                &workspace_project_dir,
                &target_account,
                project_id,
                rules,
            )?;
            let target_str = dest.map(|d| d.to_string_lossy().replace('\\', "/"));
            let is_hist = is_non_fatal_attachment_table(&entry.table)
                || is_ephemeral_cache_path(&entry.windows_path);
            let planned = PlannedAsset {
                entry: entry.clone(),
                source: source.clone(),
                target: target_str.clone(),
            };
            if source.is_some() && target_str.is_some() {
                if is_hist {
                    hist_att_resolved.push(planned);
                } else {
                    active_att_resolved.push(planned);
                }
            } else if is_hist {
                hist_att_missing.push(planned);
            } else {
                active_att_missing.push(planned);
            }
        }
    }

    if ephemeral_orig_missing > 0 {
        warnings.push(format!(
            "有 {} 条创意图/临时缓存引用已被像素蛋糕清理，已自动忽略不影响导入。",
            ephemeral_orig_missing
        ));
    }
    let missing_raw_paths: Vec<String> = originals_missing
        .iter()
        .map(|e| e.windows_path.clone())
        .collect();
    let unmapped_prefixes = detect_unmapped_prefixes(&missing_raw_paths, target_os, rules);

    if !originals_missing.is_empty() {
        if !unmapped_prefixes.is_empty() {
            blockers.push(format!(
                "有 {} 条原图引用未在本机找到（检测到未映射盘符/卷：{}，请添加路径映射规则）。",
                originals_missing.len(),
                unmapped_prefixes.join(", ")
            ));
        } else {
            blockers.push(format!(
                "有 {} 条原图引用未在本机找到（请检查路径映射规则或原图磁盘挂载）。",
                originals_missing.len()
            ));
        }
    }
    if !active_att_missing.is_empty() {
        blockers.push(format!(
            "有 {} 条当前活动编辑附件缺失。",
            active_att_missing.len()
        ));
    }
    if !hist_att_missing.is_empty() {
        warnings.push(format!(
            "有 {} 条历史备份记录（thumb_opt_record_bak）已归档，不影响打开和继续编辑。",
            hist_att_missing.len()
        ));
    }

    let available_album_thumbs: HashSet<String> = manifest
        .workspace_assets
        .iter()
        .filter(|a| a.kind == "album_thumbnail")
        .map(|a| a.relative.clone())
        .collect();

    let project_name = raw_row
        .get("name")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();

    let report = InspectReport {
        snapshot: snap,
        format: manifest.format.clone(),
        source_os: manifest.source_os.clone(),
        target_os: target_os.as_str().to_string(),
        project_id,
        project_name,
        source_account: manifest.account.clone(),
        target_account,
        source_app_version: manifest.app_version.clone(),
        stats,
        originals_resolved: originals_resolved.len(),
        originals_missing: originals_missing.len(),
        active_attachments_resolved: active_att_resolved.len(),
        active_attachments_missing: active_att_missing.len(),
        history_attachments_resolved: hist_att_resolved.len(),
        history_attachments_missing: hist_att_missing.len(),
        workspace_assets: manifest.workspace_assets.len(),
        dropped_source_columns,
        index_db,
        project_db_dir,
        workspace_project_dir,
        ready: blockers.is_empty(),
        blockers,
        warnings,
        unmapped_prefixes,
    };

    Ok(InspectPlan {
        manifest,
        raw_row,
        target_columns,
        originals_resolved,
        originals_missing,
        active_att_resolved,
        active_att_missing,
        hist_att_resolved,
        hist_att_missing,
        ori_map,
        available_album_thumbs,
        report,
    })
}

pub fn inspect_snapshot(
    snapshot_root: &Path,
    data_dir: &Path,
    rules: &[PathMappingRule],
    account_override: Option<&str>,
    workspace_override: Option<&Path>,
    allow_update: bool,
) -> Result<InspectReport> {
    Ok(build_inspect_plan(
        snapshot_root,
        data_dir,
        rules,
        account_override,
        workspace_override,
        allow_update,
    )?
    .report)
}

fn update_derived_thumbnail_fields(
    conn: &Connection,
    project_id: i64,
    ori_map: &HashMap<String, String>,
    rules: &[PathMappingRule],
) -> Result<(usize, usize)> {
    let cols = table_columns(conn, "thumbnail")?;
    let mut ext_updated = 0usize;
    let mut parent_updated = 0usize;

    if cols.iter().any(|c| c == "extendId") {
        let mut stmt =
            conn.prepare("UPDATE \"thumbnail\" SET \"extendId\"=?1 WHERE \"extendId\"=?2")?;
        for (old_ori, new_ori) in ori_map {
            let old_ext = format!("{old_ori}_{project_id}");
            let new_ext = format!("{new_ori}_{project_id}");
            ext_updated += stmt.execute([&new_ext, &old_ext])?;
        }
    }

    if cols.iter().any(|c| c == "importParentPath") {
        let mut parent_map: HashMap<String, String> = HashMap::new();
        for (old_ori, new_ori) in ori_map {
            if let (Some(op), Some(np)) = (parent_dir_string(old_ori), parent_dir_string(new_ori)) {
                parent_map.insert(op.trim_end_matches('/').to_string(), np);
            }
        }
        let mut q = conn.prepare(
            "SELECT DISTINCT \"importParentPath\" FROM \"thumbnail\" WHERE typeof(\"importParentPath\")='text' AND \"importParentPath\" != ''",
        )?;
        let parents: Vec<String> = q
            .query_map([], |r| r.get::<_, String>(0))?
            .collect::<std::result::Result<Vec<_>, _>>()?;
        let mut upd = conn.prepare(
            "UPDATE \"thumbnail\" SET \"importParentPath\"=?1 WHERE \"importParentPath\"=?2",
        )?;
        for raw_p in parents {
            let norm = raw_p.replace('\\', "/").trim_end_matches('/').to_string();
            let target = parent_map.get(&norm).cloned().or_else(|| {
                resolve_local_dir(&raw_p, rules)
                    .map(|p| p.to_string_lossy().replace('\\', "/"))
                    .or_else(|| translate_path(&raw_p, TargetOs::current(), rules))
            });
            if let Some(t) = target {
                parent_updated += upd.execute([&t, &raw_p])?;
            }
        }
    }

    Ok((ext_updated, parent_updated))
}

fn transform_index_row(
    raw_row: &Map<String, JsonValue>,
    target_columns: &[String],
    account: &str,
    project_id: i64,
    ori_map: &HashMap<String, String>,
    rules: &[PathMappingRule],
    available_album_thumbs: &HashSet<String>,
) -> Result<Vec<(String, SqlValue)>> {
    let mut row = raw_row.clone();
    let uid = parse_account_uid(account)?;
    row.insert("id".into(), JsonValue::from(project_id));
    row.insert("userId".into(), JsonValue::from(uid));

    let known_keys: Vec<String> = ori_map.keys().cloned().collect();
    if let Some(raw_path) = row.get("path").and_then(|v| v.as_str()).map(ToString::to_string) {
        if !raw_path.is_empty() {
            let tokens = split_project_paths(&raw_path, &known_keys);
            let mut mapped = Vec::new();
            for token in tokens {
                if let Some(m) = ori_map.get(&token) {
                    mapped.push(m.clone());
                } else if let Some(local) = resolve_local_file(&token, rules) {
                    mapped.push(local.to_string_lossy().replace('\\', "/"));
                }
            }
            if mapped.is_empty() {
                row.insert("path".into(), JsonValue::Null);
            } else {
                row.insert("path".into(), JsonValue::String(mapped.join(",")));
            }
        }
    }

    if let Some(last_sel) = row
        .get("lastSelectImagePath")
        .and_then(|v| v.as_str())
        .map(ToString::to_string)
    {
        if !last_sel.is_empty() {
            let mapped = ori_map.get(&last_sel).cloned().or_else(|| {
                resolve_local_file(&last_sel, rules)
                    .map(|p| p.to_string_lossy().replace('\\', "/"))
            });
            match mapped {
                Some(m) => {
                    row.insert("lastSelectImagePath".into(), JsonValue::String(m));
                }
                None => {
                    row.insert("lastSelectImagePath".into(), JsonValue::Null);
                }
            }
        }
    }

    if let Some(temp_path) = row
        .get("temporaryStoragePath")
        .and_then(|v| v.as_str())
        .map(ToString::to_string)
    {
        if !temp_path.is_empty() {
            match resolve_local_dir(&temp_path, rules) {
                Some(d) => {
                    row.insert(
                        "temporaryStoragePath".into(),
                        JsonValue::String(d.to_string_lossy().replace('\\', "/")),
                    );
                }
                None => {
                    row.insert("temporaryStoragePath".into(), JsonValue::Null);
                }
            }
        }
    }

    if let Some(icon_val) = row
        .get("projectIcon")
        .and_then(|v| v.as_str())
        .map(ToString::to_string)
    {
        if !icon_val.trim().is_empty() {
            let mut kept = Vec::new();
            for item in icon_val.split(',') {
                if let Some(rel) = extract_workspace_relative(item.trim(), account, project_id) {
                    if available_album_thumbs.contains(&rel) {
                        kept.push(format!("project/{account}/{project_id}/{rel}"));
                    }
                }
            }
            row.insert("projectIcon".into(), JsonValue::String(kept.join(",")));
        }
    }

    let mut out = Vec::new();
    for col in target_columns {
        if let Some(v) = row.get(col) {
            safe_sql_ident(col)?;
            out.push((col.clone(), json_to_sql_value(v)?));
        }
    }
    Ok(out)
}

pub struct ImportOptions<'a> {
    pub account_override: Option<&'a str>,
    pub workspace_override: Option<&'a Path>,
    pub apply: bool,
    pub allow_missing: bool,
    pub allow_update: bool,
    pub journal_root: Option<&'a Path>,
    pub skip_process_check: bool,
}

impl Default for ImportOptions<'_> {
    fn default() -> Self {
        Self {
            account_override: None,
            workspace_override: None,
            apply: false,
            allow_missing: false,
            allow_update: false,
            journal_root: None,
            skip_process_check: false,
        }
    }
}

pub fn import_snapshot(
    snapshot_root: &Path,
    data_dir: &Path,
    rules: &[PathMappingRule],
    opts: &ImportOptions<'_>,
) -> Result<ImportOutcome> {
    let mut plan = build_inspect_plan(
        snapshot_root,
        data_dir,
        rules,
        opts.account_override,
        opts.workspace_override,
        opts.allow_update,
    )?;

    if opts.allow_missing {
        let mut hard = Vec::new();
        for b in plan.report.blockers.drain(..) {
            if b.contains("原图引用未在本机找到") || b.contains("当前活动编辑附件缺失") {
                plan.report.warnings.push(format!("[allow-missing] {b}"));
            } else {
                hard.push(b);
            }
        }
        plan.report.blockers = hard;
        plan.report.ready = plan.report.blockers.is_empty();
    }

    if !opts.apply {
        return Ok(ImportOutcome {
            report: plan.report,
            applied: false,
            journal_dir: None,
            extend_id_updated: 0,
            import_parent_updated: 0,
        });
    }

    if !plan.report.blockers.is_empty() {
        return Err(anyhow!(
            "无法执行导入：\n- {}",
            plan.report.blockers.join("\n- ")
        ));
    }

    if !opts.skip_process_check {
        crate::process::ensure_pixcake_closed()?;
    }

    let index_db = plan
        .report
        .index_db
        .clone()
        .ok_or_else(|| anyhow!("缺少目标索引库"))?;
    let project_id = plan.report.project_id;
    let account = plan.report.target_account.clone();
    let project_db_dir = plan.report.project_db_dir.clone();
    let workspace_project_dir = plan.report.workspace_project_dir.clone();

    let is_update = opts.allow_update
        && (project_db_dir.exists() || workspace_project_dir.exists() || {
            let conn = open_readonly(&index_db)?;
            conn.query_row("SELECT 1 FROM \"project\" WHERE \"id\"=?1 LIMIT 1", [project_id], |r| {
                r.get::<_, i64>(0)
            })
            .is_ok()
        });

    let now = chrono::Utc::now();
    let base_journal = opts
        .journal_root
        .map(|p| p.to_path_buf())
        .unwrap_or_else(|| data_dir.join(".pixcake-sync/imports"));
    let journal_dir = base_journal.join(format!(
        "{}-{}-{}",
        project_id,
        now.format("%Y%m%dT%H%M%SZ"),
        &Uuid::new_v4().simple().to_string()[..8]
    ));
    fs::create_dir_all(&journal_dir)?;
    let state_file = journal_dir.join("state.json");
    let backup_db_path = journal_dir.join("user-base.backup.db");

    let mut state = ImportJournalState {
        status: "backing_up".into(),
        mode: if is_update { "update" } else { "create" }.into(),
        created_utc: now.to_rfc3339(),
        committed_utc: None,
        rolled_back_utc: None,
        snapshot: plan.report.snapshot.clone(),
        project_id,
        project_name: plan.report.project_name.clone(),
        account: account.clone(),
        index_db: index_db.clone(),
        index_backup: backup_db_path.clone(),
        project_db_dir: project_db_dir.clone(),
        workspace_project_dir: workspace_project_dir.clone(),
        old_project_db_backup: None,
        old_workspace_backup: None,
        pending_old_project_dir: None,
        pending_old_workspace_dir: None,
        created_project_dir: false,
        created_workspace_dir: false,
        replaced_project_dir: false,
        replaced_workspace_dir: false,
        registered_in_index: false,
        error: None,
    };
    atomic_write_json(&state_file, &state)?;

    // 1. Consistent SQLite backup of target user-base.db
    backup_sqlite(&index_db, &backup_db_path)?;

    // If updating an existing project, also back up old project_<id> and workspace/<id> before touching them
    if is_update {
        if project_db_dir.is_dir() {
            let old_db_bak = journal_dir.join("old_project_db");
            copy_project_dir(&project_db_dir, &old_db_bak)?;
            state.old_project_db_backup = Some(old_db_bak);
        }
        if workspace_project_dir.is_dir() {
            let old_ws_bak = journal_dir.join("old_workspace");
            copy_dir_recursive(&workspace_project_dir, &old_ws_bak)?;
            state.old_workspace_backup = Some(old_ws_bak);
        }
        atomic_write_json(&state_file, &state)?;
    }

    // 2. Stage new project DB dir & workspace dir
    if let Some(p) = project_db_dir.parent() {
        fs::create_dir_all(p)?;
    }
    if let Some(p) = workspace_project_dir.parent() {
        fs::create_dir_all(p)?;
    }
    let staged_db_tmp = TempDir::new_in(project_db_dir.parent().unwrap())?;
    let staged_ws_tmp = TempDir::new_in(workspace_project_dir.parent().unwrap())?;
    let staged_db_dir = staged_db_tmp.path().join(format!("project_{project_id}"));
    let staged_ws_dir = staged_ws_tmp.path().join(project_id.to_string());

    let apply_res: Result<(usize, usize)> = (|| {
        copy_project_dir(&plan.report.snapshot.join("project"), &staged_db_dir)?;
        fs::create_dir_all(&staged_ws_dir)?;

        // Copy workspace assets
        for asset in &plan.manifest.workspace_assets {
            let src = ensure_safe_child(&plan.report.snapshot, &asset.file)?;
            reject_symlink(&src)?;
            let dst = ensure_safe_child(&staged_ws_dir, &asset.relative)?;
            if let Some(p) = dst.parent() {
                fs::create_dir_all(p)?;
            }
            fs::copy(&src, &dst)?;
        }

        // Copy bundled originals into workspace imported_originals/
        for item in &plan.originals_resolved {
            if item.entry.state == "copied" {
                if let (Some(src), Some(target)) = (&item.source, &item.target) {
                    reject_symlink(src)?;
                    let rel = Path::new(target).strip_prefix(&workspace_project_dir)?;
                    let dst = staged_ws_dir.join(rel);
                    if let Some(p) = dst.parent() {
                        fs::create_dir_all(p)?;
                    }
                    if !dst.exists() {
                        fs::copy(src, &dst)?;
                    }
                }
            }
        }

        // Copy resolved attachments
        let mut copied_dsts = HashSet::new();
        for item in plan
            .active_att_resolved
            .iter()
            .chain(plan.hist_att_resolved.iter())
        {
            if let (Some(src), Some(target)) = (&item.source, &item.target) {
                reject_symlink(src)?;
                let rel = Path::new(target).strip_prefix(&workspace_project_dir)?;
                let dst = staged_ws_dir.join(rel);
                if copied_dsts.insert(dst.clone()) {
                    if let Some(p) = dst.parent() {
                        fs::create_dir_all(p)?;
                    }
                    fs::copy(src, &dst)?;
                }
            }
        }

        // Rewrite paths in staged project.db inside a transaction
        let (ext_upd, par_upd) = {
            let mut conn = open_readwrite(&staged_db_dir.join("project.db"))?;
            let tx = conn.transaction()?;
            for item in plan
                .originals_resolved
                .iter()
                .chain(plan.active_att_resolved.iter())
                .chain(plan.hist_att_resolved.iter())
            {
                if let Some(target) = &item.target {
                    let t = safe_sql_ident(&item.entry.table)?;
                    let f = safe_sql_ident(&item.entry.field)?;
                    let sql = format!("UPDATE \"{t}\" SET \"{f}\"=?1 WHERE \"{f}\"=?2");
                    let n = tx.execute(&sql, [target.as_str(), item.entry.windows_path.as_str()])?;
                    if n == 0 {
                        return Err(anyhow!("路径字段与快照不匹配：{t}.{f}"));
                    }
                }
            }
            // Rewrite archived historical record paths cleanly to target workspace path
            for item in &plan.hist_att_missing {
                if let Some(target) = &item.target {
                    let t = safe_sql_ident(&item.entry.table)?;
                    let f = safe_sql_ident(&item.entry.field)?;
                    let sql = format!("UPDATE \"{t}\" SET \"{f}\"=?1 WHERE \"{f}\"=?2");
                    tx.execute(&sql, [target.as_str(), item.entry.windows_path.as_str()])?;
                }
            }
            let derived = update_derived_thumbnail_fields(&tx, project_id, &plan.ori_map, rules)?;
            quick_check(&tx)?;
            tx.commit()?;
            derived
        };

        // Check any other .db files (e.g. craft.db)
        for entry in fs::read_dir(&staged_db_dir)? {
            let p = entry?.path();
            if p.extension().and_then(|s| s.to_str()) == Some("db")
                && p.file_name().and_then(|s| s.to_str()) != Some("project.db")
            {
                let c = open_readonly(&p)?;
                quick_check(&c)?;
            }
        }

        let transformed_cols = transform_index_row(
            &plan.raw_row,
            &plan.target_columns,
            &account,
            project_id,
            &plan.ori_map,
            rules,
            &plan.available_album_thumbs,
        )?;

        if !opts.skip_process_check {
            crate::process::ensure_pixcake_closed()?;
        }

        // 3. Publish directories atomically by parking replaced dirs in-place before swapping
        state.status = "publishing".into();
        atomic_write_json(&state_file, &state)?;

        if is_update && project_db_dir.exists() {
            reject_symlink(&project_db_dir)?;
            let parent = project_db_dir
                .parent()
                .ok_or_else(|| anyhow!("项目目录缺少父目录：{}", project_db_dir.display()))?;
            let uuid8 = &Uuid::new_v4().simple().to_string()[..8];
            let pending_old_proj =
                parent.join(format!(".pixcake-old-project-{project_id}-{uuid8}"));
            fs::rename(&project_db_dir, &pending_old_proj)?;
            state.pending_old_project_dir = Some(pending_old_proj);
            state.replaced_project_dir = true;
            atomic_write_json(&state_file, &state)?;
        } else if project_db_dir.exists() || project_db_dir.is_symlink() {
            return Err(anyhow!("项目目录已存在：{}", project_db_dir.display()));
        }
        fs::rename(&staged_db_dir, &project_db_dir)?;
        state.created_project_dir = true;
        atomic_write_json(&state_file, &state)?;

        if is_update && workspace_project_dir.exists() {
            reject_symlink(&workspace_project_dir)?;
            let parent = workspace_project_dir
                .parent()
                .ok_or_else(|| anyhow!("工作区目录缺少父目录：{}", workspace_project_dir.display()))?;
            let uuid8 = &Uuid::new_v4().simple().to_string()[..8];
            let pending_old_ws = parent.join(format!(".pixcake-old-ws-{project_id}-{uuid8}"));
            fs::rename(&workspace_project_dir, &pending_old_ws)?;
            state.pending_old_workspace_dir = Some(pending_old_ws);
            state.replaced_workspace_dir = true;
            atomic_write_json(&state_file, &state)?;
        } else if workspace_project_dir.exists() || workspace_project_dir.is_symlink() {
            return Err(anyhow!(
                "工作区目录已存在：{}",
                workspace_project_dir.display()
            ));
        }
        fs::rename(&staged_ws_dir, &workspace_project_dir)?;
        state.created_workspace_dir = true;
        atomic_write_json(&state_file, &state)?;

        // 4. Register / update in user-base.db inside BEGIN IMMEDIATE transaction
        state.status = "registering".into();
        atomic_write_json(&state_file, &state)?;

        let mut idx_conn = open_readwrite(&index_db)?;
        let tx = idx_conn.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
        if is_update {
            tx.execute("DELETE FROM \"project\" WHERE \"id\"=?1", [project_id])?;
        } else {
            let exists: Option<i64> = tx
                .query_row(
                    "SELECT 1 FROM \"project\" WHERE \"id\"=?1 LIMIT 1",
                    [project_id],
                    |r| r.get(0),
                )
                .ok();
            if exists.is_some() {
                return Err(anyhow!("索引库中已存在项目 {project_id}，拒绝覆盖。"));
            }
        }
        let col_names: Vec<String> = transformed_cols
            .iter()
            .map(|(c, _)| format!("\"{c}\""))
            .collect();
        let placeholders: Vec<String> = (1..=transformed_cols.len())
            .map(|i| format!("?{i}"))
            .collect();
        let insert_sql = format!(
            "INSERT INTO \"project\" ({}) VALUES ({})",
            col_names.join(", "),
            placeholders.join(", ")
        );
        let values: Vec<SqlValue> = transformed_cols.into_iter().map(|(_, v)| v).collect();
        tx.execute(&insert_sql, params_from_iter(values))?;
        quick_check(&tx)?;
        tx.commit()?;

        state.registered_in_index = true;
        state.status = "committed".into();
        state.committed_utc = Some(chrono::Utc::now().to_rfc3339());
        atomic_write_json(&state_file, &state)?;

        // Clean up parked old directories after commit; never fail an already-committed import.
        let mut pending_cleared = false;
        if let Some(old_proj) = state.pending_old_project_dir.take() {
            if old_proj.exists() && !old_proj.is_symlink() {
                let _ = fs::remove_dir_all(&old_proj);
            }
            pending_cleared = true;
        }
        if let Some(old_ws) = state.pending_old_workspace_dir.take() {
            if old_ws.exists() && !old_ws.is_symlink() {
                let _ = fs::remove_dir_all(&old_ws);
            }
            pending_cleared = true;
        }
        if pending_cleared {
            let _ = atomic_write_json(&state_file, &state);
        }

        Ok((ext_upd, par_upd))
    })();

    match apply_res {
        Ok((ext_upd, par_upd)) => Ok(ImportOutcome {
            report: plan.report,
            applied: true,
            journal_dir: Some(journal_dir),
            extend_id_updated: ext_upd,
            import_parent_updated: par_upd,
        }),
        Err(err) => {
            state.error = Some(err.to_string());
            let _ = atomic_write_json(&state_file, &state);
            let _ = rollback_import(&journal_dir, true);
            Err(err)
        }
    }
}

pub fn rollback_import(journal_dir: &Path, skip_process_check: bool) -> Result<ImportJournalState> {
    let state_file = journal_dir.join("state.json");
    if !state_file.is_file() {
        return Err(anyhow!("找不到导入状态文件：{}", state_file.display()));
    }
    let mut state: ImportJournalState = serde_json::from_str(&fs::read_to_string(&state_file)?)?;
    if state.status == "rolled_back" {
        return Ok(state);
    }
    if !skip_process_check {
        crate::process::ensure_pixcake_closed()?;
    }

    // 1. Restore user-base.db project row
    if state.index_db.is_file()
        && (state.registered_in_index || state.status == "registering" || state.status == "committed")
    {
        if state.mode == "update" && state.index_backup.is_file() {
            // Restore ONLY the single previous row for this project_id from user-base.backup.db
            // so we never clobber edits to OTHER projects!
            let bak = open_readonly(&state.index_backup)?;
            let cols = table_columns(&bak, "project")?;
            let mut stmt = bak.prepare("SELECT * FROM \"project\" WHERE \"id\"=?1 LIMIT 1")?;
            let mut rows = stmt.query([state.project_id])?;
            let old_row_vals: Option<Vec<(String, SqlValue)>> = if let Some(row) = rows.next()? {
                let mut pairs = Vec::new();
                for (i, c) in cols.iter().enumerate() {
                    let jv = crate::db::sql_value_ref_to_json(row.get_ref(i)?);
                    pairs.push((c.clone(), json_to_sql_value(&jv)?));
                }
                Some(pairs)
            } else {
                None
            };

            let mut idx_conn = open_readwrite(&state.index_db)?;
            let tx = idx_conn.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
            tx.execute("DELETE FROM \"project\" WHERE \"id\"=?1", [state.project_id])?;
            if let Some(pairs) = old_row_vals {
                let cnames: Vec<String> = pairs.iter().map(|(c, _)| format!("\"{c}\"")).collect();
                let phs: Vec<String> = (1..=pairs.len()).map(|i| format!("?{i}")).collect();
                let sql = format!(
                    "INSERT INTO \"project\" ({}) VALUES ({})",
                    cnames.join(", "),
                    phs.join(", ")
                );
                let vals: Vec<SqlValue> = pairs.into_iter().map(|(_, v)| v).collect();
                tx.execute(&sql, params_from_iter(vals))?;
            }
            quick_check(&tx)?;
            tx.commit()?;
        } else {
            let mut idx_conn = open_readwrite(&state.index_db)?;
            let tx = idx_conn.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
            tx.execute("DELETE FROM \"project\" WHERE \"id\"=?1", [state.project_id])?;
            quick_check(&tx)?;
            tx.commit()?;
        }
    }

    // 2. Clean up newly created dirs & restore old dirs if this was an update
    restore_replaced_dir(
        &state.project_db_dir,
        state.created_project_dir,
        state.replaced_project_dir,
        &mut state.pending_old_project_dir,
        state.old_project_db_backup.as_deref(),
    )?;
    restore_replaced_dir(
        &state.workspace_project_dir,
        state.created_workspace_dir,
        state.replaced_workspace_dir,
        &mut state.pending_old_workspace_dir,
        state.old_workspace_backup.as_deref(),
    )?;

    state.status = "rolled_back".into();
    state.rolled_back_utc = Some(chrono::Utc::now().to_rfc3339());
    atomic_write_json(&state_file, &state)?;
    Ok(state)
}

fn restore_replaced_dir(
    target_dir: &Path,
    created_new: bool,
    replaced_old: bool,
    pending_old: &mut Option<PathBuf>,
    backup_dir: Option<&Path>,
) -> Result<()> {
    let has_pending = pending_old
        .as_ref()
        .map(|p| p.is_dir() && !p.is_symlink())
        .unwrap_or(false);
    if (created_new || has_pending) && target_dir.exists() && !target_dir.is_symlink() {
        fs::remove_dir_all(target_dir)?;
    }
    if replaced_old || has_pending {
        let mut restored = false;
        if let Some(pending) = pending_old.as_ref() {
            if pending.is_dir() && !pending.is_symlink() && !target_dir.exists() {
                if fs::rename(pending, target_dir).is_err() {
                    copy_dir_recursive(pending, target_dir)?;
                    let _ = fs::remove_dir_all(pending);
                }
                restored = true;
            }
        }
        if !restored {
            if let Some(old_bak) = backup_dir {
                if old_bak.is_dir() && !target_dir.exists() {
                    copy_dir_recursive(old_bak, target_dir)?;
                }
            }
        }
    }
    *pending_old = None;
    Ok(())
}

pub fn recover_incomplete_journals(
    journal_roots: &[PathBuf],
    skip_process_check: bool,
) -> Vec<(PathBuf, Result<ImportJournalState>)> {
    list_backups(journal_roots)
        .into_iter()
        .filter(|bak| bak.state.status == "publishing" || bak.state.status == "registering")
        .map(|bak| {
            let res = rollback_import(&bak.journal_dir, skip_process_check);
            (bak.journal_dir, res)
        })
        .collect()
}

pub fn list_backups(journal_roots: &[PathBuf]) -> Vec<BackupSummary> {
    let mut out = Vec::new();
    for root in journal_roots {
        let Ok(rd) = fs::read_dir(root) else {
            continue;
        };
        for entry in rd.flatten() {
            let dir = entry.path();
            let sf = dir.join("state.json");
            if sf.is_file() {
                if let Ok(text) = fs::read_to_string(&sf) {
                    if let Ok(state) = serde_json::from_str::<ImportJournalState>(&text) {
                        out.push(BackupSummary {
                            journal_dir: dir,
                            state,
                        });
                    }
                }
            }
        }
    }
    out.sort_by(|a, b| b.state.created_utc.cmp(&a.state.created_utc));
    out
}

/// Remove rolled-back backup journals and older backup journals beyond `keep_per_project` per project.
pub fn prune_old_backups(journal_roots: &[PathBuf], keep_per_project: usize) -> usize {
    let backups = list_backups(journal_roots);
    let mut seen_per_project: HashMap<(String, i64), usize> = HashMap::new();
    let mut removed = 0usize;
    for bak in backups {
        let key = (bak.state.account.clone(), bak.state.project_id);
        let should_delete = if bak.state.status == "rolled_back" {
            true
        } else {
            let cnt = seen_per_project.entry(key).or_insert(0);
            *cnt += 1;
            *cnt > keep_per_project
        };
        if should_delete && bak.journal_dir.is_dir() && !bak.journal_dir.is_symlink() {
            if fs::remove_dir_all(&bak.journal_dir).is_ok() {
                removed += 1;
            }
        }
    }
    removed
}
