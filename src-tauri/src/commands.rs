use pixcake_core::config::{
    current_os_name, load_hub_config, load_local_config, save_hub_config, save_local_config,
    HubConfig, LocalConfig, PathMappingRule,
};
use pixcake_core::daemon::{DaemonStatusSnapshot, SyncEngineService, SyncProgressEvent};
use pixcake_core::hub::{
    inspect_project_detail, pull_project_from_hub, push_project_to_hub,
    resolve_conflict as core_resolve_conflict, restore_project_revision as core_restore_revision,
    ConflictResolution, ProjectDetailInfo,
};
use pixcake_core::paths::{normalize_mac_path, normalize_windows_path};
use pixcake_core::snapshot::rollback_import;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs;
use std::io::Cursor;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::UNIX_EPOCH;
use tauri::{AppHandle, State};
use tauri_plugin_dialog::DialogExt;

static COVER_THUMB_CACHE: OnceLock<Mutex<HashMap<String, Vec<u8>>>> = OnceLock::new();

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
pub async fn get_status(state: State<'_, AppState>) -> Result<DaemonStatusSnapshot, String> {
    let svc = state.service.clone();
    tauri::async_runtime::spawn_blocking(move || {
        svc.get_status_snapshot().map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
pub fn get_configs(state: State<'_, AppState>) -> Result<FullConfigPayload, String> {
    let (mut local, hub) = state.service.load_configs().map_err(|e| e.to_string())?;
    local.launch_at_login = crate::autostart::is_autostart_enabled();
    Ok(FullConfigPayload { local, hub })
}

#[tauri::command]
pub fn save_configs(
    state: State<'_, AppState>,
    mut local: LocalConfig,
    mut hub: HubConfig,
) -> Result<FullConfigPayload, String> {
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
    }
    hub.updated_utc = chrono::Utc::now().to_rfc3339();
    hub.updated_by = local.device_name.clone();

    save_local_config(&state.service.paths, &local).map_err(|e| e.to_string())?;
    if !local.sync_hub_dir.trim().is_empty() {
        save_hub_config(Path::new(&local.sync_hub_dir), &hub).map_err(|e| e.to_string())?;
    }
    state.service.clear_all_failures();
    state
        .service
        .log("info", "配置已更新并同步至 Sync Hub");
    Ok(FullConfigPayload { local, hub })
}

#[tauri::command]
pub fn set_autostart(state: State<'_, AppState>, enabled: bool) -> Result<bool, String> {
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
pub async fn trigger_sync_now(state: State<'_, AppState>) -> Result<DaemonStatusSnapshot, String> {
    let svc = state.service.clone();
    tauri::async_runtime::spawn_blocking(move || {
        svc.run_sync_cycle(true).map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
pub fn set_auto_sync_paused(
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
    state
        .service
        .get_status_snapshot()
        .map_err(|e| e.to_string())
}

#[tauri::command]
pub fn set_project_auto_sync(
    state: State<'_, AppState>,
    project_id: i64,
    enabled: bool,
) -> Result<DaemonStatusSnapshot, String> {
    let local = load_local_config(&state.service.paths).map_err(|e| e.to_string())?;
    let hub_dir = PathBuf::from(&local.sync_hub_dir);
    let mut hub = load_hub_config(&hub_dir).map_err(|e| e.to_string())?;
    hub.set_project_auto_sync(project_id, enabled);
    hub.updated_by = local.device_name.clone();
    save_hub_config(&hub_dir, &hub).map_err(|e| e.to_string())?;
    state.service.log(
        "info",
        format!(
            "项目 {project_id} 自动同步已{}",
            if enabled { "开启" } else { "关闭" }
        ),
    );
    state
        .service
        .get_status_snapshot()
        .map_err(|e| e.to_string())
}

#[tauri::command]
pub fn batch_set_project_auto_sync(
    state: State<'_, AppState>,
    project_ids: Vec<i64>,
    enabled: bool,
) -> Result<DaemonStatusSnapshot, String> {
    if project_ids.is_empty() {
        return Err("请先选择至少一个项目".to_string());
    }
    let local = load_local_config(&state.service.paths).map_err(|e| e.to_string())?;
    let hub_dir = PathBuf::from(&local.sync_hub_dir);
    let mut hub = load_hub_config(&hub_dir).map_err(|e| e.to_string())?;
    let mut unique_ids = project_ids;
    unique_ids.sort_unstable();
    unique_ids.dedup();
    for pid in &unique_ids {
        hub.set_project_auto_sync(*pid, enabled);
    }
    hub.updated_by = local.device_name.clone();
    save_hub_config(&hub_dir, &hub).map_err(|e| e.to_string())?;
    state.service.log(
        "info",
        format!(
            "已批量{} {} 个项目的自动同步",
            if enabled { "开启" } else { "关闭" },
            unique_ids.len()
        ),
    );
    state
        .service
        .get_status_snapshot()
        .map_err(|e| e.to_string())
}

#[tauri::command]
pub async fn batch_push_projects(
    state: State<'_, AppState>,
    items: Vec<ProjectRef>,
) -> Result<String, String> {
    if items.is_empty() {
        return Err("请先选择至少一个项目".to_string());
    }
    let svc = state.service.clone();
    tauri::async_runtime::spawn_blocking(move || {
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
    .map_err(|e| e.to_string())?
}

#[tauri::command]
pub async fn batch_pull_projects(
    state: State<'_, AppState>,
    items: Vec<ProjectRef>,
    allow_missing: Option<bool>,
) -> Result<String, String> {
    if items.is_empty() {
        return Err("请先选择至少一个项目".to_string());
    }
    let allow_missing = allow_missing.unwrap_or(false);
    let svc = state.service.clone();
    tauri::async_runtime::spawn_blocking(move || {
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
    .map_err(|e| e.to_string())?
}

#[tauri::command]
pub async fn push_project(
    state: State<'_, AppState>,
    account: String,
    project_id: i64,
    force: bool,
) -> Result<String, String> {
    let svc = state.service.clone();
    tauri::async_runtime::spawn_blocking(move || {
        svc.with_sync_lock(|| {
            let (local, hub) = svc.load_configs().map_err(|e| e.to_string())?;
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
                    let msg = e.to_string();
                    svc.record_failure(&account, project_id, None, &msg);
                    svc.log("error", format!("推送项目 {project_id} 失败：{msg}"));
                    Err(msg)
                }
            }
        })
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
pub async fn pull_project(
    state: State<'_, AppState>,
    account: String,
    project_id: i64,
    force: bool,
    allow_missing: Option<bool>,
) -> Result<String, String> {
    let allow_missing = allow_missing.unwrap_or(false);
    let svc = state.service.clone();
    tauri::async_runtime::spawn_blocking(move || {
        svc.with_sync_lock(|| {
            let (local, hub) = svc.load_configs().map_err(|e| e.to_string())?;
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
                    let msg = e.to_string();
                    svc.record_failure(&account, project_id, None, &msg);
                    svc.log("error", format!("拉取项目 {project_id} 失败：{msg}"));
                    Err(msg)
                }
            }
        })
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
pub async fn resolve_conflict(
    state: State<'_, AppState>,
    account: String,
    project_id: i64,
    resolution: String,
) -> Result<String, String> {
    let svc = state.service.clone();
    tauri::async_runtime::spawn_blocking(move || {
        svc.with_sync_lock(|| {
            let (local, hub) = svc.load_configs().map_err(|e| e.to_string())?;
            let res = match resolution.as_str() {
                "keep_local" => ConflictResolution::KeepLocal,
                "use_remote" => ConflictResolution::UseRemote,
                other => return Err(format!("未知冲突决策：{other}")),
            };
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
    .map_err(|e| e.to_string())?
}

#[tauri::command]
pub async fn rollback_backup(
    state: State<'_, AppState>,
    journal_dir: String,
) -> Result<String, String> {
    let svc = state.service.clone();
    tauri::async_runtime::spawn_blocking(move || {
        svc.with_sync_lock(|| {
            let st = rollback_import(Path::new(&journal_dir), false).map_err(|e| e.to_string())?;
            svc.invalidate_backup_cache();
            let msg = format!("已回滚项目「{}」({})", st.project_name, st.project_id);
            svc.log("warn", &msg);
            Ok(msg)
        })
    })
    .await
    .map_err(|e| e.to_string())?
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
    let mut add_if_missing = |label: &str, win: &str, mac: &str| {
        let wn = normalize_windows_path(win);
        let mn = normalize_mac_path(mac);
        let exists = hub
            .mappings
            .iter()
            .any(|r| r.windows_prefix.eq_ignore_ascii_case(&wn) && r.mac_prefix == mn);
        if !exists {
            hub.mappings.push(PathMappingRule {
                id: format!("auto-{}", hub.mappings.len() + 1),
                label: label.to_string(),
                windows_prefix: wn,
                mac_prefix: mn,
            });
        }
    };

    #[cfg(target_os = "macos")]
    {
        if Path::new("/Volumes/3T-1").is_dir() {
            add_if_missing("照片盘 3T-1", "V:/", "/Volumes/3T-1");
            if Path::new("/Volumes/3T-1/NEX5R").is_dir() {
                add_if_missing("照片盘 3T-1（旧盘符 Y:）", "Y:/", "/Volumes/3T-1");
            }
        }
        if Path::new("/Volumes/WDX SN770").is_dir() {
            add_if_missing("共享盘 WDX SN770", "D:/", "/Volumes/WDX SN770");
        }
        if Path::new("/Volumes/WindowsX").is_dir() {
            add_if_missing("Windows 系统盘", "C:/", "/Volumes/WindowsX");
        }
    }

    #[cfg(target_os = "windows")]
    {
        if Path::new("V:\\").is_dir() {
            add_if_missing("照片盘 3T-1", "V:/", "/Volumes/3T-1");
            if Path::new("V:\\NEX5R").is_dir() {
                add_if_missing("照片盘 3T-1（旧盘符 Y:）", "Y:/", "/Volumes/3T-1");
            }
        }
        if Path::new("D:\\").is_dir() {
            add_if_missing("共享盘 WDX SN770", "D:/", "/Volumes/WDX SN770");
        }
        if Path::new("C:\\").is_dir() {
            add_if_missing("Windows 系统盘", "C:/", "/Volumes/WindowsX");
        }
    }

    hub.updated_utc = chrono::Utc::now().to_rfc3339();
    hub.updated_by = local.device_name.clone();
    save_hub_config(Path::new(&local.sync_hub_dir), &hub).map_err(|e| e.to_string())?;
    state.service.clear_all_failures();
    state.service.log("info", "已自动探测并保存常用路径映射");
    Ok(FullConfigPayload { local, hub })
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
    state: State<'_, AppState>,
    account: String,
    project_id: i64,
    rev_id: String,
    allow_missing: Option<bool>,
) -> Result<String, String> {
    let allow_missing = allow_missing.unwrap_or(false);
    let svc = state.service.clone();
    tauri::async_runtime::spawn_blocking(move || {
        svc.with_sync_lock(|| {
            let (local, hub) = svc.load_configs().map_err(|e| e.to_string())?;
            let outcome = core_restore_revision(
                &svc.paths,
                &local,
                &hub,
                &account,
                project_id,
                &rev_id,
                allow_missing,
                false,
            )
            .map_err(|e| e.to_string())?;
            svc.clear_failure(&account, project_id);
            svc.invalidate_backup_cache();
            let msg = format!(
                "已将「{}」({}) 恢复至快照版本 {}",
                outcome.report.project_name, project_id, rev_id
            );
            svc.log("success", &msg);
            Ok(msg)
        })
    })
    .await
    .map_err(|e| e.to_string())?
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
        let ext_ok = raw
            .extension()
            .and_then(|e| e.to_str())
            .map(|s| matches!(s.to_ascii_lowercase().as_str(), "jpg" | "jpeg" | "png" | "webp"))
            .unwrap_or(false);
        if !ext_ok {
            return Ok(tauri::ipc::Response::new(Vec::<u8>::new()));
        }
        let allowed_roots = cached_allowed_cover_roots(&service)?;
        let canon = fs::canonicalize(raw).map_err(|e| e.to_string())?;
        if !allowed_roots.iter().any(|root| canon.starts_with(root)) {
            return Err("封面路径超出允许的目录范围".into());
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
        let cache = COVER_THUMB_CACHE.get_or_init(|| Mutex::new(HashMap::new()));
        if let Some(hit) = cache
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .get(&cache_key)
            .cloned()
        {
            return Ok(tauri::ipc::Response::new(hit));
        }

        let raw_bytes = fs::read(&canon).map_err(|e| e.to_string())?;
        let compact_bytes = match image::load_from_memory(&raw_bytes) {
            Ok(img) => {
                let thumb = img.resize_to_fill(96, 96, image::imageops::FilterType::Triangle);
                let mut out = Cursor::new(Vec::with_capacity(4096));
                let mut enc = image::codecs::jpeg::JpegEncoder::new_with_quality(&mut out, 80);
                if enc.encode_image(&thumb.to_rgb8()).is_ok() {
                    out.into_inner()
                } else {
                    raw_bytes
                }
            }
            Err(_) => raw_bytes,
        };

        let mut guard = cache.lock().unwrap_or_else(|e| e.into_inner());
        if guard.len() > 256 {
            guard.clear();
        }
        guard.insert(cache_key, compact_bytes.clone());
        Ok(tauri::ipc::Response::new(compact_bytes))
    })
    .await
    .map_err(|e| e.to_string())?
}

/// Open a local folder (or file's parent folder) in Finder (macOS) / Explorer (Windows).
#[tauri::command]
pub fn open_path_in_finder(path: String) -> Result<(), String> {
    let p = Path::new(&path);
    let target = if p.is_dir() {
        p
    } else if let Some(parent) = p.parent().filter(|pp| pp.is_dir()) {
        parent
    } else {
        return Err(format!("路径在本机不存在：{path}"));
    };
    #[cfg(target_os = "macos")]
    {
        std::process::Command::new("open")
            .arg(target)
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    #[cfg(target_os = "windows")]
    {
        std::process::Command::new("explorer")
            .arg(target)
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
            "/System/Library/Fonts/Supplemental/Arial Unicode.ttf",
            "/Library/Fonts/OPPO Sans 4.0.ttf",
        ]
    } else if cfg!(target_os = "windows") {
        &[
            "C:\\Windows\\Fonts\\simhei.ttf",
            "C:\\Windows\\Fonts\\msyh.ttf",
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
