use base64::Engine;
use pixcake_core::config::{
    current_os_name, load_hub_config, load_local_config, save_hub_config, save_local_config,
    HubConfig, LocalConfig, PathMappingRule,
};
use pixcake_core::daemon::{DaemonStatusSnapshot, SyncEngineService};
use pixcake_core::hub::{
    pull_project_from_hub, push_project_to_hub, resolve_conflict as core_resolve_conflict,
    ConflictResolution,
};
use pixcake_core::paths::{normalize_mac_path, normalize_windows_path};
use pixcake_core::snapshot::rollback_import;
use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use tauri::State;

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
            let mut ok_count = 0usize;
            let mut err_count = 0usize;
            let mut first_err: Option<String> = None;

            for item in items {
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
            let mut applied_count = 0usize;
            let mut unchanged_count = 0usize;
            let mut err_count = 0usize;
            let mut first_err: Option<String> = None;

            for item in items {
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

/// Loads a local OS CJK font (TTF/TTC) as Base64 so the Compose WasmJs COUI frontend
/// renders crisp Chinese glyphs completely offline with zero network dependency.
#[tauri::command]
pub fn load_system_cjk_font() -> Result<String, String> {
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
                return Ok(base64::engine::general_purpose::STANDARD.encode(bytes));
            }
        }
    }
    Ok(String::new())
}
