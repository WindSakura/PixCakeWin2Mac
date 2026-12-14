use pixcake_core::config::{
    current_os_name, load_local_config, mutate_hub_config, save_local_config, HubConfig,
    LocalConfig, PathMappingRule,
};
use pixcake_core::daemon::{DaemonStatusSnapshot, SyncEngineService, SyncProgressEvent};
use pixcake_core::hub::{
    hub_project_dir, inspect_project_detail, pull_project_from_hub, push_project_to_hub,
    resolve_conflict as core_resolve_conflict, restore_project_revision_and_sync_state,
    rollback_backup_and_sync_state, ConflictResolution, HubProjectHead, ProjectDetailInfo,
};
use pixcake_core::paths::{
    is_mac_abs_path, is_windows_abs_path, normalize_mac_path, normalize_windows_path,
    reject_symlink,
};
use pixcake_core::snapshot::ImportJournalState;
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, VecDeque};
use std::fs;
use std::io::Cursor;
use std::path::{Path, PathBuf};
use std::sync::{Arc, LazyLock, Mutex};
use std::time::UNIX_EPOCH;
use tauri::{AppHandle, Emitter, Manager, State};
use tauri_plugin_dialog::DialogExt;

const COVER_MEM_CACHE_CAP: usize = 256;
const COVER_DISK_CACHE_MAX_FILES: usize = 400;
const COVER_DISK_CACHE_TRIM_TO: usize = 360;

struct CoverLruCache {
    map: HashMap<String, Vec<u8>>,
    order: VecDeque<String>,
}

impl CoverLruCache {
    fn new() -> Self {
        Self {
            map: HashMap::with_capacity(COVER_MEM_CACHE_CAP),
            order: VecDeque::with_capacity(COVER_MEM_CACHE_CAP),
        }
    }

    fn get(&mut self, key: &str) -> Option<Vec<u8>> {
        let val = self.map.get(key)?.clone();
        self.touch(key);
        Some(val)
    }

    fn insert(&mut self, key: String, value: Vec<u8>) {
        if self.map.contains_key(&key) {
            self.map.insert(key.clone(), value);
            self.touch(&key);
            return;
        }
        while self.map.len() >= COVER_MEM_CACHE_CAP {
            if let Some(oldest) = self.order.pop_front() {
                self.map.remove(&oldest);
            } else {
                break;
            }
        }
        self.order.push_back(key.clone());
        self.map.insert(key, value);
    }

    fn touch(&mut self, key: &str) {
        if let Some(pos) = self.order.iter().position(|k| k == key) {
            if pos + 1 != self.order.len() {
                if let Some(k) = self.order.remove(pos) {
                    self.order.push_back(k);
                }
            }
        }
    }
}

static COVER_THUMB_CACHE: LazyLock<Mutex<CoverLruCache>> =
    LazyLock::new(|| Mutex::new(CoverLruCache::new()));
static COVER_DISK_PRUNE_LOCK: LazyLock<Mutex<()>> = LazyLock::new(|| Mutex::new(()));

fn fnv1a_64_hex(input: &str) -> String {
    let mut hash: u64 = 0xcbf29ce484222325;
    for &byte in input.as_bytes() {
        hash ^= u64::from(byte);
        hash = hash.wrapping_mul(0x100000001b3);
    }
    format!("{hash:016x}")
}

fn write_cover_disk_cache(cache_dir: &Path, hash_hex: &str, disk_file: &Path, bytes: &[u8]) {
    if fs::create_dir_all(cache_dir).is_err() {
        return;
    }
    let tmp_file = cache_dir.join(format!(".{hash_hex}.{}.tmp", uuid::Uuid::new_v4().simple()));
    if fs::write(&tmp_file, bytes).is_err() {
        let _ = fs::remove_file(&tmp_file);
        return;
    }
    if fs::rename(&tmp_file, disk_file).is_err() {
        let _ = fs::remove_file(&tmp_file);
        return;
    }
    prune_cover_disk_cache(cache_dir);
}

fn prune_cover_disk_cache(cache_dir: &Path) {
    let Ok(_guard) = COVER_DISK_PRUNE_LOCK.try_lock() else {
        return;
    };
    let Ok(rd) = fs::read_dir(cache_dir) else {
        return;
    };
    let entries: Vec<fs::DirEntry> = rd
        .flatten()
        .filter(|e| {
            e.path()
                .extension()
                .and_then(|ext| ext.to_str())
                .map(|ext| ext.eq_ignore_ascii_case("jpg"))
                .unwrap_or(false)
        })
        .collect();
    if entries.len() <= COVER_DISK_CACHE_MAX_FILES {
        return;
    }
    let mut dated: Vec<(u64, PathBuf)> = entries
        .into_iter()
        .map(|e| {
            let mtime = e
                .metadata()
                .ok()
                .and_then(|m| m.modified().ok())
                .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                .map(|d| d.as_secs())
                .unwrap_or(0);
            (mtime, e.path())
        })
        .collect();
    dated.sort_unstable_by_key(|(mtime, _)| *mtime);
    let remove_count = dated.len().saturating_sub(COVER_DISK_CACHE_TRIM_TO);
    for (_, path) in dated.into_iter().take(remove_count) {
        let _ = fs::remove_file(path);
    }
}

fn quick_project_label(hub_dir: &str, account: &str, project_id: i64) -> String {
    if !hub_dir.trim().is_empty() {
        let head_file = hub_project_dir(Path::new(hub_dir), account, project_id).join("head.json");
        if let Ok(raw) = fs::read_to_string(&head_file) {
            if let Ok(head) = serde_json::from_str::<HubProjectHead>(&raw) {
                let name = head.project_name.trim();
                if !name.is_empty() {
                    return name.to_string();
                }
            }
        }
    }
    format!("项目 {project_id}")
}

