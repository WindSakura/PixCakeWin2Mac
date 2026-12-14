use crate::config::{
    acquire_hub_lock, atomic_write_json, current_os_name, mutate_hub_config, HubConfig,
    LocalConfig, RuntimePaths,
};
use crate::db::{
    compute_project_fingerprint, is_project_deleted_locally, list_local_projects, LocalProjectEntry,
};
use crate::paths::{
    detect_unmapped_prefixes, extract_workspace_relative, parent_dir_string, resolve_local_file,
    split_project_paths, translate_path, TargetOs,
};
use crate::snapshot::{
    export_snapshot, import_snapshot, is_ephemeral_cache_path, rollback_import, verify_snapshot,
    ImportJournalState, ImportOptions, ImportOutcome, SnapshotManifest,
};
use anyhow::{anyhow, Context, Result};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{LazyLock, Mutex};
use std::time::{Duration, Instant};
use uuid::Uuid;

const MAX_COVER_CACHE_ENTRIES: usize = 512;
const COVER_NONE_TTL: Duration = Duration::from_secs(15);

static COVER_PATH_CACHE: LazyLock<Mutex<HashMap<String, (Instant, Option<String>)>>> =
    LazyLock::new(|| Mutex::new(HashMap::new()));

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum SyncStatus {
    Synced,
    LocalAhead,
    RemoteAhead,
    PendingApply,
    LocalOnly,
    RemoteOnly,
    LocalDeleted,
    Conflict,
    MissingLocalDb,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HubProjectHead {
    pub project_id: i64,
    pub account: String,
    pub project_name: String,
    pub rev_id: String,
    pub parent_rev: Option<String>,
    pub content_fingerprint: String,
    pub snapshot_dir_name: String,
    pub source_device_id: String,
    pub source_device_name: String,
    pub source_os: String,
    pub app_version: Option<String>,
    pub thumbnail_count: i64,
    pub edited_count: i64,
    pub star_count: i64,
    pub updated_utc: String,
    pub history: Vec<HubRevRecord>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HubRevRecord {
    pub rev_id: String,
    pub parent_rev: Option<String>,
    pub content_fingerprint: String,
    pub snapshot_dir_name: String,
    pub source_device_name: String,
    pub source_os: String,
    pub created_utc: String,
}

/// Per-device tracking of the last synced revision & fingerprint for each project.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalSyncState {
    pub projects: BTreeMap<String, ProjectSyncMarker>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProjectSyncMarker {
    pub project_id: i64,
    pub account: String,
    pub last_synced_rev: String,
    pub last_synced_fingerprint: String,
    pub last_synced_utc: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncedProjectView {
    pub project_id: i64,
    pub account: String,
    pub name: String,
    pub status: SyncStatus,
    pub auto_sync: bool,
    pub has_local: bool,
    pub has_remote: bool,
    pub thumbnail_count: i64,
    pub edited_count: i64,
    pub star_count: i64,
    pub local_updated_ms: i64,
    pub remote_updated_utc: Option<String>,
    pub remote_source_os: Option<String>,
    pub remote_source_device: Option<String>,
    pub remote_rev_id: Option<String>,
    pub local_rev_id: Option<String>,
    pub app_version: Option<String>,
    pub status_detail: String,
    #[serde(default)]
    pub last_error: Option<String>,
    #[serde(default)]
    pub unmapped_prefixes: Vec<String>,
    #[serde(default)]
    pub remote_thumbnail_count: i64,
    #[serde(default)]
    pub remote_edited_count: i64,
    #[serde(default)]
    pub remote_star_count: i64,
    #[serde(default)]
    pub cover_path: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HistoryRevView {
    pub rev_id: String,
    pub parent_rev: Option<String>,
    pub source_device_name: String,
    pub source_os: String,
    pub created_utc: String,
    pub snapshot_dir_name: String,
    pub is_current_head: bool,
    pub snapshot_available: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProjectDetailInfo {
    pub project_id: i64,
    pub account: String,
    pub name: String,
    pub cover_path: Option<String>,
    pub has_local: bool,
    pub has_remote: bool,
    pub local_thumbnail_count: i64,
    pub local_edited_count: i64,
    pub local_star_count: i64,
    pub local_updated_ms: i64,
    pub remote_thumbnail_count: i64,
    pub remote_edited_count: i64,
    pub remote_star_count: i64,
    pub remote_updated_utc: Option<String>,
    pub remote_source_os: Option<String>,
    pub remote_source_device: Option<String>,
    pub remote_rev_id: Option<String>,
    pub windows_root_path: Option<String>,
    pub mac_root_path: Option<String>,
    pub local_root_path: Option<String>,
    pub local_root_exists: bool,
    pub missing_originals: Vec<String>,
    pub missing_originals_total: usize,
    pub unmapped_prefixes: Vec<String>,
    pub history: Vec<HistoryRevView>,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum ConflictResolution {
    KeepLocal,
    UseRemote,
}

fn state_key(account: &str, project_id: i64) -> String {
    format!("{account}:{project_id}")
}

pub fn load_local_sync_state(paths: &RuntimePaths) -> LocalSyncState {
    if !paths.local_state_file.is_file() {
        return LocalSyncState::default();
    }
    fs::read_to_string(&paths.local_state_file)
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default()
}

pub fn save_local_sync_state(paths: &RuntimePaths, state: &LocalSyncState) -> Result<()> {
    fs::create_dir_all(&paths.app_dir)?;
    atomic_write_json(&paths.local_state_file, state)
}

pub fn hub_project_dir(hub_dir: &Path, account: &str, project_id: i64) -> PathBuf {
    hub_dir
        .join("projects")
        .join(account)
        .join(project_id.to_string())
}

pub fn load_hub_heads(hub_dir: &Path) -> Vec<HubProjectHead> {
    let projects_root = hub_dir.join("projects");
    let Ok(accounts) = fs::read_dir(&projects_root) else {
        return Vec::new();
    };
    let mut out = Vec::new();
    for acc_entry in accounts.flatten() {
        let acc_path = acc_entry.path();
        if !acc_path.is_dir() {
            continue;
        }
        let Ok(pids) = fs::read_dir(&acc_path) else {
            continue;
        };
        for pid_entry in pids.flatten() {
            let head_file = pid_entry.path().join("head.json");
            if head_file.is_file() {
                if let Ok(text) = fs::read_to_string(&head_file) {
                    if let Ok(head) = serde_json::from_str::<HubProjectHead>(&text) {
                        out.push(head);
                    }
                }
            }
        }
    }
    out.sort_by(|a, b| b.updated_utc.cmp(&a.updated_utc));
    out
}

fn is_image_ext(path: &Path) -> bool {
    path.extension()
        .and_then(|e| e.to_str())
        .map(|s| matches!(s.to_ascii_lowercase().as_str(), "jpg" | "jpeg" | "png" | "webp"))
        .unwrap_or(false)
}

fn find_first_cover_in_dir(dir: &Path) -> Option<String> {
    if !dir.is_dir() {
        return None;
    }
    let mut entries: Vec<PathBuf> = fs::read_dir(dir)
        .ok()?
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.is_file() && is_image_ext(p))
        .collect();
    entries.sort();
    entries
        .into_iter()
        .next()
        .map(|p| p.to_string_lossy().into_owned())
}

fn resolve_cover_path(
    local_cfg: &LocalConfig,
    hub_dir: &Path,
    local: Option<&LocalProjectEntry>,
    remote: Option<&HubProjectHead>,
) -> Option<String> {
    let icon_key = local
        .and_then(|l| l.index_row.get("projectIcon").and_then(|v| v.as_str()))
        .unwrap_or("");
    let remote_snap = remote.map(|r| r.snapshot_dir_name.as_str()).unwrap_or("");
    let acc_pid = local
        .map(|l| format!("{}:{}", l.account, l.project_id))
        .or_else(|| remote.map(|r| format!("{}:{}", r.account, r.project_id)))
        .unwrap_or_default();
    let cache_key = format!(
        "{}|{}|{}|{}|{}",
        acc_pid,
        local_cfg.pixcake_data_dir,
        hub_dir.display(),
        icon_key,
        remote_snap
    );
    let cached_hit = COVER_PATH_CACHE
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .get(&cache_key)
        .cloned();
    if let Some((cached_at, cached_path)) = cached_hit {
        match cached_path {
            Some(path) => {
                if Path::new(&path).is_file() {
                    return Some(path);
                }
            }
            None => {
                if cached_at.elapsed() < COVER_NONE_TTL {
                    return None;
                }
            }
        }
    }

    let ws_root = local_cfg
        .pixcake_workspace_dir
        .as_deref()
        .filter(|s| !s.trim().is_empty())
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from(&local_cfg.pixcake_data_dir));

    let mut found: Option<String> = None;
    if let Some(l) = local {
        let proj_ws = ws_root
            .join("project")
            .join(&l.account)
            .join(l.project_id.to_string());
        if let Some(icon_str) = l.index_row.get("projectIcon").and_then(|v| v.as_str()) {
            for item in icon_str.split(',') {
                if let Some(rel) = extract_workspace_relative(item.trim(), &l.account, l.project_id)
                {
                    let cand = proj_ws.join(&rel);
                    if cand.is_file() && is_image_ext(&cand) {
                        found = Some(cand.to_string_lossy().into_owned());
                        break;
                    }
                }
            }
        }
        if found.is_none() {
            found = find_first_cover_in_dir(&proj_ws.join("albumnThumbnail"));
        }
    }

    if found.is_none() {
        if let Some(r) = remote {
            let snap_ws = hub_project_dir(hub_dir, &r.account, r.project_id)
                .join("snapshots")
                .join(&r.snapshot_dir_name)
                .join("workspace/albumnThumbnail");
            found = find_first_cover_in_dir(&snap_ws);
        }
    }

    let mut guard = COVER_PATH_CACHE.lock().unwrap_or_else(|e| e.into_inner());
    if guard.len() >= MAX_COVER_CACHE_ENTRIES && !guard.contains_key(&cache_key) {
        guard.clear();
    }
    guard.insert(cache_key, (Instant::now(), found.clone()));
    found
}

pub fn scan_projects(
    local_cfg: &LocalConfig,
    hub_cfg: &HubConfig,
    local_state: &LocalSyncState,
    pixcake_running: bool,
) -> Result<Vec<SyncedProjectView>> {
    let data_dir = Path::new(&local_cfg.pixcake_data_dir);
    let hub_dir = Path::new(&local_cfg.sync_hub_dir);

    let local_list = list_local_projects(data_dir).unwrap_or_default();
    let hub_heads = load_hub_heads(hub_dir);

    let mut local_map: HashMap<String, LocalProjectEntry> = HashMap::new();
    for entry in local_list {
        local_map.insert(state_key(&entry.account, entry.project_id), entry);
    }

    let mut remote_map: HashMap<String, HubProjectHead> = HashMap::new();
    for head in hub_heads {
        remote_map.insert(state_key(&head.account, head.project_id), head);
    }

    let mut all_keys: Vec<String> = local_map
        .keys()
        .chain(remote_map.keys())
        .cloned()
        .collect();
    all_keys.sort();
    all_keys.dedup();

    let mut views = Vec::new();
    for key in all_keys {
        let local = local_map.get(&key);
        let remote = remote_map.get(&key);
        let marker = local_state.projects.get(&key);

        match (local, remote) {
            (Some(l), Some(r)) => {
                let auto_sync = hub_cfg.is_project_auto_sync_for(&l.account, l.project_id);
                let cover_path = resolve_cover_path(local_cfg, hub_dir, Some(l), Some(r));
                if !l.has_project_db {
                    views.push(SyncedProjectView {
                        project_id: l.project_id,
                        account: l.account.clone(),
                        name: l.name.clone(),
                        status: SyncStatus::MissingLocalDb,
                        auto_sync,
                        has_local: true,
                        has_remote: true,
                        thumbnail_count: r.thumbnail_count,
                        edited_count: r.edited_count,
                        star_count: r.star_count,
                        local_updated_ms: l.update_time,
                        remote_updated_utc: Some(format_rfc3339_local(&r.updated_utc)),
                        remote_source_os: Some(r.source_os.clone()),
                        remote_source_device: Some(r.source_device_name.clone()),
                        remote_rev_id: Some(r.rev_id.clone()),
                        local_rev_id: marker.map(|m| m.last_synced_rev.clone()),
                        app_version: l.app_version.clone().or_else(|| r.app_version.clone()),
                        status_detail: "本机项目数据库缺失".into(),
                        last_error: None,
                        unmapped_prefixes: Vec::new(),
                        remote_thumbnail_count: r.thumbnail_count,
                        remote_edited_count: r.edited_count,
                        remote_star_count: r.star_count,
                        cover_path,
                    });
                    continue;
                }

                let local_fp = match compute_project_fingerprint(l) {
                    Ok(fp) if !fp.is_empty() => fp,
                    Ok(_) => {
                        views.push(SyncedProjectView {
                            project_id: l.project_id,
                            account: l.account.clone(),
                            name: l.name.clone(),
                            status: SyncStatus::MissingLocalDb,
                            auto_sync,
                            has_local: true,
                            has_remote: true,
                            thumbnail_count: l.thumbnail_count,
                            edited_count: l.edited_count,
                            star_count: l.star_count,
                            local_updated_ms: l.update_time,
                            remote_updated_utc: Some(format_rfc3339_local(&r.updated_utc)),
                            remote_source_os: Some(r.source_os.clone()),
                            remote_source_device: Some(r.source_device_name.clone()),
                            remote_rev_id: Some(r.rev_id.clone()),
                            local_rev_id: marker.map(|m| m.last_synced_rev.clone()),
                            app_version: l.app_version.clone(),
                            status_detail: "无法计算本机项目指纹".into(),
                            last_error: Some("本机项目指纹为空，已暂停自动同步以防误判".into()),
                            unmapped_prefixes: Vec::new(),
                            remote_thumbnail_count: r.thumbnail_count,
                            remote_edited_count: r.edited_count,
                            remote_star_count: r.star_count,
                            cover_path,
                        });
                        continue;
                    }
                    Err(err) => {
                        views.push(SyncedProjectView {
                            project_id: l.project_id,
                            account: l.account.clone(),
                            name: l.name.clone(),
                            status: SyncStatus::MissingLocalDb,
                            auto_sync,
                            has_local: true,
                            has_remote: true,
                            thumbnail_count: l.thumbnail_count,
                            edited_count: l.edited_count,
                            star_count: l.star_count,
                            local_updated_ms: l.update_time,
                            remote_updated_utc: Some(format_rfc3339_local(&r.updated_utc)),
                            remote_source_os: Some(r.source_os.clone()),
                            remote_source_device: Some(r.source_device_name.clone()),
                            remote_rev_id: Some(r.rev_id.clone()),
                            local_rev_id: marker.map(|m| m.last_synced_rev.clone()),
                            app_version: l.app_version.clone(),
                            status_detail: format!("读取本机项目数据库失败：{err}"),
                            last_error: Some(err.to_string()),
                            unmapped_prefixes: Vec::new(),
                            remote_thumbnail_count: r.thumbnail_count,
                            remote_edited_count: r.edited_count,
                            remote_star_count: r.star_count,
                            cover_path,
                        });
                        continue;
                    }
                };
                let is_known_ancestor = r.history.iter().any(|h| h.content_fingerprint == local_fp);
                let (status, detail) = if local_fp == r.content_fingerprint {
                    (SyncStatus::Synced, "双端内容完全一致".to_string())
                } else if is_known_ancestor {
                    if pixcake_running {
                        (
                            SyncStatus::PendingApply,
                            format!("对端（{}）有新版本，等待像素蛋糕退出后自动应用", r.source_os),
                        )
                    } else {
                        (
                            SyncStatus::RemoteAhead,
                            format!("对端（{}）有新版本（本机为历史基线），可安全快进更新", r.source_os),
                        )
                    }
                } else if let Some(m) = marker {
                    let local_changed = local_fp != m.last_synced_fingerprint;
                    let remote_changed = r.rev_id != m.last_synced_rev;
                    match (local_changed, remote_changed) {
                        (false, false) => (SyncStatus::Synced, "已同步".to_string()),
                        (true, false) => (SyncStatus::LocalAhead, "本机有新编辑，可推送到同步仓".to_string()),
                        (false, true) => {
                            if pixcake_running {
                                (
                                    SyncStatus::PendingApply,
                                    format!("对端（{}）有新版本，等待像素蛋糕退出后自动应用", r.source_os),
                                )
                            } else {
                                (
                                    SyncStatus::RemoteAhead,
                                    format!("对端（{}）有新版本，可安全快进更新", r.source_os),
                                )
                            }
                        }
                        (true, true) => (
                            SyncStatus::Conflict,
                            "双端自上次同步后均有修改，请手动选择保留版本".to_string(),
                        ),
                    }
                } else {
                    (
                        SyncStatus::Conflict,
                        "双端均存在该项目且内容不同（无共同同步基线），请手动决策".to_string(),
                    )
                };

                views.push(SyncedProjectView {
                    project_id: l.project_id,
                    account: l.account.clone(),
                    name: l.name.clone(),
                    status,
                    auto_sync,
                    has_local: true,
                    has_remote: true,
                    thumbnail_count: l.thumbnail_count,
                    edited_count: l.edited_count,
                    star_count: l.star_count,
                    local_updated_ms: l.update_time,
                    remote_updated_utc: Some(format_rfc3339_local(&r.updated_utc)),
                    remote_source_os: Some(r.source_os.clone()),
                    remote_source_device: Some(r.source_device_name.clone()),
                    remote_rev_id: Some(r.rev_id.clone()),
                    local_rev_id: marker.map(|m| m.last_synced_rev.clone()),
                    app_version: l.app_version.clone(),
                    status_detail: detail,
                    last_error: None,
                    unmapped_prefixes: Vec::new(),
                    remote_thumbnail_count: r.thumbnail_count,
                    remote_edited_count: r.edited_count,
                    remote_star_count: r.star_count,
                    cover_path,
                });
            }
            (Some(l), None) => {
                let auto_sync = hub_cfg.is_project_auto_sync_for(&l.account, l.project_id);
                let (status, detail) = if !l.has_project_db {
                    (SyncStatus::MissingLocalDb, "本机 project.db 缺失".to_string())
                } else {
                    (SyncStatus::LocalOnly, "仅存在于本机，尚未推送到同步仓".to_string())
                };
                let cover_path = resolve_cover_path(local_cfg, hub_dir, Some(l), None);
                views.push(SyncedProjectView {
                    project_id: l.project_id,
                    account: l.account.clone(),
                    name: l.name.clone(),
                    status,
                    auto_sync,
                    has_local: true,
                    has_remote: false,
                    thumbnail_count: l.thumbnail_count,
                    edited_count: l.edited_count,
                    star_count: l.star_count,
                    local_updated_ms: l.update_time,
                    remote_updated_utc: None,
                    remote_source_os: None,
                    remote_source_device: None,
                    remote_rev_id: None,
                    local_rev_id: marker.map(|m| m.last_synced_rev.clone()),
                    app_version: l.app_version.clone(),
                    status_detail: detail,
                    last_error: None,
                    unmapped_prefixes: Vec::new(),
                    remote_thumbnail_count: 0,
                    remote_edited_count: 0,
                    remote_star_count: 0,
                    cover_path,
                });
            }
            (None, Some(r)) => {
                let auto_sync = hub_cfg.is_project_auto_sync_for(&r.account, r.project_id);
                let locally_deleted = is_project_deleted_locally(data_dir, &r.account, r.project_id);
                let (status, detail) = if locally_deleted {
                    (
                        SyncStatus::LocalDeleted,
                        "该项目已在本机像素蛋糕中删除或移入回收站，已停止自动拉回".to_string(),
                    )
                } else if pixcake_running {
                    (
                        SyncStatus::PendingApply,
                        format!("同步仓新项目（来自 {}），等待像素蛋糕退出后导入", r.source_os),
                    )
                } else {
                    (
                        SyncStatus::RemoteOnly,
                        format!("同步仓项目（来自 {}），可一键导入本机", r.source_os),
                    )
                };
                let cover_path = resolve_cover_path(local_cfg, hub_dir, None, Some(r));
                views.push(SyncedProjectView {
                    project_id: r.project_id,
                    account: r.account.clone(),
                    name: r.project_name.clone(),
                    status,
                    auto_sync,
                    has_local: false,
                    has_remote: true,
                    thumbnail_count: r.thumbnail_count,
                    edited_count: r.edited_count,
                    star_count: r.star_count,
                    local_updated_ms: 0,
                    remote_updated_utc: Some(format_rfc3339_local(&r.updated_utc)),
                    remote_source_os: Some(r.source_os.clone()),
                    remote_source_device: Some(r.source_device_name.clone()),
                    remote_rev_id: Some(r.rev_id.clone()),
                    local_rev_id: None,
                    app_version: r.app_version.clone(),
                    status_detail: detail,
                    last_error: None,
                    unmapped_prefixes: Vec::new(),
                    remote_thumbnail_count: r.thumbnail_count,
                    remote_edited_count: r.edited_count,
                    remote_star_count: r.star_count,
                    cover_path,
                });
            }
            (None, None) => {}
        }
    }

    views.sort_by(|a, b| {
        b.auto_sync
            .cmp(&a.auto_sync)
            .then_with(|| b.local_updated_ms.cmp(&a.local_updated_ms))
            .then_with(|| b.remote_updated_utc.cmp(&a.remote_updated_utc))
    });
    Ok(views)
}

/// Push a single local project to the Sync Hub as a new verified snapshot revision.
/// Refuses to overwrite a conflicting remote head unless `force == true`.
pub fn push_project_to_hub(
    paths: &RuntimePaths,
    local_cfg: &LocalConfig,
    hub_cfg: &HubConfig,
    account: &str,
    project_id: i64,
    force: bool,
) -> Result<HubProjectHead> {
    let data_dir = Path::new(&local_cfg.pixcake_data_dir);
    let hub_dir = Path::new(&local_cfg.sync_hub_dir);
    let _hub_lock = acquire_hub_lock(
        hub_dir,
        &format!("proj-{account}-{project_id}"),
        Duration::from_secs(15),
    )?;
    let local_proj = list_local_projects(data_dir)?
        .into_iter()
        .find(|p| p.project_id == project_id && p.account == account)
        .ok_or_else(|| anyhow!("本机找不到项目 {account}/{project_id}"))?;
    if !local_proj.has_project_db {
        return Err(anyhow!("项目 {project_id} 的 project.db 缺失，无法推送。"));
    }

    let proj_hub = hub_project_dir(hub_dir, account, project_id);
    let snapshots_dir = proj_hub.join("snapshots");
    let head_file = proj_hub.join("head.json");
    let existing_head: Option<HubProjectHead> = if head_file.is_file() {
        Some(serde_json::from_str(&fs::read_to_string(&head_file)?)?)
    } else {
        None
    };

    let mut local_state = load_local_sync_state(paths);
    let key = state_key(account, project_id);
    let marker = local_state.projects.get(&key);

    let fp = compute_project_fingerprint(&local_proj)?;

    if let Some(ref head) = existing_head {
        if head.content_fingerprint == fp && !force {
            // Already identical on hub — just refresh local marker
            local_state.projects.insert(
                key,
                ProjectSyncMarker {
                    project_id,
                    account: account.to_string(),
                    last_synced_rev: head.rev_id.clone(),
                    last_synced_fingerprint: fp,
                    last_synced_utc: chrono::Utc::now().to_rfc3339(),
                },
            );
            save_local_sync_state(paths, &local_state)?;
            return Ok(head.clone());
        }
        if !force {
            let expected_rev = marker.map(|m| m.last_synced_rev.as_str());
            if expected_rev != Some(head.rev_id.as_str()) {
                return Err(anyhow!(
                    "推送被拦截：同步仓已有更新版本 ({})，请先处理冲突或选择“保留本机”。",
                    head.rev_id
                ));
            }
        }
    }

    fs::create_dir_all(&snapshots_dir)?;
    let ws_override = local_cfg.pixcake_workspace_dir.as_deref().map(Path::new);
    let exported = export_snapshot(
        data_dir,
        project_id,
        Some(account),
        &snapshots_dir,
        hub_cfg.include_originals,
        &hub_cfg.mappings,
        ws_override,
        Some(TargetOs::current()),
    )?;

    // Double-check integrity immediately after export
    verify_snapshot(&exported.snapshot_dir).context("导出后自校验失败")?;

    let snap_dir_name = exported
        .snapshot_dir
        .file_name()
        .and_then(|s| s.to_str())
        .ok_or_else(|| anyhow!("无效快照目录名"))?
        .to_string();

    let now = chrono::Utc::now().to_rfc3339();
    let rev_id = format!("rev-{}", &Uuid::new_v4().simple().to_string()[..12]);
    let parent_rev = existing_head.as_ref().map(|h| h.rev_id.clone());

    let mut history = existing_head
        .as_ref()
        .map(|h| h.history.clone())
        .unwrap_or_default();
    history.insert(
        0,
        HubRevRecord {
            rev_id: rev_id.clone(),
            parent_rev: parent_rev.clone(),
            content_fingerprint: fp.clone(),
            snapshot_dir_name: snap_dir_name.clone(),
            source_device_name: local_cfg.device_name.clone(),
            source_os: current_os_name().to_string(),
            created_utc: now.clone(),
        },
    );

    // Prune older snapshots beyond hub_cfg.max_snapshots_per_project
    let keep = hub_cfg.max_snapshots_per_project.max(2);
    if history.len() > keep {
        let removed = history.split_off(keep);
        for old in removed {
            let old_path = snapshots_dir.join(&old.snapshot_dir_name);
            if old_path.is_dir() {
                let _ = fs::remove_dir_all(&old_path);
            }
        }
    }

    let new_head = HubProjectHead {
        project_id,
        account: account.to_string(),
        project_name: local_proj.name.clone(),
        rev_id: rev_id.clone(),
        parent_rev,
        content_fingerprint: fp.clone(),
        snapshot_dir_name: snap_dir_name,
        source_device_id: local_cfg.device_id.clone(),
        source_device_name: local_cfg.device_name.clone(),
        source_os: current_os_name().to_string(),
        app_version: local_proj.app_version.clone(),
        thumbnail_count: local_proj.thumbnail_count,
        edited_count: local_proj.edited_count,
        star_count: local_proj.star_count,
        updated_utc: now.clone(),
        history,
    };
    atomic_write_json(&head_file, &new_head)?;

    local_state.projects.insert(
        key,
        ProjectSyncMarker {
            project_id,
            account: account.to_string(),
            last_synced_rev: rev_id,
            last_synced_fingerprint: fp,
            last_synced_utc: now,
        },
    );
    save_local_sync_state(paths, &local_state)?;
    Ok(new_head)
}

/// Pull the latest revision of a project from Sync Hub into local PixCake.
/// Refuses to run while PixCake is open; refuses to overwrite conflicting local changes unless `force == true`.
pub fn pull_project_from_hub(
    paths: &RuntimePaths,
    local_cfg: &LocalConfig,
    hub_cfg: &HubConfig,
    account: &str,
    project_id: i64,
    force: bool,
    allow_missing: bool,
    skip_process_check: bool,
) -> Result<ImportOutcome> {
    if !skip_process_check {
        crate::process::ensure_pixcake_closed()?;
    }

    let data_dir = Path::new(&local_cfg.pixcake_data_dir);
    let hub_dir = Path::new(&local_cfg.sync_hub_dir);
    let _hub_lock = acquire_hub_lock(
        hub_dir,
        &format!("proj-{account}-{project_id}"),
        Duration::from_secs(15),
    )?;
    let proj_hub = hub_project_dir(hub_dir, account, project_id);
    let head_file = proj_hub.join("head.json");
    if !head_file.is_file() {
        return Err(anyhow!("同步仓中不存在项目 {account}/{project_id}"));
    }
    let head: HubProjectHead = serde_json::from_str(&fs::read_to_string(&head_file)?)?;
    let snap_dir = proj_hub.join("snapshots").join(&head.snapshot_dir_name);
    if !snap_dir.is_dir() {
        return Err(anyhow!("同步仓快照目录缺失：{}", snap_dir.display()));
    }

    let mut local_state = load_local_sync_state(paths);
    let key = state_key(account, project_id);
    let local_proj = list_local_projects(data_dir)?
        .into_iter()
        .find(|p| p.project_id == project_id && p.account == account);

    let mut allow_update = false;
    if let Some(ref lp) = local_proj {
        let local_fp = compute_project_fingerprint(lp)?;
        if local_fp == head.content_fingerprint && !force {
            local_state.projects.insert(
                key,
                ProjectSyncMarker {
                    project_id,
                    account: account.to_string(),
                    last_synced_rev: head.rev_id.clone(),
                    last_synced_fingerprint: local_fp,
                    last_synced_utc: chrono::Utc::now().to_rfc3339(),
                },
            );
            save_local_sync_state(paths, &local_state)?;
            let report = crate::snapshot::inspect_snapshot(
                &snap_dir,
                data_dir,
                &hub_cfg.mappings,
                Some(account),
                local_cfg.pixcake_workspace_dir.as_deref().map(Path::new),
                true,
            )?;
            return Ok(ImportOutcome {
                report,
                applied: false,
                journal_dir: None,
                extend_id_updated: 0,
                import_parent_updated: 0,
            });
        }
        if !force {
            let marker = local_state.projects.get(&key);
            let is_known_ancestor = head
                .history
                .iter()
                .any(|h| h.content_fingerprint == local_fp);
            let local_unchanged = is_known_ancestor
                || marker
                    .map(|m| m.last_synced_fingerprint == local_fp)
                    .unwrap_or(false);
            if !local_unchanged {
                return Err(anyhow!(
                    "拉取被拦截：本机项目 {project_id} 有未同步修改，存在冲突；请在界面选择“采用对端”或“保留本机”。"
                ));
            }
        }
        allow_update = true;
    }

    let journal_root = if paths.portable {
        Some(paths.app_dir.join("backups"))
    } else {
        None
    };

    let outcome = import_snapshot(
        &snap_dir,
        data_dir,
        &hub_cfg.mappings,
        &ImportOptions {
            account_override: Some(account),
            workspace_override: local_cfg.pixcake_workspace_dir.as_deref().map(Path::new),
            apply: true,
            allow_missing,
            allow_update,
            journal_root: journal_root.as_deref(),
            skip_process_check,
        },
    )?;

    // Recompute fingerprint on local imported project so local marker matches exactly
    let refreshed_fp = list_local_projects(data_dir)?
        .into_iter()
        .find(|p| p.project_id == project_id && p.account == account)
        .and_then(|lp| compute_project_fingerprint(&lp).ok())
        .unwrap_or_else(|| head.content_fingerprint.clone());

    local_state.projects.insert(
        key,
        ProjectSyncMarker {
            project_id,
            account: account.to_string(),
            last_synced_rev: head.rev_id,
            last_synced_fingerprint: refreshed_fp,
            last_synced_utc: chrono::Utc::now().to_rfc3339(),
        },
    );
    save_local_sync_state(paths, &local_state)?;
    Ok(outcome)
}

pub fn resolve_conflict(
    paths: &RuntimePaths,
    local_cfg: &LocalConfig,
    hub_cfg: &HubConfig,
    account: &str,
    project_id: i64,
    resolution: ConflictResolution,
    skip_process_check: bool,
) -> Result<String> {
    match resolution {
        ConflictResolution::KeepLocal => {
            if !skip_process_check {
                crate::process::ensure_pixcake_closed()?;
            }
            let head = push_project_to_hub(paths, local_cfg, hub_cfg, account, project_id, true)?;
            Ok(format!("已保留本机版本并推送至同步仓（{}）", head.rev_id))
        }
        ConflictResolution::UseRemote => {
            let outcome = pull_project_from_hub(
                paths,
                local_cfg,
                hub_cfg,
                account,
                project_id,
                true,
                false,
                skip_process_check,
            )?;
            let bak = outcome
                .journal_dir
                .map(|p| p.to_string_lossy().into_owned())
                .unwrap_or_default();
            Ok(format!("已采用对端版本并自动备份原项目：{bak}"))
        }
    }
}

fn format_rfc3339_local(ts: &str) -> String {
    chrono::DateTime::parse_from_rfc3339(ts)
        .map(|dt| {
            dt.with_timezone(&chrono::Local)
                .format("%Y-%m-%d %H:%M")
                .to_string()
        })
        .unwrap_or_else(|_| ts.chars().take(16).collect::<String>().replace('T', " "))
}

fn looks_like_file_path(raw: &str) -> bool {
    let norm = raw.replace('\\', "/");
    let last = norm.rsplit('/').next().unwrap_or("");
    if let Some((_, ext)) = last.rsplit_once('.') {
        matches!(
            ext.to_ascii_lowercase().as_str(),
            "jpg" | "jpeg" | "png" | "webp" | "tif" | "tiff" | "arw" | "cr2" | "cr3" | "nef" | "dng" | "raf" | "orf" | "rw2" | "heic" | "psd"
        )
    } else {
        false
    }
}

/// Inspect rich detail for one project (dual-OS counts, mapped original root path,
/// missing original file names, and Sync Hub snapshot history).
pub fn inspect_project_detail(
    local_cfg: &LocalConfig,
    hub_cfg: &HubConfig,
    account: &str,
    project_id: i64,
) -> Result<ProjectDetailInfo> {
    let data_dir = Path::new(&local_cfg.pixcake_data_dir);
    let hub_dir = Path::new(&local_cfg.sync_hub_dir);

    let local_proj = list_local_projects(data_dir)
        .unwrap_or_default()
        .into_iter()
        .find(|p| p.project_id == project_id && p.account == account);

    let proj_hub = hub_project_dir(hub_dir, account, project_id);
    let head_file = proj_hub.join("head.json");
    let remote_head: Option<HubProjectHead> = if head_file.is_file() {
        fs::read_to_string(&head_file)
            .ok()
            .and_then(|s| serde_json::from_str(&s).ok())
    } else {
        None
    };

    let cover_path = resolve_cover_path(
        local_cfg,
        hub_dir,
        local_proj.as_ref(),
        remote_head.as_ref(),
    );

    let mut sample_raw_path: Option<String> = local_proj
        .as_ref()
        .and_then(|l| l.index_row.get("path").and_then(|v| v.as_str()))
        .and_then(|raw| split_project_paths(raw, &[]).into_iter().next())
        .or_else(|| {
            local_proj
                .as_ref()
                .and_then(|l| l.index_row.get("lastSelectImagePath").and_then(|v| v.as_str()))
                .filter(|s| !s.trim().is_empty())
                .map(|s| s.trim().to_string())
        });

    let mut missing_originals = Vec::new();
    let mut missing_originals_total = 0usize;
    let mut missing_raw_paths = Vec::new();
    let mut history = Vec::new();

    if let Some(ref head) = remote_head {
        let snap_dir = proj_hub.join("snapshots").join(&head.snapshot_dir_name);
        let manifest_path = snap_dir.join("manifest.json");
        if manifest_path.is_file() {
            if let Ok(text) = fs::read_to_string(&manifest_path) {
                if let Ok(manifest) = serde_json::from_str::<SnapshotManifest>(&text) {
                    for entry in &manifest.path_references {
                        if entry.kind != "original" {
                            continue;
                        }
                        if sample_raw_path.is_none() && !entry.windows_path.trim().is_empty() {
                            sample_raw_path = Some(entry.windows_path.clone());
                        }
                        if entry.state == "copied" || is_ephemeral_cache_path(&entry.windows_path) {
                            continue;
                        }
                        if resolve_local_file(&entry.windows_path, &hub_cfg.mappings).is_none() {
                            missing_originals_total += 1;
                            missing_raw_paths.push(entry.windows_path.clone());
                            if missing_originals.len() < 40 {
                                let norm = entry.windows_path.replace('\\', "/");
                                let display = norm
                                    .rsplit('/')
                                    .next()
                                    .filter(|s| !s.is_empty())
                                    .unwrap_or(&norm)
                                    .to_string();
                                if !missing_originals.contains(&display) {
                                    missing_originals.push(display);
                                }
                            }
                        }
                    }
                }
            }
        }

        let snaps_root = proj_hub.join("snapshots");
        let mut seen_rev = std::collections::HashSet::new();
        for rec in &head.history {
            if !seen_rev.insert(rec.rev_id.clone()) {
                continue;
            }
            history.push(HistoryRevView {
                rev_id: rec.rev_id.clone(),
                parent_rev: rec.parent_rev.clone(),
                source_device_name: rec.source_device_name.clone(),
                source_os: rec.source_os.clone(),
                created_utc: format_rfc3339_local(&rec.created_utc),
                snapshot_dir_name: rec.snapshot_dir_name.clone(),
                is_current_head: rec.rev_id == head.rev_id,
                snapshot_available: snaps_root.join(&rec.snapshot_dir_name).is_dir(),
            });
        }
        if seen_rev.insert(head.rev_id.clone()) {
            history.insert(
                0,
                HistoryRevView {
                    rev_id: head.rev_id.clone(),
                    parent_rev: head.parent_rev.clone(),
                    source_device_name: head.source_device_name.clone(),
                    source_os: head.source_os.clone(),
                    created_utc: format_rfc3339_local(&head.updated_utc),
                    snapshot_dir_name: head.snapshot_dir_name.clone(),
                    is_current_head: true,
                    snapshot_available: snaps_root.join(&head.snapshot_dir_name).is_dir(),
                },
            );
        }
    }

    let root_candidate = sample_raw_path.as_deref().map(|p| {
        if looks_like_file_path(p) {
            parent_dir_string(p).unwrap_or_else(|| p.to_string())
        } else {
            p.to_string()
        }
    });

    let windows_root_path = root_candidate
        .as_deref()
        .and_then(|p| translate_path(p, TargetOs::Windows, &hub_cfg.mappings));
    let mac_root_path = root_candidate
        .as_deref()
        .and_then(|p| translate_path(p, TargetOs::MacOs, &hub_cfg.mappings));
    let local_root_path = match TargetOs::current() {
        TargetOs::Windows => windows_root_path.clone(),
        TargetOs::MacOs => mac_root_path.clone(),
    };
    let local_root_exists = local_root_path
        .as_deref()
        .map(|p| Path::new(p).exists())
        .unwrap_or(false);

    let unmapped_prefixes =
        detect_unmapped_prefixes(&missing_raw_paths, TargetOs::current(), &hub_cfg.mappings);

    let name = local_proj
        .as_ref()
        .map(|l| l.name.clone())
        .or_else(|| remote_head.as_ref().map(|r| r.project_name.clone()))
        .unwrap_or_else(|| format!("项目 {project_id}"));

    Ok(ProjectDetailInfo {
        project_id,
        account: account.to_string(),
        name,
        cover_path,
        has_local: local_proj.is_some(),
        has_remote: remote_head.is_some(),
        local_thumbnail_count: local_proj.as_ref().map(|l| l.thumbnail_count).unwrap_or(0),
        local_edited_count: local_proj.as_ref().map(|l| l.edited_count).unwrap_or(0),
        local_star_count: local_proj.as_ref().map(|l| l.star_count).unwrap_or(0),
        local_updated_ms: local_proj.as_ref().map(|l| l.update_time).unwrap_or(0),
        remote_thumbnail_count: remote_head.as_ref().map(|r| r.thumbnail_count).unwrap_or(0),
        remote_edited_count: remote_head.as_ref().map(|r| r.edited_count).unwrap_or(0),
        remote_star_count: remote_head.as_ref().map(|r| r.star_count).unwrap_or(0),
        remote_updated_utc: remote_head.as_ref().map(|r| format_rfc3339_local(&r.updated_utc)),
        remote_source_os: remote_head.as_ref().map(|r| r.source_os.clone()),
        remote_source_device: remote_head.as_ref().map(|r| r.source_device_name.clone()),
        remote_rev_id: remote_head.as_ref().map(|r| r.rev_id.clone()),
        windows_root_path,
        mac_root_path,
        local_root_path,
        local_root_exists,
        missing_originals,
        missing_originals_total,
        unmapped_prefixes,
        history,
    })
}

/// Restore a specific historical snapshot revision from Sync Hub into local PixCake
/// (generates a transactional backup before modifying local databases).
pub fn restore_project_revision(
    paths: &RuntimePaths,
    local_cfg: &LocalConfig,
    hub_cfg: &HubConfig,
    account: &str,
    project_id: i64,
    rev_id: &str,
    allow_missing: bool,
    skip_process_check: bool,
) -> Result<ImportOutcome> {
    if !skip_process_check {
        crate::process::ensure_pixcake_closed()?;
    }

    let data_dir = Path::new(&local_cfg.pixcake_data_dir);
    let hub_dir = Path::new(&local_cfg.sync_hub_dir);
    let _hub_lock = acquire_hub_lock(
        hub_dir,
        &format!("proj-{account}-{project_id}"),
        Duration::from_secs(15),
    )?;
    let proj_hub = hub_project_dir(hub_dir, account, project_id);
    let head_file = proj_hub.join("head.json");
    if !head_file.is_file() {
        return Err(anyhow!("同步仓中不存在项目 {account}/{project_id}"));
    }
    let head: HubProjectHead = serde_json::from_str(&fs::read_to_string(&head_file)?)?;
    let (snap_dir_name, target_fp) = if head.rev_id == rev_id {
        (head.snapshot_dir_name.clone(), head.content_fingerprint.clone())
    } else if let Some(rec) = head.history.iter().find(|r| r.rev_id == rev_id) {
        (rec.snapshot_dir_name.clone(), rec.content_fingerprint.clone())
    } else {
        return Err(anyhow!("未在同步仓历史中找到版本 {rev_id}"));
    };

    let snap_dir = proj_hub.join("snapshots").join(&snap_dir_name);
    if !snap_dir.is_dir() {
        return Err(anyhow!(
            "该历史快照已被清理，目录不存在：{}",
            snap_dir.display()
        ));
    }

    let local_exists = list_local_projects(data_dir)?
        .into_iter()
        .any(|p| p.project_id == project_id && p.account == account);

    let journal_root = if paths.portable {
        Some(paths.app_dir.join("backups"))
    } else {
        None
    };

    let outcome = import_snapshot(
        &snap_dir,
        data_dir,
        &hub_cfg.mappings,
        &ImportOptions {
            account_override: Some(account),
            workspace_override: local_cfg.pixcake_workspace_dir.as_deref().map(Path::new),
            apply: true,
            allow_missing,
            allow_update: local_exists,
            journal_root: journal_root.as_deref(),
            skip_process_check,
        },
    )?;

    let refreshed_fp = list_local_projects(data_dir)?
        .into_iter()
        .find(|p| p.project_id == project_id && p.account == account)
        .and_then(|lp| compute_project_fingerprint(&lp).ok())
        .unwrap_or(target_fp);

    let mut local_state = load_local_sync_state(paths);
    local_state.projects.insert(
        state_key(account, project_id),
        ProjectSyncMarker {
            project_id,
            account: account.to_string(),
            last_synced_rev: rev_id.to_string(),
            last_synced_fingerprint: refreshed_fp,
            last_synced_utc: chrono::Utc::now().to_rfc3339(),
        },
    );
    save_local_sync_state(paths, &local_state)?;
    Ok(outcome)
}

/// Restore a specific revision and automatically disable `auto_sync` when restoring a non-HEAD
/// historical revision so the background daemon does not immediately overwrite it with HEAD.
pub fn restore_project_revision_and_sync_state(
    paths: &RuntimePaths,
    local_cfg: &LocalConfig,
    hub_cfg: &mut HubConfig,
    account: &str,
    project_id: i64,
    rev_id: &str,
    allow_missing: bool,
    skip_process_check: bool,
) -> Result<(ImportOutcome, bool)> {
    let hub_dir = Path::new(&local_cfg.sync_hub_dir);
    let head_file = hub_project_dir(hub_dir, account, project_id).join("head.json");
    let is_historical_rev = if head_file.is_file() {
        fs::read_to_string(&head_file)
            .ok()
            .and_then(|s| serde_json::from_str::<HubProjectHead>(&s).ok())
            .map(|head| head.rev_id != rev_id)
            .unwrap_or(false)
    } else {
        false
    };

    let outcome = restore_project_revision(
        paths,
        local_cfg,
        hub_cfg,
        account,
        project_id,
        rev_id,
        allow_missing,
        skip_process_check,
    )?;

    let mut disabled_auto_sync = false;
    if is_historical_rev && hub_cfg.is_project_auto_sync_for(account, project_id) {
        if !local_cfg.sync_hub_dir.trim().is_empty() {
            let updated = mutate_hub_config(hub_dir, |cfg| {
                cfg.set_project_auto_sync_for(account, project_id, false);
                cfg.updated_by = local_cfg.device_name.clone();
                Ok(())
            })?;
            *hub_cfg = updated;
        } else {
            hub_cfg.set_project_auto_sync_for(account, project_id, false);
            hub_cfg.updated_by = local_cfg.device_name.clone();
        }
        disabled_auto_sync = true;
    }

    Ok((outcome, disabled_auto_sync))
}

/// Auto-heal missing or outdated local baseline markers for projects whose local content
/// fingerprint already matches the remote Sync Hub HEAD (e.g. after switching between portable
/// and installed standard mode). Prevents spurious "no common baseline" conflicts on future edits.
pub fn heal_synced_markers(paths: &RuntimePaths, local_cfg: &LocalConfig) -> Result<usize> {
    let data_dir = Path::new(&local_cfg.pixcake_data_dir);
    let hub_dir = Path::new(&local_cfg.sync_hub_dir);
    let local_list = list_local_projects(data_dir).unwrap_or_default();
    let hub_heads = load_hub_heads(hub_dir);
    if local_list.is_empty() || hub_heads.is_empty() {
        return Ok(0);
    }

    let mut remote_map: HashMap<String, HubProjectHead> = HashMap::new();
    for head in hub_heads {
        remote_map.insert(state_key(&head.account, head.project_id), head);
    }

    let mut local_state = load_local_sync_state(paths);
    let mut healed = 0usize;
    let now = chrono::Utc::now().to_rfc3339();

    for l in &local_list {
        if !l.has_project_db {
            continue;
        }
        let key = state_key(&l.account, l.project_id);
        let Some(r) = remote_map.get(&key) else {
            continue;
        };
        let already_matches = local_state
            .projects
            .get(&key)
            .map(|m| {
                m.last_synced_rev == r.rev_id
                    && m.last_synced_fingerprint == r.content_fingerprint
            })
            .unwrap_or(false);
        if already_matches {
            continue;
        }
        let Ok(local_fp) = compute_project_fingerprint(l) else {
            continue;
        };
        if local_fp == r.content_fingerprint {
            local_state.projects.insert(
                key,
                ProjectSyncMarker {
                    project_id: l.project_id,
                    account: l.account.clone(),
                    last_synced_rev: r.rev_id.clone(),
                    last_synced_fingerprint: local_fp,
                    last_synced_utc: now.clone(),
                },
            );
            healed += 1;
        }
    }

    if healed > 0 {
        save_local_sync_state(paths, &local_state)?;
    }
    Ok(healed)
}

/// Roll back a transactional import/update backup and reconcile `local-state.json` + `HubConfig`:
/// - Updates (or clears) the local sync marker to match the rolled-back database content.
/// - Automatically disables `auto_sync` for the rolled-back project so the background daemon
///   does not immediately pull the newer remote revision and overwrite the rollback.
pub fn rollback_backup_and_sync_state(
    paths: &RuntimePaths,
    local_cfg: &LocalConfig,
    hub_cfg: &mut HubConfig,
    journal_dir: &Path,
    skip_process_check: bool,
) -> Result<(ImportJournalState, bool)> {
    let st = rollback_import(journal_dir, skip_process_check)?;

    let data_dir = Path::new(&local_cfg.pixcake_data_dir);
    let hub_dir = Path::new(&local_cfg.sync_hub_dir);
    let key = state_key(&st.account, st.project_id);
    let mut local_state = load_local_sync_state(paths);

    let local_fp = list_local_projects(data_dir)
        .ok()
        .and_then(|list| {
            list.into_iter()
                .find(|p| p.project_id == st.project_id && p.account == st.account)
        })
        .and_then(|lp| compute_project_fingerprint(&lp).ok());

    let head_file = hub_project_dir(hub_dir, &st.account, st.project_id).join("head.json");
    let matched_rev = if let (Some(fp), true) = (&local_fp, head_file.is_file()) {
        fs::read_to_string(&head_file)
            .ok()
            .and_then(|s| serde_json::from_str::<HubProjectHead>(&s).ok())
            .and_then(|head| {
                if head.content_fingerprint == *fp {
                    Some((head.rev_id, fp.clone()))
                } else {
                    head.history
                        .into_iter()
                        .find(|h| h.content_fingerprint == *fp)
                        .map(|h| (h.rev_id, fp.clone()))
                }
            })
    } else {
        None
    };

    if let Some((rev_id, fp)) = matched_rev {
        local_state.projects.insert(
            key,
            ProjectSyncMarker {
                project_id: st.project_id,
                account: st.account.clone(),
                last_synced_rev: rev_id,
                last_synced_fingerprint: fp,
                last_synced_utc: chrono::Utc::now().to_rfc3339(),
            },
        );
    } else {
        local_state.projects.remove(&key);
    }
    save_local_sync_state(paths, &local_state)?;

    let mut disabled_auto_sync = false;
    if hub_cfg.is_project_auto_sync_for(&st.account, st.project_id) {
        if !local_cfg.sync_hub_dir.trim().is_empty() {
            match mutate_hub_config(hub_dir, |cfg| {
                cfg.set_project_auto_sync_for(&st.account, st.project_id, false);
                cfg.updated_by = local_cfg.device_name.clone();
                Ok(())
            }) {
                Ok(updated) => {
                    *hub_cfg = updated;
                }
                Err(_) => {
                    hub_cfg.set_project_auto_sync_for(&st.account, st.project_id, false);
                    hub_cfg.updated_by = local_cfg.device_name.clone();
                }
            }
        } else {
            hub_cfg.set_project_auto_sync_for(&st.account, st.project_id, false);
            hub_cfg.updated_by = local_cfg.device_name.clone();
        }
        disabled_auto_sync = true;
    }

    Ok((st, disabled_auto_sync))
}
