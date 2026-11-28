use crate::config::{
    load_hub_config, load_local_config, HubConfig, LocalConfig, RuntimePaths, SyncPolicy,
};
use crate::hub::{
    load_local_sync_state, pull_project_from_hub, push_project_to_hub, scan_projects, SyncStatus,
    SyncedProjectView,
};
use crate::process::is_pixcake_running;
use crate::snapshot::{list_backups, BackupSummary};
use anyhow::Result;
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};

const MAX_LOG_ENTRIES: usize = 200;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LogEntry {
    pub timestamp_utc: String,
    pub level: String, // "info" | "warn" | "error" | "success"
    pub message: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PendingApplyItem {
    pub project_id: i64,
    pub account: String,
    pub name: String,
    pub reason: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DaemonStatusSnapshot {
    pub portable_mode: bool,
    pub app_dir: String,
    pub current_os: String,
    pub pixcake_running: bool,
    pub auto_sync_paused: bool,
    pub sync_state: String, // "idle" | "syncing" | "waiting_pixcake_exit" | "conflict" | "error"
    pub last_scan_utc: Option<String>,
    pub conflict_count: usize,
    pub pending_queue: Vec<PendingApplyItem>,
    pub projects: Vec<SyncedProjectView>,
    pub recent_logs: Vec<LogEntry>,
    pub backups: Vec<BackupSummary>,
}

pub struct SyncEngineService {
    pub paths: RuntimePaths,
    logs: Mutex<VecDeque<LogEntry>>,
    sync_state: Mutex<String>,
    last_scan_utc: Mutex<Option<String>>,
    last_pixcake_running: Mutex<bool>,
    sync_lock: Mutex<()>,
}

impl SyncEngineService {
    pub fn new(paths: RuntimePaths) -> Arc<Self> {
        let svc = Arc::new(Self {
            paths,
            logs: Mutex::new(VecDeque::with_capacity(MAX_LOG_ENTRIES)),
            sync_state: Mutex::new("idle".into()),
            last_scan_utc: Mutex::new(None),
            last_pixcake_running: Mutex::new(false),
            sync_lock: Mutex::new(()),
        });
        svc.log(
            "info",
            format!(
                "PixCake Sync 引擎启动（{}模式：{}）",
                if svc.paths.portable { "便携" } else { "标准" },
                svc.paths.app_dir.display()
            ),
        );
        svc
    }

    pub fn log(&self, level: &str, message: impl Into<String>) {
        let mut logs = self.logs.lock().unwrap();
        if logs.len() >= MAX_LOG_ENTRIES {
            logs.pop_back();
        }
        logs.push_front(LogEntry {
            timestamp_utc: chrono::Utc::now().to_rfc3339(),
            level: level.to_string(),
            message: message.into(),
        });
    }

    pub fn backup_roots(&self, local_cfg: &LocalConfig) -> Vec<PathBuf> {
        let mut roots = vec![
            PathBuf::from(&local_cfg.pixcake_data_dir).join(".pixcake-sync/imports"),
            self.paths.app_dir.join("backups"),
        ];
        roots.sort();
        roots.dedup();
        roots
    }

    pub fn load_configs(&self) -> Result<(LocalConfig, HubConfig)> {
        let local_cfg = load_local_config(&self.paths)?;
        let hub_cfg = load_hub_config(&PathBuf::from(&local_cfg.sync_hub_dir))?;
        Ok((local_cfg, hub_cfg))
    }

    pub fn get_status_snapshot(&self) -> Result<DaemonStatusSnapshot> {
        let (local_cfg, hub_cfg) = self.load_configs()?;
        let local_state = load_local_sync_state(&self.paths);
        let running = is_pixcake_running();
        let projects = scan_projects(&local_cfg, &hub_cfg, &local_state, running)?;

        let mut pending_queue = Vec::new();
        let mut conflict_count = 0usize;
        for p in &projects {
            if p.status == SyncStatus::Conflict {
                conflict_count += 1;
            }
            if p.auto_sync && p.status == SyncStatus::PendingApply {
                pending_queue.push(PendingApplyItem {
                    project_id: p.project_id,
                    account: p.account.clone(),
                    name: p.name.clone(),
                    reason: p.status_detail.clone(),
                });
            }
        }

        let current_state = {
            let s = self.sync_state.lock().unwrap().clone();
            if s == "syncing" {
                s
            } else if conflict_count > 0 {
                "conflict".into()
            } else if !pending_queue.is_empty() {
                "waiting_pixcake_exit".into()
            } else {
                "idle".into()
            }
        };

        let backups = list_backups(&self.backup_roots(&local_cfg));
        let recent_logs = self.logs.lock().unwrap().iter().cloned().collect();
        let last_scan_utc = self.last_scan_utc.lock().unwrap().clone();

        Ok(DaemonStatusSnapshot {
            portable_mode: self.paths.portable,
            app_dir: self.paths.app_dir.to_string_lossy().into_owned(),
            current_os: crate::config::current_os_name().into(),
            pixcake_running: running,
            auto_sync_paused: local_cfg.auto_sync_paused,
            sync_state: current_state,
            last_scan_utc,
            conflict_count,
            pending_queue,
            projects,
            recent_logs,
            backups,
        })
    }

    /// Execute one background sync cycle (safe to call from timer, file watcher, or manual trigger).
    pub fn run_sync_cycle(&self, manual: bool) -> Result<DaemonStatusSnapshot> {
        let _guard = self.sync_lock.lock().unwrap();
        let (local_cfg, hub_cfg) = self.load_configs()?;
        let running = is_pixcake_running();

        let prev_running = {
            let mut lr = self.last_pixcake_running.lock().unwrap();
            let prev = *lr;
            *lr = running;
            prev
        };
        let just_exited = prev_running && !running;
        if just_exited {
            self.log("info", "检测到像素蛋糕已正常退出，开始检查待同步项目…");
        }

        if !manual && (local_cfg.auto_sync_paused || local_cfg.sync_policy == SyncPolicy::ManualOnly)
        {
            *self.last_scan_utc.lock().unwrap() = Some(chrono::Utc::now().to_rfc3339());
            return self.get_status_snapshot();
        }
        if !manual && local_cfg.sync_policy == SyncPolicy::AutoOnExit && !just_exited {
            *self.last_scan_utc.lock().unwrap() = Some(chrono::Utc::now().to_rfc3339());
            return self.get_status_snapshot();
        }

        *self.sync_state.lock().unwrap() = "syncing".into();
        let local_state = load_local_sync_state(&self.paths);
        let projects = scan_projects(&local_cfg, &hub_cfg, &local_state, running)?;

        for proj in &projects {
            if !proj.auto_sync {
                continue;
            }
            match proj.status {
                SyncStatus::LocalAhead | SyncStatus::LocalOnly => {
                    // Safe to push when PixCake is closed (for maximum consistency, also skip while running unless manual)
                    if !running {
                        match push_project_to_hub(
                            &self.paths,
                            &local_cfg,
                            &hub_cfg,
                            &proj.account,
                            proj.project_id,
                            false,
                        ) {
                            Ok(head) => self.log(
                                "success",
                                format!("已推送「{}」({}) → {}", proj.name, proj.project_id, head.rev_id),
                            ),
                            Err(e) => self.log(
                                "error",
                                format!("推送「{}」({}) 失败：{e}", proj.name, proj.project_id),
                            ),
                        }
                    }
                }
                SyncStatus::RemoteAhead | SyncStatus::RemoteOnly => {
                    if !running {
                        match pull_project_from_hub(
                            &self.paths,
                            &local_cfg,
                            &hub_cfg,
                            &proj.account,
                            proj.project_id,
                            false,
                            false,
                            false,
                        ) {
                            Ok(outcome) if outcome.applied => self.log(
                                "success",
                                format!("已安全导入/更新「{}」({}) 到本机像素蛋糕", proj.name, proj.project_id),
                            ),
                            Ok(_) => {}
                            Err(e) => self.log(
                                "error",
                                format!("拉取「{}」({}) 失败：{e}", proj.name, proj.project_id),
                            ),
                        }
                    }
                }
                SyncStatus::Conflict => {
                    if manual {
                        self.log(
                            "warn",
                            format!("项目「{}」({}) 存在双端冲突，已跳过自动同步", proj.name, proj.project_id),
                        );
                    }
                }
                _ => {}
            }
        }

        *self.sync_state.lock().unwrap() = "idle".into();
        *self.last_scan_utc.lock().unwrap() = Some(chrono::Utc::now().to_rfc3339());
        self.get_status_snapshot()
    }
}
