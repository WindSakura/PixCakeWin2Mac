use crate::config::{
    load_hub_config, load_local_config, HubConfig, LocalConfig, RuntimePaths, SyncPolicy,
};
use crate::hub::{
    load_local_sync_state, pull_project_from_hub, push_project_to_hub, scan_projects, SyncStatus,
    SyncedProjectView,
};
use crate::process::is_pixcake_running;
use crate::snapshot::{list_backups, prune_old_backups, BackupSummary};
use anyhow::Result;
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, VecDeque};
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

const MAX_LOG_ENTRIES: usize = 300;
const MAX_LOG_FILE_BYTES: u64 = 2 * 1024 * 1024;
const KEEP_LOG_TAIL_BYTES: usize = 1024 * 1024;
const BACKUP_CACHE_TTL: Duration = Duration::from_secs(10);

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

#[derive(Debug, Clone)]
struct FailedSyncRecord {
    rev_id: String,
    error: String,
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
    #[serde(default)]
    pub failed_count: usize,
    pub pending_queue: Vec<PendingApplyItem>,
    pub projects: Vec<SyncedProjectView>,
    pub recent_logs: Vec<LogEntry>,
    pub backups: Vec<BackupSummary>,
}

pub struct SyncEngineService {
    pub paths: RuntimePaths,
    logs: Mutex<VecDeque<LogEntry>>,
    log_file_lock: Mutex<()>,
    failed_revs: Mutex<HashMap<String, FailedSyncRecord>>,
    backup_cache: Mutex<Option<(Instant, Vec<BackupSummary>)>>,
    sync_state: Mutex<String>,
    last_scan_utc: Mutex<Option<String>>,
    last_pixcake_running: Mutex<bool>,
    sync_lock: Mutex<()>,
}

fn project_key(account: &str, project_id: i64) -> String {
    format!("{account}:{project_id}")
}

fn parse_log_line(line: &str) -> Option<LogEntry> {
    // Format: [2026-11-30T16:30:05+08:00] [INFO] message
    let rest = line.strip_prefix('[')?;
    let (ts, rest) = rest.split_once("] [")?;
    let (lvl, msg) = rest.split_once("] ")?;
    Some(LogEntry {
        timestamp_utc: ts.to_string(),
        level: lvl.to_ascii_lowercase(),
        message: msg.to_string(),
    })
}

