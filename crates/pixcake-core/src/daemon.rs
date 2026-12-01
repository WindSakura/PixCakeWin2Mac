use crate::config::{
    load_hub_config, load_local_config, HubConfig, LocalConfig, RuntimePaths, SyncPolicy,
};
use crate::hub::{
    heal_synced_markers, load_local_sync_state, pull_project_from_hub, push_project_to_hub,
    scan_projects, SyncStatus, SyncedProjectView,
};
use crate::paths::{extract_unmapped_prefixes_from_error, is_prefix_mapped, TargetOs};
use crate::process::is_pixcake_running;
use crate::snapshot::{list_backups, prune_old_backups, BackupSummary};
use anyhow::Result;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeSet, HashMap, VecDeque};
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

const MAX_LOG_ENTRIES: usize = 300;
const MAX_LOG_FILE_BYTES: u64 = 2 * 1024 * 1024;
const KEEP_LOG_TAIL_BYTES: usize = 1024 * 1024;
const BACKUP_CACHE_TTL: Duration = Duration::from_secs(10);
const STORAGE_CACHE_TTL: Duration = Duration::from_secs(600);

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
    unmapped_prefixes: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncProgressEvent {
    pub active: bool,
    pub operation: String, // "sync_cycle" | "batch_push" | "batch_pull"
    pub current: usize,
    pub total: usize,
    pub project_id: Option<i64>,
    pub project_name: String,
    pub phase: String, // "scanning" | "pushing" | "pulling" | "done"
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MountStatus {
    pub id: String,
    pub label: String,
    pub windows_prefix: String,
    pub mac_prefix: String,
    pub reachable: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StorageStats {
    pub hub_bytes: u64,
    pub backup_bytes: u64,
    pub backup_count: usize,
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
    #[serde(default)]
    pub unmapped_prefixes: Vec<String>,
    #[serde(default)]
    pub mounts: Vec<MountStatus>,
    #[serde(default)]
    pub storage_stats: StorageStats,
    pub pending_queue: Vec<PendingApplyItem>,
    pub projects: Vec<SyncedProjectView>,
    pub recent_logs: Vec<LogEntry>,
    pub backups: Vec<BackupSummary>,
}

type ProgressListener = Arc<dyn Fn(SyncProgressEvent) + Send + Sync>;
type NotificationListener = Arc<dyn Fn(String, String) + Send + Sync>;

pub struct SyncEngineService {
    pub paths: RuntimePaths,
    logs: Mutex<VecDeque<LogEntry>>,
    log_file_lock: Mutex<()>,
    failed_revs: Mutex<HashMap<String, FailedSyncRecord>>,
    backup_cache: Mutex<Option<(Instant, Vec<BackupSummary>)>>,
    storage_cache: Arc<Mutex<Option<(Instant, StorageStats)>>>,
    storage_refreshing: Arc<AtomicBool>,
    sync_state: Mutex<String>,
    last_scan_utc: Mutex<Option<String>>,
    last_pixcake_running: Mutex<bool>,
    sync_lock: Mutex<()>,
    progress_listener: Mutex<Option<ProgressListener>>,
    notification_listener: Mutex<Option<NotificationListener>>,
    last_notified_issue: Mutex<String>,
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
            storage_cache: Arc::new(Mutex::new(None)),
            storage_refreshing: Arc::new(AtomicBool::new(false)),
            sync_state: Mutex::new("idle".into()),
            last_scan_utc: Mutex::new(None),
            last_pixcake_running: Mutex::new(false),
            sync_lock: Mutex::new(()),
            progress_listener: Mutex::new(None),
            notification_listener: Mutex::new(None),
            last_notified_issue: Mutex::new(String::new()),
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

    pub fn set_progress_listener<F>(&self, listener: F)
    where
        F: Fn(SyncProgressEvent) + Send + Sync + 'static,
    {
        let mut guard = self
            .progress_listener
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        *guard = Some(Arc::new(listener));
    }

    pub fn emit_progress(&self, event: SyncProgressEvent) {
        let listener = self
            .progress_listener
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone();
        if let Some(cb) = listener {
            cb(event);
        }
    }

    pub fn set_notification_listener<F>(&self, listener: F)
    where
        F: Fn(String, String) + Send + Sync + 'static,
    {
        let mut guard = self
            .notification_listener
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        *guard = Some(Arc::new(listener));
    }

    pub fn notify_if_enabled(
        &self,
        local_cfg: &LocalConfig,
        title: impl Into<String>,
        body: impl Into<String>,
    ) {
        if !local_cfg.notifications_enabled {
            return;
        }
        let listener = self
            .notification_listener
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone();
        if let Some(cb) = listener {
            cb(title.into(), body.into());
        }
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
        let err_str = error.into();
        let unmapped_prefixes = extract_unmapped_prefixes_from_error(&err_str);
        let mut map = self.failed_revs.lock().unwrap_or_else(|e| e.into_inner());
        map.insert(
            project_key(account, project_id),
            FailedSyncRecord {
                rev_id: rev_id.unwrap_or("local").to_string(),
                error: err_str,
                unmapped_prefixes,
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
        let mut sc = self.storage_cache.lock().unwrap_or_else(|e| e.into_inner());
        *sc = None;
    }

    fn dir_bytes(root: &std::path::Path) -> u64 {
        if !root.is_dir() {
            return 0;
        }
        walkdir::WalkDir::new(root)
            .into_iter()
            .flatten()
            .filter_map(|e| e.metadata().ok())
            .filter(|m| m.is_file())
            .map(|m| m.len())
            .sum()
    }

    fn cached_storage_stats(&self, local_cfg: &LocalConfig, backup_count: usize) -> StorageStats {
        let mut stale = true;
        let mut current = StorageStats {
            hub_bytes: 0,
            backup_bytes: 0,
            backup_count,
        };
        {
            let cache = self.storage_cache.lock().unwrap_or_else(|e| e.into_inner());
            if let Some((ts, ref stats)) = *cache {
                current = stats.clone();
                current.backup_count = backup_count;
                if ts.elapsed() < STORAGE_CACHE_TTL {
                    stale = false;
                }
            }
        }
        if stale
            && self
                .storage_refreshing
                .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
                .is_ok()
        {
            let hub_dir = local_cfg.sync_hub_dir.clone();
            let backup_roots = self.backup_roots(local_cfg);
            let cache_ref = self.storage_cache.clone();
            let flag_ref = self.storage_refreshing.clone();
            std::thread::spawn(move || {
                let hub_bytes = if hub_dir.trim().is_empty() {
                    0
                } else {
                    Self::dir_bytes(std::path::Path::new(&hub_dir))
                };
                let mut backup_bytes = 0u64;
                for root in &backup_roots {
                    backup_bytes = backup_bytes.saturating_add(Self::dir_bytes(root));
                }
                let fresh = StorageStats {
                    hub_bytes,
                    backup_bytes,
                    backup_count,
                };
                let mut guard = cache_ref.lock().unwrap_or_else(|e| e.into_inner());
                *guard = Some((Instant::now(), fresh));
                flag_ref.store(false, Ordering::Release);
            });
        }
        current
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
        let mut all_unmapped = BTreeSet::new();
        let current_target_os = TargetOs::current();

        for p in &mut projects {
            if p.status == SyncStatus::Synced {
                // Auto-clear stale error if project is now synced
                self.clear_failure(&p.account, p.project_id);
            } else if let Some(rec) = failed_snapshot.get(&project_key(&p.account, p.project_id)) {
                p.last_error = Some(rec.error.clone());
                let active_unmapped: Vec<String> = rec
                    .unmapped_prefixes
                    .iter()
                    .filter(|pref| !is_prefix_mapped(pref, current_target_os, &hub_cfg.mappings))
                    .cloned()
                    .collect();
                for pref in &active_unmapped {
                    all_unmapped.insert(pref.clone());
                }
                p.unmapped_prefixes = active_unmapped;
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
        let storage_stats = self.cached_storage_stats(&local_cfg, backups.len());
        let is_win = crate::config::current_os_name() == "windows";
        let mut seen_mount_targets = std::collections::HashSet::new();
        let mounts: Vec<MountStatus> = hub_cfg
            .mappings
            .iter()
            .filter_map(|rule| {
                let checked = if is_win {
                    &rule.windows_prefix
                } else {
                    &rule.mac_prefix
                };
                let dedup_key = checked.trim().to_ascii_lowercase();
                if !seen_mount_targets.insert(dedup_key) {
                    return None;
                }
                Some(MountStatus {
                    id: rule.id.clone(),
                    label: rule.label.clone(),
                    windows_prefix: rule.windows_prefix.clone(),
                    mac_prefix: rule.mac_prefix.clone(),
                    reachable: std::path::Path::new(checked).exists(),
                })
            })
            .collect();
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
            unmapped_prefixes: all_unmapped.into_iter().collect(),
            mounts,
            storage_stats,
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
        if let Ok(healed) = heal_synced_markers(&self.paths, &local_cfg) {
            if healed > 0 {
                self.log(
                    "info",
                    format!("已为 {healed} 个内容一致的项目自动补建本地同步基线"),
                );
            }
        }
        let local_state = load_local_sync_state(&self.paths);
        let projects = scan_projects(&local_cfg, &hub_cfg, &local_state, running)?;
        let mut any_imported = false;
        let mut pushed_ok = 0usize;
        let mut pulled_ok = 0usize;
        let mut cycle_conflicts = 0usize;

        let mut actionable: Vec<(&SyncedProjectView, &'static str, &str)> = Vec::new();
        for proj in &projects {
            if !proj.auto_sync {
                continue;
            }
            let key = project_key(&proj.account, proj.project_id);
            let rev_token = proj.remote_rev_id.as_deref().unwrap_or("local");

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
                        actionable.push((proj, "pushing", rev_token));
                    }
                }
                SyncStatus::RemoteAhead | SyncStatus::RemoteOnly => {
                    if !running {
                        actionable.push((proj, "pulling", rev_token));
                    }
                }
                SyncStatus::Conflict => {
                    cycle_conflicts += 1;
                    if manual {
                        self.log(
                            "warn",
                            format!(
                                "项目「{}」({}) 存在双端冲突（{}）| 本机：{}张/已修{}/标星{} vs 对端({})：{}张/已修{}/标星{}",
                                proj.name,
                                proj.project_id,
                                proj.status_detail,
                                proj.thumbnail_count,
                                proj.edited_count,
                                proj.star_count,
                                proj.remote_source_os.as_deref().unwrap_or("对端"),
                                proj.remote_thumbnail_count,
                                proj.remote_edited_count,
                                proj.remote_star_count,
                            ),
                        );
                    }
                }
                _ => {}
            }
        }

        let total = actionable.len();
        for (idx, (proj, phase, rev_token)) in actionable.into_iter().enumerate() {
            self.emit_progress(SyncProgressEvent {
                active: true,
                operation: "sync_cycle".into(),
                current: idx + 1,
                total,
                project_id: Some(proj.project_id),
                project_name: proj.name.clone(),
                phase: phase.into(),
            });

            if phase == "pushing" {
                match push_project_to_hub(
                    &self.paths,
                    &local_cfg,
                    &hub_cfg,
                    &proj.account,
                    proj.project_id,
                    false,
                ) {
                    Ok(head) => {
                        pushed_ok += 1;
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
                        self.record_failure(&proj.account, proj.project_id, Some(rev_token), &msg);
                        self.log(
                            "error",
                            format!("推送「{}」({}) 失败：{msg}", proj.name, proj.project_id),
                        );
                    }
                }
            } else {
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
                            pulled_ok += 1;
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
                        self.record_failure(&proj.account, proj.project_id, Some(rev_token), &msg);
                        self.log(
                            "error",
                            format!("拉取「{}」({}) 失败：{msg}", proj.name, proj.project_id),
                        );
                    }
                }
            }
        }

        if total > 0 {
            self.emit_progress(SyncProgressEvent {
                active: false,
                operation: "sync_cycle".into(),
                current: total,
                total,
                project_id: None,
                project_name: String::new(),
                phase: "done".into(),
            });
        }

        if any_imported || pushed_ok > 0 {
            self.invalidate_backup_cache();
        }
        *self.sync_state.lock().unwrap_or_else(|e| e.into_inner()) = "idle".into();
        *self
            .last_scan_utc
            .lock()
            .unwrap_or_else(|e| e.into_inner()) = Some(chrono::Local::now().to_rfc3339());
        let snapshot = self.get_status_snapshot()?;

        if !manual && (pushed_ok > 0 || pulled_ok > 0) {
            self.notify_if_enabled(
                &local_cfg,
                "PixCake Sync 同步完成",
                format!("后台已推送 {pushed_ok} 个、安全导入更新 {pulled_ok} 个项目"),
            );
        }

        let issue_sig = format!(
            "c:{}:u:{}",
            cycle_conflicts,
            snapshot.unmapped_prefixes.join(",")
        );
        let should_notify_issue = {
            let mut prev = self
                .last_notified_issue
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            if (cycle_conflicts > 0 || !snapshot.unmapped_prefixes.is_empty())
                && *prev != issue_sig
            {
                *prev = issue_sig;
                true
            } else {
                if cycle_conflicts == 0 && snapshot.unmapped_prefixes.is_empty() {
                    prev.clear();
                }
                false
            }
        };
        if should_notify_issue {
            if !snapshot.unmapped_prefixes.is_empty() {
                self.notify_if_enabled(
                    &local_cfg,
                    "检测到未映射盘符",
                    format!(
                        "请打开 PixCake Sync 添加路径映射：{}",
                        snapshot.unmapped_prefixes.join("、")
                    ),
                );
            } else if cycle_conflicts > 0 {
                self.notify_if_enabled(
                    &local_cfg,
                    "检测到双端修改冲突",
                    format!("有 {cycle_conflicts} 个项目在双端均有修改，请在主界面对比并选择保留版本"),
                );
            }
        }

        Ok(snapshot)
    }
}