fn quick_rollback_target(journal_dir: &Path) -> (Option<i64>, String) {
    let state_file = journal_dir.join("state.json");
    if let Ok(raw) = fs::read_to_string(&state_file) {
        if let Ok(st) = serde_json::from_str::<ImportJournalState>(&raw) {
            let name = st.project_name.trim();
            let label = if name.is_empty() {
                format!("项目 {}", st.project_id)
            } else {
                name.to_string()
            };
            return (Some(st.project_id), label);
        }
    }
    (None, "回滚备份".to_string())
}

pub struct AppState {
    pub service: Arc<SyncEngineService>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FullConfigPayload {
    pub local: LocalConfig,
    pub hub: HubConfig,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MappingCheckResult {
    pub id: String,
    pub reachable: bool,
    pub checked_path: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MountedVolumeInfo {
    pub name: String,
    pub path: String,
}

fn annotate_macos_tcc_error(err: impl std::fmt::Display) -> String {
    let raw = err.to_string();
    #[cfg(target_os = "macos")]
    {
        let lower = raw.to_ascii_lowercase();
        if lower.contains("permission denied") || lower.contains("operation not permitted") {
            return format!(
                "{raw}（macOS 权限提示：请前往「系统设置 → 隐私与安全性 → 文件与文件夹」允许 PixCake Sync 访问外置/可移动宗卷）"
            );
        }
    }
    raw
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProjectRef {
    pub account: String,
    pub project_id: i64,
    #[serde(default)]
    pub name: Option<String>,
}

struct ProgressGuard<'a> {
    svc: &'a SyncEngineService,
    operation: &'static str,
    total: usize,
}

impl Drop for ProgressGuard<'_> {
    fn drop(&mut self) {
        self.svc.emit_progress(SyncProgressEvent {
            active: false,
            operation: self.operation.into(),
            current: self.total,
            total: self.total,
            project_id: None,
            project_name: String::new(),
            phase: "done".into(),
        });
    }
}

#[tauri::command]
pub async fn get_status(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<DaemonStatusSnapshot, String> {
    let svc = state.service.clone();
    let res = tauri::async_runtime::spawn_blocking(move || {
        svc.get_status_snapshot().map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?;
    if let Ok(snap) = &res {
        crate::refresh_tray_status(&app, snap);
    }
    res
}

#[tauri::command]
pub fn get_configs(state: State<'_, AppState>) -> Result<FullConfigPayload, String> {
    let (mut local, hub) = state.service.load_configs().map_err(|e| e.to_string())?;
    local.launch_at_login = crate::autostart::is_autostart_enabled();
    Ok(FullConfigPayload { local, hub })
}

#[tauri::command]
pub fn save_configs(
    app: AppHandle,
    state: State<'_, AppState>,
    mut local: LocalConfig,
    mut hub: HubConfig,
) -> Result<FullConfigPayload, String> {
    if state.service.paths.portable && local.launch_at_login {
        return Err(
            "便携模式为保证零系统目录残留，不支持开启系统开机自启动；如需开机自启请使用标准安装版。"
                .to_string(),
        );
    }

    let current_auto = crate::autostart::is_autostart_enabled();
    if local.launch_at_login != current_auto {
        let applied = crate::autostart::set_autostart_enabled(local.launch_at_login)
            .map_err(|e| e.to_string())?;
        local.launch_at_login = applied;
        state.service.log(
            "info",
            if applied {
                "已开启开机自启动（后台静默常驻）"
            } else {
                "已关闭开机自启动"
            },
        );
    }

    for rule in &mut hub.mappings {
        rule.windows_prefix = normalize_windows_path(&rule.windows_prefix);
        rule.mac_prefix = normalize_mac_path(&rule.mac_prefix);
        if !is_windows_abs_path(&rule.windows_prefix) {
            return Err(format!(
                "映射「{}」的 Windows 前缀无效（需为盘符或 UNC 路径，如 V:/ 或 //NAS/Photos）：{}",
                rule.label, rule.windows_prefix
            ));
        }
        if !is_mac_abs_path(&rule.mac_prefix) {
            return Err(format!(
                "映射「{}」的 macOS 前缀无效（需以 / 开头，如 /Volumes/Photos）：{}",
                rule.label, rule.mac_prefix
            ));
        }
    }
    local.poll_interval_secs = local.poll_interval_secs.clamp(5, 3600);
    hub.max_snapshots_per_project = hub.max_snapshots_per_project.clamp(2, 50);
    hub.updated_utc = chrono::Utc::now().to_rfc3339();
    hub.updated_by = local.device_name.clone();

    save_local_config(&state.service.paths, &local).map_err(|e| e.to_string())?;
    let merged_hub = if !local.sync_hub_dir.trim().is_empty() {
        let mappings = hub.mappings;
        let selection_mode = hub.selection_mode;
        let include_originals = hub.include_originals;
        let max_snapshots_per_project = hub.max_snapshots_per_project;
        let updated_utc = hub.updated_utc;
        let updated_by = hub.updated_by;
        mutate_hub_config(Path::new(&local.sync_hub_dir), |disk_hub| {
            disk_hub.mappings = mappings;
            disk_hub.selection_mode = selection_mode;
            disk_hub.include_originals = include_originals;
            disk_hub.max_snapshots_per_project = max_snapshots_per_project;
            disk_hub.updated_utc = updated_utc;
            disk_hub.updated_by = updated_by;
            Ok(())
        })
        .map_err(|e| e.to_string())?
    } else {
        hub
    };
    state.service.clear_all_failures();
    state
        .service
        .log("info", "配置已更新并同步至 Sync Hub");
    crate::spawn_tray_refresh(app, state.service.clone());
    Ok(FullConfigPayload {
        local,
        hub: merged_hub,
    })
}

#[tauri::command]
pub fn set_autostart(state: State<'_, AppState>, enabled: bool) -> Result<bool, String> {
    if state.service.paths.portable && enabled {
        return Err(
            "便携模式为保证零系统目录残留，不支持开启系统开机自启动；如需开机自启请使用标准安装版。"
                .to_string(),
        );
    }
    let applied = crate::autostart::set_autostart_enabled(enabled).map_err(|e| e.to_string())?;
    if let Ok(mut local) = load_local_config(&state.service.paths) {
        local.launch_at_login = applied;
        let _ = save_local_config(&state.service.paths, &local);
    }
    state.service.log(
        "info",
        if applied {
            "已开启开机自启动（登录后自动后台常驻同步）"
        } else {
            "已关闭开机自启动"
        },
    );
    Ok(applied)
}

#[tauri::command]
pub async fn trigger_sync_now(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<DaemonStatusSnapshot, String> {
    let svc = state.service.clone();
    let res = tauri::async_runtime::spawn_blocking(move || {
        svc.run_sync_cycle(true).map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?;
    if let Ok(snap) = &res {
        crate::refresh_tray_status(&app, snap);
    }
    res
}

#[tauri::command]
pub fn set_auto_sync_paused(
    app: AppHandle,
    state: State<'_, AppState>,
    paused: bool,
) -> Result<DaemonStatusSnapshot, String> {
    let mut local = load_local_config(&state.service.paths).map_err(|e| e.to_string())?;
    local.auto_sync_paused = paused;
    save_local_config(&state.service.paths, &local).map_err(|e| e.to_string())?;
    state.service.log(
        "info",
        if paused {
            "已暂停后台自动同步"
        } else {
            "已恢复后台自动同步"
        },
    );
    let snap = state
        .service
        .get_status_snapshot()
        .map_err(|e| e.to_string())?;
    crate::refresh_tray_status(&app, &snap);
    Ok(snap)
}

#[tauri::command]
pub fn set_project_auto_sync(
    app: AppHandle,
    state: State<'_, AppState>,
    project_id: i64,
    enabled: bool,
    account: Option<String>,
) -> Result<DaemonStatusSnapshot, String> {
    let local = load_local_config(&state.service.paths).map_err(|e| e.to_string())?;
    let hub_dir = PathBuf::from(&local.sync_hub_dir);
    let device_name = local.device_name;
    mutate_hub_config(&hub_dir, |hub| {
        if let Some(acc) = account.as_deref().filter(|s| !s.trim().is_empty()) {
            hub.set_project_auto_sync_for(acc, project_id, enabled);
        } else {
            hub.set_project_auto_sync(project_id, enabled);
        }
        hub.updated_by = device_name;
        Ok(())
    })
    .map_err(|e| e.to_string())?;
    state.service.log(
        "info",
        format!(
            "项目 {project_id} 自动同步已{}",
            if enabled { "开启" } else { "关闭" }
        ),
    );
    let snap = state
        .service
        .get_status_snapshot()
        .map_err(|e| e.to_string())?;
    crate::refresh_tray_status(&app, &snap);
    Ok(snap)
}

#[tauri::command]
pub fn batch_set_project_auto_sync(
    app: AppHandle,
    state: State<'_, AppState>,
    project_ids: Vec<i64>,
    enabled: bool,
    items: Option<Vec<ProjectRef>>,
) -> Result<DaemonStatusSnapshot, String> {
    let has_items = items.as_ref().map(|v| !v.is_empty()).unwrap_or(false);
    if project_ids.is_empty() && !has_items {
        return Err("请先选择至少一个项目".to_string());
    }
    let local = load_local_config(&state.service.paths).map_err(|e| e.to_string())?;
    let hub_dir = PathBuf::from(&local.sync_hub_dir);
    let device_name = local.device_name;
    let mut count = 0usize;
    mutate_hub_config(&hub_dir, |hub| {
        count = if let Some(refs) = items.filter(|v| !v.is_empty()) {
            let mut seen = std::collections::HashSet::new();
            for item in &refs {
                if seen.insert((item.account.clone(), item.project_id)) {
                    hub.set_project_auto_sync_for(&item.account, item.project_id, enabled);
                }
            }
            seen.len()
        } else {
            let mut unique_ids = project_ids;
            unique_ids.sort_unstable();
            unique_ids.dedup();
            for pid in &unique_ids {
                hub.set_project_auto_sync(*pid, enabled);
            }
            unique_ids.len()
        };
        hub.updated_by = device_name;
        Ok(())
    })
    .map_err(|e| e.to_string())?;
    state.service.log(
        "info",
        format!(
            "已批量{} {} 个项目的自动同步",
            if enabled { "开启" } else { "关闭" },
            count
        ),
    );
    let snap = state
        .service
        .get_status_snapshot()
        .map_err(|e| e.to_string())?;
    crate::refresh_tray_status(&app, &snap);
    Ok(snap)
}

#[tauri::command]
pub async fn batch_push_projects(
    app: AppHandle,
    state: State<'_, AppState>,
    items: Vec<ProjectRef>,
) -> Result<String, String> {
    if items.is_empty() {
        return Err("请先选择至少一个项目".to_string());
    }
    let svc = state.service.clone();
    let res = tauri::async_runtime::spawn_blocking(move || {
        svc.with_sync_lock(|| {
            pixcake_core::process::ensure_pixcake_closed().map_err(|e| e.to_string())?;
            let (local, hub) = svc.load_configs().map_err(|e| e.to_string())?;
            let total = items.len();
            let _progress_guard = ProgressGuard {
                svc: &svc,
                operation: "batch_push",
                total,
            };
            let mut ok_count = 0usize;
            let mut err_count = 0usize;
            let mut first_err: Option<String> = None;

            for (idx, item) in items.into_iter().enumerate() {
                let display_name = item
                    .name
                    .clone()
                    .filter(|s| !s.trim().is_empty())
                    .unwrap_or_else(|| format!("项目 {}", item.project_id));
                svc.emit_progress(SyncProgressEvent {
                    active: true,
                    operation: "batch_push".into(),
                    current: idx + 1,
                    total,
                    project_id: Some(item.project_id),
                    project_name: display_name,
                    phase: "pushing".into(),
                });
                match push_project_to_hub(
                    &svc.paths,
                    &local,
                    &hub,
                    &item.account,
                    item.project_id,
                    false,
                ) {
                    Ok(head) => {
                        ok_count += 1;
                        svc.clear_failure(&item.account, item.project_id);
                        svc.log(
                            "success",
                            format!(
                                "批量推送成功：「{}」({}) → {}",
                                head.project_name, item.project_id, head.rev_id
                            ),
                        );
                    }
                    Err(e) => {
                        err_count += 1;
                        let detail = e.to_string();
                        svc.record_failure(&item.account, item.project_id, None, &detail);
                        if first_err.is_none() {
                            first_err = Some(detail.clone());
                        }
                        svc.log(
                            "warn",
                            format!("批量推送跳过项目 {}：{}", item.project_id, detail),
                        );
                    }
                }
            }

            if ok_count == 0 && err_count > 0 {
                return Err(format!(
                    "批量推送未完成（{} 个失败）：{}",
                    err_count,
                    first_err.unwrap_or_default()
                ));
            }
            let summary = if err_count == 0 {
                format!("批量推送完成：成功 {} 个项目", ok_count)
            } else {
                format!("批量推送完成：成功 {} 个，跳过/失败 {} 个", ok_count, err_count)
            };
            svc.log("info", &summary);
            Ok(summary)
        })
    })
    .await
    .map_err(|e| e.to_string())?;
    crate::spawn_tray_refresh(app, state.service.clone());
    res
}

#[tauri::command]
pub async fn batch_pull_projects(
    app: AppHandle,
    state: State<'_, AppState>,
    items: Vec<ProjectRef>,
    allow_missing: Option<bool>,
) -> Result<String, String> {
    if items.is_empty() {
        return Err("请先选择至少一个项目".to_string());
    }
    let allow_missing = allow_missing.unwrap_or(false);
    let svc = state.service.clone();
    let res = tauri::async_runtime::spawn_blocking(move || {
        svc.with_sync_lock(|| {
            pixcake_core::process::ensure_pixcake_closed().map_err(|e| e.to_string())?;
            let (local, hub) = svc.load_configs().map_err(|e| e.to_string())?;
            let total = items.len();
            let _progress_guard = ProgressGuard {
                svc: &svc,
                operation: "batch_pull",
                total,
            };
            let mut applied_count = 0usize;
            let mut unchanged_count = 0usize;
            let mut err_count = 0usize;
            let mut first_err: Option<String> = None;

            for (idx, item) in items.into_iter().enumerate() {
                let display_name = item
                    .name
                    .clone()
                    .filter(|s| !s.trim().is_empty())
                    .unwrap_or_else(|| format!("项目 {}", item.project_id));
                svc.emit_progress(SyncProgressEvent {
                    active: true,
                    operation: "batch_pull".into(),
                    current: idx + 1,
                    total,
                    project_id: Some(item.project_id),
                    project_name: display_name,
                    phase: "pulling".into(),
                });
                match pull_project_from_hub(
                    &svc.paths,
                    &local,
                    &hub,
                    &item.account,
                    item.project_id,
                    false,
                    allow_missing,
                    false,
                ) {
                    Ok(outcome) => {
                        svc.clear_failure(&item.account, item.project_id);
                        if outcome.applied {
                            applied_count += 1;
                            svc.log(
                                "success",
                                format!(
                                    "批量拉取成功：「{}」({}) 已更新到本机",
                                    outcome.report.project_name, item.project_id
                                ),
                            );
                        } else {
                            unchanged_count += 1;
                        }
                    }
                    Err(e) => {
                        err_count += 1;
                        let detail = e.to_string();
                        svc.record_failure(&item.account, item.project_id, None, &detail);
                        if first_err.is_none() {
                            first_err = Some(detail.clone());
                        }
                        svc.log(
                            "warn",
                            format!("批量拉取跳过项目 {}：{}", item.project_id, detail),
                        );
                    }
                }
            }

            if applied_count > 0 {
                svc.invalidate_backup_cache();
            }

            if applied_count == 0 && unchanged_count == 0 && err_count > 0 {
                return Err(format!(
                    "批量拉取未完成（{} 个失败）：{}",
                    err_count,
                    first_err.unwrap_or_default()
                ));
            }
            let summary = match (applied_count, unchanged_count, err_count) {
                (a, 0, 0) => format!("批量拉取完成：已导入/更新 {} 个项目", a),
                (0, u, 0) => format!("所选 {} 个项目均已是最新", u),
                (a, u, 0) => format!("批量拉取完成：更新 {} 个，已是最新 {} 个", a, u),
                (a, u, e) => {
                    format!("批量拉取完成：更新 {} 个，最新 {} 个，跳过/失败 {} 个", a, u, e)
                }
            };
            svc.log("info", &summary);
            Ok(summary)
        })
    })
    .await
    .map_err(|e| e.to_string())?;
    crate::spawn_tray_refresh(app, state.service.clone());
    res
}

#[tauri::command]
pub async fn push_project(
    app: AppHandle,
    state: State<'_, AppState>,
    account: String,
    project_id: i64,
    force: bool,
) -> Result<String, String> {
    let svc = state.service.clone();
    let res = tauri::async_runtime::spawn_blocking(move || {
        svc.with_sync_lock(|| {
            pixcake_core::process::ensure_pixcake_closed().map_err(|e| e.to_string())?;
            let (local, hub) = svc.load_configs().map_err(|e| e.to_string())?;
            let project_name = quick_project_label(&local.sync_hub_dir, &account, project_id);
            let _progress_guard = ProgressGuard {
                svc: &svc,
                operation: "push_project",
                total: 1,
            };
            svc.emit_progress(SyncProgressEvent {
                active: true,
                operation: "push_project".into(),
                current: 1,
                total: 1,
                project_id: Some(project_id),
                project_name,
                phase: "pushing".into(),
            });
            match push_project_to_hub(&svc.paths, &local, &hub, &account, project_id, force) {
                Ok(head) => {
                    svc.clear_failure(&account, project_id);
                    let msg = format!(
                        "已推送「{}」({}) → {}",
                        head.project_name, project_id, head.rev_id
                    );
                    svc.log("success", &msg);
                    Ok(msg)
                }
                Err(e) => {
                    let msg = annotate_macos_tcc_error(e);
                    svc.record_failure(&account, project_id, None, &msg);
                    svc.log("error", format!("推送项目 {project_id} 失败：{msg}"));
                    Err(msg)
                }
            }
        })
    })
    .await
    .map_err(|e| e.to_string())?;
    crate::spawn_tray_refresh(app, state.service.clone());
    res
}

#[tauri::command]
pub async fn pull_project(
    app: AppHandle,
    state: State<'_, AppState>,
    account: String,
    project_id: i64,
    force: bool,
    allow_missing: Option<bool>,
) -> Result<String, String> {
    let allow_missing = allow_missing.unwrap_or(false);
    let svc = state.service.clone();
    let res = tauri::async_runtime::spawn_blocking(move || {
        svc.with_sync_lock(|| {
            pixcake_core::process::ensure_pixcake_closed().map_err(|e| e.to_string())?;
            let (local, hub) = svc.load_configs().map_err(|e| e.to_string())?;
            let project_name = quick_project_label(&local.sync_hub_dir, &account, project_id);
            let _progress_guard = ProgressGuard {
                svc: &svc,
                operation: "pull_project",
                total: 1,
            };
            svc.emit_progress(SyncProgressEvent {
                active: true,
                operation: "pull_project".into(),
                current: 1,
                total: 1,
                project_id: Some(project_id),
                project_name,
                phase: "pulling".into(),
            });
            match pull_project_from_hub(
                &svc.paths,
                &local,
                &hub,
                &account,
                project_id,
                force,
                allow_missing,
                false,
            ) {
                Ok(outcome) => {
                    svc.clear_failure(&account, project_id);
                    if outcome.applied {
                        svc.invalidate_backup_cache();
                    }
                    let msg = if outcome.applied {
                        format!(
                            "已导入/更新「{}」({}) 到本机像素蛋糕",
                            outcome.report.project_name, project_id
                        )
                    } else {
                        format!("项目 {project_id} 已是最新，无需重复导入")
                    };
                    svc.log("success", &msg);
                    Ok(msg)
                }
                Err(e) => {
                    let msg = annotate_macos_tcc_error(e);
                    svc.record_failure(&account, project_id, None, &msg);
                    svc.log("error", format!("拉取项目 {project_id} 失败：{msg}"));
                    Err(msg)
                }
            }
        })
    })
    .await
    .map_err(|e| e.to_string())?;
    crate::spawn_tray_refresh(app, state.service.clone());
    res
}

#[tauri::command]
pub async fn resolve_conflict(
    app: AppHandle,
    state: State<'_, AppState>,
    account: String,
    project_id: i64,
    resolution: String,
) -> Result<String, String> {
    let svc = state.service.clone();
    let res = tauri::async_runtime::spawn_blocking(move || {
        svc.with_sync_lock(|| {
            pixcake_core::process::ensure_pixcake_closed().map_err(|e| e.to_string())?;
            let (local, hub) = svc.load_configs().map_err(|e| e.to_string())?;
            let res = match resolution.as_str() {
                "keep_local" => ConflictResolution::KeepLocal,
                "use_remote" => ConflictResolution::UseRemote,
                other => return Err(format!("未知冲突决策：{other}")),
            };
            let project_name = quick_project_label(&local.sync_hub_dir, &account, project_id);
            let _progress_guard = ProgressGuard {
                svc: &svc,
                operation: "resolve_conflict",
                total: 1,
            };
            svc.emit_progress(SyncProgressEvent {
                active: true,
                operation: "resolve_conflict".into(),
                current: 1,
                total: 1,
                project_id: Some(project_id),
                project_name,
                phase: "resolving".into(),
            });
            let msg = core_resolve_conflict(
                &svc.paths,
                &local,
                &hub,
                &account,
                project_id,
                res,
                false,
            )
            .map_err(|e| e.to_string())?;
            svc.clear_failure(&account, project_id);
            svc.invalidate_backup_cache();
            svc.log("success", &msg);
            Ok(msg)
        })
    })
    .await
    .map_err(|e| e.to_string())?;
    crate::spawn_tray_refresh(app, state.service.clone());
    res
}

#[tauri::command]
pub async fn rollback_backup(
    app: AppHandle,
    state: State<'_, AppState>,
    journal_dir: String,
) -> Result<String, String> {
    let svc = state.service.clone();
    let res = tauri::async_runtime::spawn_blocking(move || {
        svc.with_sync_lock(|| {
            let (local, mut hub) = svc.load_configs().map_err(|e| e.to_string())?;
            let journal_path = Path::new(&journal_dir);
            let (project_id, project_name) = quick_rollback_target(journal_path);
            let _progress_guard = ProgressGuard {
                svc: &svc,
                operation: "rollback",
                total: 1,
            };
            svc.emit_progress(SyncProgressEvent {
                active: true,
                operation: "rollback".into(),
                current: 1,
                total: 1,
                project_id,
                project_name,
                phase: "rolling_back".into(),
            });
            let (st, disabled_auto) = rollback_backup_and_sync_state(
                &svc.paths,
                &local,
                &mut hub,
                journal_path,
                false,
            )
            .map_err(|e| e.to_string())?;
            svc.clear_failure(&st.account, st.project_id);
            svc.invalidate_backup_cache();
            let msg = if disabled_auto {
                format!(
                    "已回滚项目「{}」({})，并自动关闭该项目的自动同步以防被远端新版覆盖",
                    st.project_name, st.project_id
                )
            } else {
                format!("已回滚项目「{}」({})", st.project_name, st.project_id)
            };
            svc.log("warn", &msg);
            Ok(msg)
        })
    })
    .await
    .map_err(|e| e.to_string())?;
    crate::spawn_tray_refresh(app, state.service.clone());
    res
}

#[tauri::command]
pub async fn prune_backups(
    state: State<'_, AppState>,
    keep_per_project: Option<usize>,
) -> Result<usize, String> {
    let keep = keep_per_project.unwrap_or(3).max(1);
    let svc = state.service.clone();
    tauri::async_runtime::spawn_blocking(move || {
        svc.prune_backups(keep).map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
pub fn clear_logs(state: State<'_, AppState>) -> Result<DaemonStatusSnapshot, String> {
    state.service.clear_logs();
    state
        .service
        .get_status_snapshot()
        .map_err(|e| e.to_string())
}

#[tauri::command]
pub fn open_log_folder(state: State<'_, AppState>) -> Result<(), String> {
    let dir = &state.service.paths.app_dir;
    let _ = fs::create_dir_all(dir);
    #[cfg(target_os = "macos")]
    {
        std::process::Command::new("open")
            .arg(dir)
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    #[cfg(target_os = "windows")]
    {
        std::process::Command::new("explorer")
            .arg(dir)
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    Ok(())
}

#[tauri::command]
pub fn check_mappings(state: State<'_, AppState>) -> Result<Vec<MappingCheckResult>, String> {
    let (_, hub) = state.service.load_configs().map_err(|e| e.to_string())?;
    let is_win = current_os_name() == "windows";
    let results = hub
        .mappings
        .into_iter()
        .map(|rule| {
            let checked = if is_win {
                rule.windows_prefix.clone()
            } else {
                rule.mac_prefix.clone()
            };
            let reachable = Path::new(&checked).exists();
            MappingCheckResult {
                id: rule.id,
                reachable,
                checked_path: checked,
            }
        })
        .collect();
    Ok(results)
}

#[tauri::command]
pub fn auto_detect_mappings(state: State<'_, AppState>) -> Result<FullConfigPayload, String> {
    let (local, mut hub) = state.service.load_configs().map_err(|e| e.to_string())?;

    // Dynamically inspect currently mounted disks & volume names using sysinfo (no hardcoded personal drives).
    #[cfg(target_os = "windows")]
    let candidates: Vec<(String, String, String)> = {
        let disks = sysinfo::Disks::new_with_refreshed_list();
        let mut found = Vec::new();
        for disk in disks.list() {
            let mp = disk.mount_point().to_string_lossy().replace('\\', "/");
            let norm_mp = normalize_windows_path(&mp);
            if norm_mp.eq_ignore_ascii_case("C:/") || !is_windows_abs_path(&norm_mp) {
                continue;
            }
            let vol_name = disk.name().to_string_lossy().trim().to_string();
            if vol_name.is_empty() || vol_name.contains('/') || vol_name.contains('\\') {
                continue;
            }
            let mac_guess = normalize_mac_path(&format!("/Volumes/{vol_name}"));
            if !is_mac_abs_path(&mac_guess) {
                continue;
            }
            let label = format!("{vol_name} ({})", norm_mp.trim_end_matches('/'));
            found.push((label, norm_mp, mac_guess));
        }
        found
    };
    #[cfg(not(target_os = "windows"))]
    let candidates: Vec<(String, String, String)> = Vec::new();

    let merge_candidates = |target: &mut HubConfig, device_name: &str| -> usize {
        let mut added = 0usize;
        for (label, wn, mn) in &candidates {
            let exists = target
                .mappings
                .iter()
                .any(|r| r.windows_prefix.eq_ignore_ascii_case(wn) && r.mac_prefix == *mn);
            if !exists {
                target.mappings.push(PathMappingRule {
                    id: format!("auto-{}", uuid::Uuid::new_v4().simple()),
                    label: label.clone(),
                    windows_prefix: wn.clone(),
                    mac_prefix: mn.clone(),
                });
                added += 1;
            }
        }
        if added > 0 {
            target.updated_utc = chrono::Utc::now().to_rfc3339();
            target.updated_by = device_name.to_string();
        }
        added
    };

    let mut added = 0usize;
    if !candidates.is_empty() {
        if !local.sync_hub_dir.trim().is_empty() {
            let device_name = local.device_name.clone();
            hub = mutate_hub_config(Path::new(&local.sync_hub_dir), |disk_hub| {
                added = merge_candidates(disk_hub, &device_name);
                Ok(())
            })
            .map_err(|e| e.to_string())?;
        } else {
            added = merge_candidates(&mut hub, &local.device_name);
        }
    }

    if added > 0 {
        state.service.clear_all_failures();
        state
            .service
            .log("info", format!("已自动探测并添加 {added} 条共享卷路径映射"));
    } else {
        state.service.log(
            "info",
            "未发现新的可自动配对共享卷（请在上方手动添加 Windows 盘符与 macOS /Volumes 卷的对应关系）",
        );
    }
    Ok(FullConfigPayload { local, hub })
}

/// Enumerate currently mounted external/shared volumes on the current OS for quick mapping setup.
#[tauri::command]
pub fn list_mounted_volumes() -> Result<Vec<MountedVolumeInfo>, String> {
    let mut out = Vec::new();
    #[cfg(target_os = "macos")]
    {
        if let Ok(rd) = fs::read_dir("/Volumes") {
            for entry in rd.flatten() {
                let p = entry.path();
                if let Ok(meta) = fs::symlink_metadata(&p) {
                    if meta.file_type().is_symlink() {
                        continue;
                    }
                }
                if !p.is_dir() {
                    continue;
                }
                let name = entry.file_name().to_string_lossy().into_owned();
                if name.starts_with('.') {
                    continue;
                }
                out.push(MountedVolumeInfo {
                    name,
                    path: normalize_mac_path(&p.to_string_lossy()),
                });
            }
        }
        out.sort_by(|a, b| a.name.cmp(&b.name));
    }
    #[cfg(target_os = "windows")]
    {
        let disks = sysinfo::Disks::new_with_refreshed_list();
        for disk in disks.list() {
            let mp = normalize_windows_path(&disk.mount_point().to_string_lossy());
            if mp.eq_ignore_ascii_case("C:/") || !is_windows_abs_path(&mp) {
                continue;
            }
            let vol_name = disk.name().to_string_lossy().trim().to_string();
            let label = if vol_name.is_empty() {
                mp.trim_end_matches('/').to_string()
            } else {
                format!("{vol_name} ({})", mp.trim_end_matches('/'))
            };
            out.push(MountedVolumeInfo {
                name: label,
                path: mp,
            });
        }
        out.sort_by(|a, b| a.path.cmp(&b.path));
    }
    Ok(out)
}

/// Hide the main window to system tray / menu bar (used by Cmd+W / Ctrl+W) and notify frontend.
#[tauri::command]
pub fn hide_main_window(app: AppHandle) -> Result<(), String> {
    if let Some(win) = app.get_webview_window("main") {
        let _ = win.hide();
    }
    let _ = app.emit("window-visibility", false);
    Ok(())
}

#[tauri::command]
pub async fn pick_folder(
    app: AppHandle,
    title: Option<String>,
    default_path: Option<String>,
) -> Result<Option<String>, String> {
    tauri::async_runtime::spawn_blocking(move || {
        let mut builder = app.dialog().file();
        if let Some(t) = title.filter(|s| !s.trim().is_empty()) {
            builder = builder.set_title(t);
        }
        if let Some(dir) = default_path.filter(|s| !s.trim().is_empty()) {
            let p = PathBuf::from(&dir);
            if p.is_dir() {
                builder = builder.set_directory(p);
            } else if let Some(parent) = p.parent().filter(|pp| pp.is_dir()) {
                builder = builder.set_directory(parent);
            }
        }
        let picked = builder.blocking_pick_folder();
        match picked {
            Some(fp) => {
                let path = fp.into_path().map_err(|e| e.to_string())?;
                Ok(Some(path.to_string_lossy().into_owned()))
            }
            None => Ok(None),
        }
    })
    .await
    .map_err(|e| e.to_string())?
}

/// Inspect detailed dual-OS metadata, original root paths, missing file names, and history snapshots.
#[tauri::command]
pub async fn get_project_detail(
    state: State<'_, AppState>,
    account: String,
    project_id: i64,
) -> Result<ProjectDetailInfo, String> {
    let svc = state.service.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let (local, hub) = svc.load_configs().map_err(|e| e.to_string())?;
        inspect_project_detail(&local, &hub, &account, project_id).map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}

/// Restore a specific historical Sync Hub revision into local PixCake with transactional backup.
#[tauri::command]
pub async fn restore_project_revision(
    app: AppHandle,
    state: State<'_, AppState>,
    account: String,
    project_id: i64,
    rev_id: String,
    allow_missing: Option<bool>,
) -> Result<String, String> {
    let allow_missing = allow_missing.unwrap_or(false);
    let svc = state.service.clone();
    let res = tauri::async_runtime::spawn_blocking(move || {
        svc.with_sync_lock(|| {
            pixcake_core::process::ensure_pixcake_closed().map_err(|e| e.to_string())?;
            let (local, mut hub) = svc.load_configs().map_err(|e| e.to_string())?;
            let project_name = quick_project_label(&local.sync_hub_dir, &account, project_id);
            let _progress_guard = ProgressGuard {
                svc: &svc,
                operation: "restore_revision",
                total: 1,
            };
            svc.emit_progress(SyncProgressEvent {
                active: true,
                operation: "restore_revision".into(),
                current: 1,
                total: 1,
                project_id: Some(project_id),
                project_name,
                phase: "restoring".into(),
            });
            let (outcome, disabled_auto_sync) = restore_project_revision_and_sync_state(
                &svc.paths,
                &local,
                &mut hub,
                &account,
                project_id,
                &rev_id,
                allow_missing,
                false,
            )
            .map_err(|e| e.to_string())?;
            svc.clear_failure(&account, project_id);
            svc.invalidate_backup_cache();
            let msg = if disabled_auto_sync {
                format!(
                    "已将「{}」({}) 恢复至历史版本 {}，并自动关闭该项目的后台自动同步以防被远端新版覆盖",
                    outcome.report.project_name, project_id, rev_id
                )
            } else {
                format!(
                    "已将「{}」({}) 恢复至快照版本 {}",
                    outcome.report.project_name, project_id, rev_id
                )
            };
            svc.log(if disabled_auto_sync { "warn" } else { "success" }, &msg);
            Ok(msg)
        })
    })
    .await
    .map_err(|e| e.to_string())?;
    crate::spawn_tray_refresh(app, state.service.clone());
    res
}

static ALLOWED_COVER_ROOTS_CACHE: std::sync::OnceLock<
    std::sync::Mutex<Option<((String, String, Option<String>), Vec<PathBuf>)>>,
> = std::sync::OnceLock::new();

fn cached_allowed_cover_roots(service: &SyncEngineService) -> Result<Vec<PathBuf>, String> {
    let (local, _) = service.load_configs().map_err(|e| e.to_string())?;
    let key = (
        local.pixcake_data_dir.clone(),
        local.sync_hub_dir.clone(),
        local.pixcake_workspace_dir.clone(),
    );
    let cache = ALLOWED_COVER_ROOTS_CACHE.get_or_init(|| std::sync::Mutex::new(None));
    if let Ok(guard) = cache.lock() {
        if let Some((cached_key, roots)) = guard.as_ref() {
            if *cached_key == key {
                return Ok(roots.clone());
            }
        }
    }
    let mut raw_roots = vec![
        PathBuf::from(&local.pixcake_data_dir),
        PathBuf::from(&local.sync_hub_dir),
    ];
    if let Some(ws) = local
        .pixcake_workspace_dir
        .as_deref()
        .filter(|s| !s.trim().is_empty())
    {
        raw_roots.push(PathBuf::from(ws));
    }
    let roots: Vec<PathBuf> = raw_roots
        .into_iter()
        .filter_map(|r| fs::canonicalize(r).ok())
        .collect();
    if let Ok(mut guard) = cache.lock() {
        *guard = Some((key, roots.clone()));
    }
    Ok(roots)
}

/// Load a project's album cover thumbnail asynchronously as raw binary bytes
/// (restricted to PixCake data/workspace/hub roots, running disk I/O off the main thread).
#[tauri::command]
pub async fn load_project_cover(
    state: State<'_, AppState>,
    path: String,
) -> Result<tauri::ipc::Response, String> {
    let service = state.service.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let raw = Path::new(&path);
        if !raw.is_file() {
            return Ok(tauri::ipc::Response::new(Vec::<u8>::new()));
        }
        let allowed_roots = cached_allowed_cover_roots(&service)?;
        let canon = fs::canonicalize(raw).map_err(|e| e.to_string())?;
        if !allowed_roots.iter().any(|root| canon.starts_with(root)) {
            return Err("封面路径超出允许的目录范围".into());
        }
        let ext_ok = canon
            .extension()
            .and_then(|e| e.to_str())
            .map(|s| {
                matches!(
                    s.to_ascii_lowercase().as_str(),
                    "jpg"
                        | "jpeg"
                        | "png"
                        | "webp"
                        | "bmp"
                        | "gif"
                        | "heic"
                        | "heif"
                        | "tif"
                        | "tiff"
                )
            })
            .unwrap_or(false);
        if !ext_ok {
            return Err("不支持的封面图片格式".into());
        }
        let meta = fs::metadata(&canon).map_err(|e| e.to_string())?;
        if meta.len() > 8 * 1024 * 1024 {
            return Ok(tauri::ipc::Response::new(Vec::<u8>::new()));
        }
        let mtime = meta
            .modified()
            .ok()
            .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
            .map(|d| d.as_secs())
            .unwrap_or(0);
        let cache_key = format!("{}|{}|{}", canon.display(), meta.len(), mtime);
        if let Some(hit) = COVER_THUMB_CACHE
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .get(&cache_key)
        {
            return Ok(tauri::ipc::Response::new(hit));
        }

        let hash_hex = fnv1a_64_hex(&cache_key);
        let cache_dir = service.paths.app_dir.join("cover-cache");
        let disk_file = cache_dir.join(format!("{hash_hex}.jpg"));
        if let Ok(disk_bytes) = fs::read(&disk_file) {
            if !disk_bytes.is_empty() {
                COVER_THUMB_CACHE
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .insert(cache_key, disk_bytes.clone());
                return Ok(tauri::ipc::Response::new(disk_bytes));
            }
        }

        let raw_bytes = fs::read(&canon).map_err(|e| e.to_string())?;
        let (compact_bytes, encoded_jpeg) = match image::load_from_memory(&raw_bytes) {
            Ok(img) => {
                let thumb = img.resize_to_fill(128, 128, image::imageops::FilterType::Triangle);
                let mut out = Cursor::new(Vec::with_capacity(8192));
                let mut enc = image::codecs::jpeg::JpegEncoder::new_with_quality(&mut out, 82);
                if enc.encode_image(&thumb.to_rgb8()).is_ok() {
                    (out.into_inner(), true)
                } else {
                    (raw_bytes, false)
                }
            }
            Err(_) => (raw_bytes, false),
        };

        if encoded_jpeg {
            write_cover_disk_cache(&cache_dir, &hash_hex, &disk_file, &compact_bytes);
        }

        COVER_THUMB_CACHE
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .insert(cache_key, compact_bytes.clone());
        Ok(tauri::ipc::Response::new(compact_bytes))
    })
    .await
    .map_err(|e| e.to_string())?
}

/// Open a local folder (or file's parent folder) in Finder (macOS) / Explorer (Windows),
/// restricted to configured PixCake data/workspace/hub/mapping roots for safety.
#[tauri::command]
pub fn open_path_in_finder(state: State<'_, AppState>, path: String) -> Result<(), String> {
    let p = Path::new(&path);
    reject_symlink(p).map_err(|e| e.to_string())?;
    let target = if p.is_dir() {
        p
    } else if let Some(parent) = p.parent().filter(|pp| pp.is_dir()) {
        parent
    } else {
        return Err(format!("路径在本机不存在：{path}"));
    };
    let canon = fs::canonicalize(target).map_err(|e| e.to_string())?;
    let (local, hub) = state.service.load_configs().map_err(|e| e.to_string())?;
    let is_win = current_os_name() == "windows";
    let mut allowed: Vec<PathBuf> = cached_allowed_cover_roots(&state.service)?;
    if let Ok(app_canon) = fs::canonicalize(&state.service.paths.app_dir) {
        allowed.push(app_canon);
    }
    for rule in &hub.mappings {
        let prefix = if is_win {
            &rule.windows_prefix
        } else {
            &rule.mac_prefix
        };
        if let Ok(c) = fs::canonicalize(prefix) {
            allowed.push(c);
        }
    }
    let _ = local;
    if !allowed.iter().any(|root| canon.starts_with(root)) {
        return Err("目标目录不在已配置的像素蛋糕数据目录、同步仓或路径映射范围内".into());
    }

    #[cfg(target_os = "macos")]
    {
        std::process::Command::new("open")
            .arg(&canon)
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    #[cfg(target_os = "windows")]
    {
        std::process::Command::new("explorer")
            .arg(&canon)
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    Ok(())
}

/// Loads a local OS CJK font (TTF/TTC) as raw binary bytes (zero Base64 overhead)
/// so the Compose WasmJs COUI frontend renders crisp Chinese glyphs offline if bundled font fails.
#[tauri::command]
pub fn load_system_cjk_font() -> Result<tauri::ipc::Response, String> {
    let candidates: &[&str] = if cfg!(target_os = "macos") {
        &[
            "/System/Library/Fonts/PingFang.ttc",
            "/System/Library/Fonts/STHeiti Medium.ttc",
            "/System/Library/Fonts/Supplemental/Arial Unicode.ttf",
            "/Library/Fonts/OPPO Sans 4.0.ttf",
        ]
    } else if cfg!(target_os = "windows") {
        &[
            "C:\\Windows\\Fonts\\msyh.ttc",
            "C:\\Windows\\Fonts\\msyh.ttf",
            "C:\\Windows\\Fonts\\simhei.ttf",
        ]
    } else {
        &[
            "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttf",
        ]
    };

    for path in candidates {
        let p = Path::new(path);
        if p.is_file() {
            if let Ok(bytes) = fs::read(p) {
                return Ok(tauri::ipc::Response::new(bytes));
            }
        }
    }
    Ok(tauri::ipc::Response::new(Vec::<u8>::new()))
}