impl SyncEngineService {
    pub fn new(paths: RuntimePaths) -> Arc<Self> {
        let mut initial_logs = VecDeque::with_capacity(MAX_LOG_ENTRIES);
        if let Ok(content) = fs::read_to_string(&paths.log_file) {
            let parsed: Vec<LogEntry> = content
                .lines()
                .rev()
                .filter_map(parse_log_line)
                .take(120)
                .collect();
            for entry in parsed {
                initial_logs.push_back(entry);
            }
        }

        let svc = Arc::new(Self {
            paths,
            logs: Mutex::new(initial_logs),
            log_file_lock: Mutex::new(()),
            failed_revs: Mutex::new(HashMap::new()),
            backup_cache: Mutex::new(None),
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

    /// Acquire the global sync mutex so manual/batch/rollback commands never race with the background daemon.
    pub fn with_sync_lock<F, T>(&self, f: F) -> T
    where
        F: FnOnce() -> T,
    {
        let _guard = self.sync_lock.lock().unwrap_or_else(|e| e.into_inner());
        f()
    }

    pub fn log(&self, level: &str, message: impl Into<String>) {
        let msg = message.into();
        let ts = chrono::Local::now().to_rfc3339();
        let entry = LogEntry {
            timestamp_utc: ts.clone(),
            level: level.to_string(),
            message: msg.clone(),
        };
        {
            let mut logs = self.logs.lock().unwrap_or_else(|e| e.into_inner());
            if logs.len() >= MAX_LOG_ENTRIES {
                logs.pop_back();
            }
            logs.push_front(entry);
        }
        self.append_log_file(&ts, level, &msg);
    }

    fn append_log_file(&self, ts: &str, level: &str, message: &str) {
        let _guard = self.log_file_lock.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(parent) = self.paths.log_file.parent() {
            let _ = fs::create_dir_all(parent);
        }
        if let Ok(meta) = fs::metadata(&self.paths.log_file) {
            if meta.len() > MAX_LOG_FILE_BYTES {
                if let Ok(bytes) = fs::read(&self.paths.log_file) {
                    let start = bytes.len().saturating_sub(KEEP_LOG_TAIL_BYTES);
                    let cut = bytes[start..]
                        .iter()
                        .position(|&b| b == b'\n')
                        .map(|p| start + p + 1)
                        .unwrap_or(start);
                    let _ = fs::write(&self.paths.log_file, &bytes[cut..]);
                }
            }
        }
        if let Ok(mut f) = OpenOptions::new()
            .create(true)
            .append(true)
            .open(&self.paths.log_file)
        {
            let clean = message.replace(['\r', '\n'], " ");
            let _ = writeln!(f, "[{ts}] [{}] {clean}", level.to_ascii_uppercase());
        }
    }

    pub fn clear_logs(&self) {
        {
            let mut logs = self.logs.lock().unwrap_or_else(|e| e.into_inner());
            logs.clear();
        }
        {
            let _guard = self.log_file_lock.lock().unwrap_or_else(|e| e.into_inner());
            let _ = fs::write(&self.paths.log_file, b"");
        }
        self.log("info", "已清空本地同步日志");
    }

    pub fn record_failure(
        &self,
        account: &str,
        project_id: i64,
        rev_id: Option<&str>,
        error: impl Into<String>,
    ) {
        let mut map = self.failed_revs.lock().unwrap_or_else(|e| e.into_inner());
        map.insert(
            project_key(account, project_id),
            FailedSyncRecord {
                rev_id: rev_id.unwrap_or("local").to_string(),
                error: error.into(),
            },
        );
    }

    pub fn clear_failure(&self, account: &str, project_id: i64) {
        let mut map = self.failed_revs.lock().unwrap_or_else(|e| e.into_inner());
        map.remove(&project_key(account, project_id));
    }

    pub fn clear_all_failures(&self) {
        let mut map = self.failed_revs.lock().unwrap_or_else(|e| e.into_inner());
        map.clear();
    }

    pub fn invalidate_backup_cache(&self) {
        let mut cache = self.backup_cache.lock().unwrap_or_else(|e| e.into_inner());
        *cache = None;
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

    fn cached_backups(&self, local_cfg: &LocalConfig) -> Vec<BackupSummary> {
        {
            let cache = self.backup_cache.lock().unwrap_or_else(|e| e.into_inner());
            if let Some((ts, ref list)) = *cache {
                if ts.elapsed() < BACKUP_CACHE_TTL {
                    return list.clone();
                }
            }
        }
        let fresh = list_backups(&self.backup_roots(local_cfg));
        let mut cache = self.backup_cache.lock().unwrap_or_else(|e| e.into_inner());
        *cache = Some((Instant::now(), fresh.clone()));
        fresh
    }

    pub fn prune_backups(&self, keep_per_project: usize) -> Result<usize> {
        let removed = self.with_sync_lock(|| {
            let local_cfg = load_local_config(&self.paths)?;
            let roots = self.backup_roots(&local_cfg);
            Ok::<usize, anyhow::Error>(prune_old_backups(&roots, keep_per_project))
        })?;
        self.invalidate_backup_cache();
        self.log(
            "info",
            format!("已清理 {removed} 份旧备份/已回滚记录（每个项目保留最新 {keep_per_project} 份）"),
        );
        Ok(removed)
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
        let mut projects = scan_projects(&local_cfg, &hub_cfg, &local_state, running)?;

        let failed_snapshot = self
            .failed_revs
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone();

        let mut pending_queue = Vec::new();
        let mut conflict_count = 0usize;
        let mut failed_count = 0usize;

        for p in &mut projects {
            if p.status == SyncStatus::Synced {
                // Auto-clear stale error if project is now synced
                self.clear_failure(&p.account, p.project_id);
            } else if let Some(rec) = failed_snapshot.get(&project_key(&p.account, p.project_id)) {
                p.last_error = Some(rec.error.clone());
                failed_count += 1;
            }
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
            let s = self
                .sync_state
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .clone();
            if s == "syncing" {
                s
            } else if conflict_count > 0 {
                "conflict".into()
            } else if failed_count > 0 {
                "error".into()
            } else if !pending_queue.is_empty() {
                "waiting_pixcake_exit".into()
            } else {
                "idle".into()
            }
        };

        let backups = self.cached_backups(&local_cfg);
        let recent_logs = self
            .logs
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .iter()
            .cloned()
            .collect();
        let last_scan_utc = self
            .last_scan_utc
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone();

        Ok(DaemonStatusSnapshot {
            portable_mode: self.paths.portable,
            app_dir: self.paths.app_dir.to_string_lossy().into_owned(),
            current_os: crate::config::current_os_name().into(),
            pixcake_running: running,
            auto_sync_paused: local_cfg.auto_sync_paused,
            sync_state: current_state,
            last_scan_utc,
            conflict_count,
            failed_count,
            pending_queue,
            projects,
            recent_logs,
            backups,
        })
    }

    /// Execute one background sync cycle (safe to call from timer, file watcher, or manual trigger).
    pub fn run_sync_cycle(&self, manual: bool) -> Result<DaemonStatusSnapshot> {
        let _guard = self.sync_lock.lock().unwrap_or_else(|e| e.into_inner());
        let (local_cfg, hub_cfg) = self.load_configs()?;
        let running = is_pixcake_running();

        let prev_running = {
            let mut lr = self
                .last_pixcake_running
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            let prev = *lr;
            *lr = running;
            prev
        };
        let just_exited = prev_running && !running;
        if just_exited {
            self.log("info", "检测到像素蛋糕已正常退出，开始检查待同步项目…");
        }
        if manual {
            self.clear_all_failures();
        }

        if !manual
            && (local_cfg.auto_sync_paused || local_cfg.sync_policy == SyncPolicy::ManualOnly)
        {
            *self
                .last_scan_utc
                .lock()
                .unwrap_or_else(|e| e.into_inner()) = Some(chrono::Local::now().to_rfc3339());
            return self.get_status_snapshot();
        }
        if !manual && local_cfg.sync_policy == SyncPolicy::AutoOnExit && !just_exited {
            *self
                .last_scan_utc
                .lock()
                .unwrap_or_else(|e| e.into_inner()) = Some(chrono::Local::now().to_rfc3339());
            return self.get_status_snapshot();
        }

        *self.sync_state.lock().unwrap_or_else(|e| e.into_inner()) = "syncing".into();
        let local_state = load_local_sync_state(&self.paths);
        let projects = scan_projects(&local_cfg, &hub_cfg, &local_state, running)?;
        let mut any_imported = false;

        for proj in &projects {
            if !proj.auto_sync {
                continue;
            }
            let key = project_key(&proj.account, proj.project_id);
            let rev_token = proj
                .remote_rev_id
                .as_deref()
                .unwrap_or("local");

            if !manual {
                let already_failed_same_rev = self
                    .failed_revs
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .get(&key)
                    .map(|rec| rec.rev_id == rev_token)
                    .unwrap_or(false);
                if already_failed_same_rev {
                    continue;
                }
            }

            match proj.status {
                SyncStatus::LocalAhead | SyncStatus::LocalOnly => {
                    if !running {
                        match push_project_to_hub(
                            &self.paths,
                            &local_cfg,
                            &hub_cfg,
                            &proj.account,
                            proj.project_id,
                            false,
                        ) {
                            Ok(head) => {
                                self.clear_failure(&proj.account, proj.project_id);
                                self.log(
                                    "success",
                                    format!(
                                        "已推送「{}」({}) → {}",
                                        proj.name, proj.project_id, head.rev_id
                                    ),
                                );
                            }
                            Err(e) => {
                                let msg = e.to_string();
                                self.record_failure(
                                    &proj.account,
                                    proj.project_id,
                                    Some(rev_token),
                                    &msg,
                                );
                                self.log(
                                    "error",
                                    format!("推送「{}」({}) 失败：{msg}", proj.name, proj.project_id),
                                );
                            }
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
                            Ok(outcome) => {
                                self.clear_failure(&proj.account, proj.project_id);
                                if outcome.applied {
                                    any_imported = true;
                                    self.log(
                                        "success",
                                        format!(
                                            "已安全导入/更新「{}」({}) 到本机像素蛋糕",
                                            proj.name, proj.project_id
                                        ),
                                    );
                                }
                            }
                            Err(e) => {
                                let msg = e.to_string();
                                self.record_failure(
                                    &proj.account,
                                    proj.project_id,
                                    Some(rev_token),
                                    &msg,
                                );
                                self.log(
                                    "error",
                                    format!("拉取「{}」({}) 失败：{msg}", proj.name, proj.project_id),
                                );
                            }
                        }
                    }
                }
                SyncStatus::Conflict => {
                    if manual {
                        self.log(
                            "warn",
                            format!(
                                "项目「{}」({}) 存在双端冲突，已跳过自动同步",
                                proj.name, proj.project_id
                            ),
                        );
                    }
                }
                _ => {}
            }
        }

        if any_imported {
            self.invalidate_backup_cache();
        }
        *self.sync_state.lock().unwrap_or_else(|e| e.into_inner()) = "idle".into();
        *self
            .last_scan_utc
            .lock()
            .unwrap_or_else(|e| e.into_inner()) = Some(chrono::Local::now().to_rfc3339());
        self.get_status_snapshot()
    }
}
