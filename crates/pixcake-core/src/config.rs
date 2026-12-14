use anyhow::{anyhow, Context, Result};
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant, SystemTime};
use uuid::Uuid;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct PathMappingRule {
    pub id: String,
    pub label: String,
    pub windows_prefix: String,
    pub mac_prefix: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum SyncPolicy {
    AutoOnExit,
    PollAndExit,
    ManualOnly,
}

impl Default for SyncPolicy {
    fn default() -> Self {
        Self::PollAndExit
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum ProjectSelectionMode {
    SelectedOnly,
    AllLocal,
}

impl Default for ProjectSelectionMode {
    fn default() -> Self {
        Self::SelectedOnly
    }
}

/// Shared configuration stored inside `<SyncHub>/hub-config.json` so Windows and macOS stay aligned.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HubConfig {
    pub version: u32,
    pub mappings: Vec<PathMappingRule>,
    pub selection_mode: ProjectSelectionMode,
    /// Project IDs explicitly enabled for auto-sync (legacy ID-only format).
    pub enabled_projects: BTreeSet<i64>,
    /// Project IDs explicitly ignored (legacy ID-only format).
    pub ignored_projects: BTreeSet<i64>,
    /// Account-scoped project keys (`account:project_id`) explicitly enabled for auto-sync.
    #[serde(default)]
    pub enabled_project_keys: BTreeSet<String>,
    /// Account-scoped project keys (`account:project_id`) explicitly ignored.
    #[serde(default)]
    pub ignored_project_keys: BTreeSet<String>,
    pub include_originals: bool,
    pub max_snapshots_per_project: usize,
    pub updated_utc: String,
    pub updated_by: String,
}

impl Default for HubConfig {
    fn default() -> Self {
        Self {
            version: 1,
            mappings: Vec::new(),
            selection_mode: ProjectSelectionMode::SelectedOnly,
            enabled_projects: BTreeSet::new(),
            ignored_projects: BTreeSet::new(),
            enabled_project_keys: BTreeSet::new(),
            ignored_project_keys: BTreeSet::new(),
            include_originals: false,
            max_snapshots_per_project: 5,
            updated_utc: chrono::Utc::now().to_rfc3339(),
            updated_by: current_device_label(),
        }
    }
}

pub fn project_scope_key(account: &str, project_id: i64) -> String {
    format!("{account}:{project_id}")
}

impl HubConfig {
    pub fn is_project_auto_sync(&self, project_id: i64) -> bool {
        match self.selection_mode {
            ProjectSelectionMode::SelectedOnly => self.enabled_projects.contains(&project_id),
            ProjectSelectionMode::AllLocal => !self.ignored_projects.contains(&project_id),
        }
    }

    pub fn is_project_auto_sync_for(&self, account: &str, project_id: i64) -> bool {
        let key = project_scope_key(account, project_id);
        match self.selection_mode {
            ProjectSelectionMode::SelectedOnly => {
                if self.ignored_project_keys.contains(&key) {
                    return false;
                }
                self.enabled_project_keys.contains(&key) || self.enabled_projects.contains(&project_id)
            }
            ProjectSelectionMode::AllLocal => {
                if self.enabled_project_keys.contains(&key) {
                    return true;
                }
                !(self.ignored_project_keys.contains(&key) || self.ignored_projects.contains(&project_id))
            }
        }
    }

    pub fn set_project_auto_sync(&mut self, project_id: i64, enabled: bool) {
        match self.selection_mode {
            ProjectSelectionMode::SelectedOnly => {
                if enabled {
                    self.enabled_projects.insert(project_id);
                } else {
                    self.enabled_projects.remove(&project_id);
                }
            }
            ProjectSelectionMode::AllLocal => {
                if enabled {
                    self.ignored_projects.remove(&project_id);
                } else {
                    self.ignored_projects.insert(project_id);
                }
            }
        }
        self.updated_utc = chrono::Utc::now().to_rfc3339();
    }

    pub fn set_project_auto_sync_for(&mut self, account: &str, project_id: i64, enabled: bool) {
        let key = project_scope_key(account, project_id);
        match self.selection_mode {
            ProjectSelectionMode::SelectedOnly => {
                if enabled {
                    self.enabled_project_keys.insert(key.clone());
                    self.ignored_project_keys.remove(&key);
                } else {
                    self.enabled_project_keys.remove(&key);
                    if self.enabled_projects.contains(&project_id) {
                        self.ignored_project_keys.insert(key);
                    }
                }
            }
            ProjectSelectionMode::AllLocal => {
                if enabled {
                    self.ignored_project_keys.remove(&key);
                    if self.ignored_projects.contains(&project_id) {
                        self.enabled_project_keys.insert(key);
                    }
                } else {
                    self.ignored_project_keys.insert(key.clone());
                    self.enabled_project_keys.remove(&key);
                }
            }
        }
        self.updated_utc = chrono::Utc::now().to_rfc3339();
    }
}

fn default_true() -> bool {
    true
}

/// Per-machine configuration stored in portable dir or OS app-data dir.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalConfig {
    pub device_id: String,
    pub device_name: String,
    pub pixcake_data_dir: String,
    pub pixcake_workspace_dir: Option<String>,
    pub sync_hub_dir: String,
    pub sync_policy: SyncPolicy,
    pub poll_interval_secs: u64,
    pub auto_sync_paused: bool,
    pub notifications_enabled: bool,
    pub launch_at_login: bool,
    #[serde(default = "default_true")]
    pub close_to_tray: bool,
    pub theme_mode: String, // "system" | "light" | "dark"
}

impl Default for LocalConfig {
    fn default() -> Self {
        let data_dir = default_pixcake_data_dir();
        Self {
            device_id: Uuid::new_v4().to_string(),
            device_name: current_device_label(),
            pixcake_data_dir: data_dir.to_string_lossy().to_string(),
            pixcake_workspace_dir: None,
            sync_hub_dir: default_sync_hub_dir().to_string_lossy().to_string(),
            sync_policy: SyncPolicy::PollAndExit,
            poll_interval_secs: 20,
            auto_sync_paused: false,
            notifications_enabled: true,
            launch_at_login: false,
            close_to_tray: true,
            theme_mode: "system".to_string(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RuntimePaths {
    pub portable: bool,
    pub app_dir: PathBuf,
    pub config_file: PathBuf,
    pub local_state_file: PathBuf,
    pub log_file: PathBuf,
}

pub fn current_os_name() -> &'static str {
    if cfg!(target_os = "macos") {
        "macos"
    } else if cfg!(target_os = "windows") {
        "windows"
    } else {
        "linux"
    }
}

pub fn current_device_label() -> String {
    let host = std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .unwrap_or_else(|_| current_os_name().to_string());
    format!("{}-{}", current_os_name(), host)
}

pub fn default_pixcake_data_dir() -> PathBuf {
    #[cfg(target_os = "macos")]
    {
        if let Some(home) = dirs::home_dir() {
            return home.join("Library/Application Support/PixCake-qt_pro");
        }
    }
    #[cfg(target_os = "windows")]
    {
        if let Ok(appdata) = std::env::var("APPDATA") {
            return PathBuf::from(appdata).join("PixCake-qt_pro");
        }
        if let Some(cfg) = dirs::config_dir() {
            return cfg.join("PixCake-qt_pro");
        }
    }
    dirs::home_dir()
        .unwrap_or_else(|| PathBuf::from("."))
        .join("PixCake-qt_pro")
}

pub fn default_sync_hub_dir() -> PathBuf {
    dirs::home_dir()
        .unwrap_or_else(|| PathBuf::from("."))
        .join("PixCakeSyncHub")
}

/// Detect portable mode:
/// - Check env `PIXCAKE_SYNC_PORTABLE_DIR`
/// - Check sibling `portable` / `portable.flag` next to executable (or next to `.app` bundle on macOS)
pub fn detect_runtime_paths(override_app_dir: Option<&Path>) -> RuntimePaths {
    if let Some(dir) = override_app_dir {
        return RuntimePaths {
            portable: true,
            app_dir: dir.to_path_buf(),
            config_file: dir.join("local-config.json"),
            local_state_file: dir.join("local-state.json"),
            log_file: dir.join("pixcake-sync.log"),
        };
    }

    if let Ok(env_dir) = std::env::var("PIXCAKE_SYNC_PORTABLE_DIR") {
        let p = PathBuf::from(env_dir);
        return RuntimePaths {
            portable: true,
            app_dir: p.clone(),
            config_file: p.join("local-config.json"),
            local_state_file: p.join("local-state.json"),
            log_file: p.join("pixcake-sync.log"),
        };
    }

    if let Ok(exe) = std::env::current_exe() {
        let mut candidate_roots = Vec::new();
        if let Some(parent) = exe.parent() {
            candidate_roots.push(parent.to_path_buf());
            // macOS bundle layout: Foo.app/Contents/MacOS/foo -> check Foo.app's parent dir
            #[cfg(target_os = "macos")]
            {
                if parent.ends_with("Contents/MacOS") {
                    if let Some(app_parent) = parent
                        .parent()
                        .and_then(|p| p.parent())
                        .and_then(|p| p.parent())
                    {
                        candidate_roots.push(app_parent.to_path_buf());
                    }
                }
            }
        }
        for root in candidate_roots {
            let portable_dir = root.join("portable");
            let portable_flag = root.join("portable.flag");
            let portable_toml = root.join("pixcake-sync-portable");
            if portable_dir.is_dir() || portable_flag.is_file() || portable_toml.is_file() {
                return RuntimePaths {
                    portable: true,
                    app_dir: portable_dir.clone(),
                    config_file: portable_dir.join("local-config.json"),
                    local_state_file: portable_dir.join("local-state.json"),
                    log_file: portable_dir.join("pixcake-sync.log"),
                };
            }
        }
    }

    let std_dir = dirs::config_dir()
        .unwrap_or_else(|| PathBuf::from("."))
        .join("PixCakeSync");
    RuntimePaths {
        portable: false,
        app_dir: std_dir.clone(),
        config_file: std_dir.join("local-config.json"),
        local_state_file: std_dir.join("local-state.json"),
        log_file: std_dir.join("pixcake-sync.log"),
    }
}

pub fn load_local_config(paths: &RuntimePaths) -> Result<LocalConfig> {
    if !paths.config_file.is_file() {
        return Ok(LocalConfig::default());
    }
    let text = fs::read_to_string(&paths.config_file)
        .with_context(|| format!("读取本机配置失败：{}", paths.config_file.display()))?;
    let cfg: LocalConfig = serde_json::from_str(&text)
        .with_context(|| format!("解析本机配置失败：{}", paths.config_file.display()))?;
    Ok(cfg)
}

pub fn save_local_config(paths: &RuntimePaths, cfg: &LocalConfig) -> Result<()> {
    fs::create_dir_all(&paths.app_dir)?;
    atomic_write_json(&paths.config_file, cfg)
}

pub fn load_hub_config(hub_dir: &Path) -> Result<HubConfig> {
    let path = hub_dir.join("hub-config.json");
    if !path.is_file() {
        return Ok(HubConfig::default());
    }
    let text = fs::read_to_string(&path)
        .with_context(|| format!("读取同步仓配置失败：{}", path.display()))?;
    let cfg: HubConfig = serde_json::from_str(&text)
        .with_context(|| format!("解析同步仓配置失败：{}", path.display()))?;
    Ok(cfg)
}

/// Cross-machine advisory lockfile guard stored under `<hub_dir>/.locks/<name>.lock`.
/// Automatically evicts stale locks older than 10 minutes and removes the lockfile on drop.
pub struct HubLockGuard {
    lock_path: PathBuf,
}

impl Drop for HubLockGuard {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.lock_path);
    }
}

fn parse_lock_utc(lock_path: &Path) -> Option<chrono::DateTime<chrono::Utc>> {
    let text = fs::read_to_string(lock_path).ok()?;
    let token = text
        .split_whitespace()
        .find_map(|part| part.strip_prefix("utc="))?;
    chrono::DateTime::parse_from_rfc3339(token)
        .ok()
        .map(|dt| dt.with_timezone(&chrono::Utc))
}

pub fn acquire_hub_lock(hub_dir: &Path, name: &str, timeout: Duration) -> Result<HubLockGuard> {
    const STALE_SECS: u64 = 600;
    let locks_dir = hub_dir.join(".locks");
    fs::create_dir_all(&locks_dir)?;
    let safe_name: String = name
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || c == '-' || c == '_' { c } else { '_' })
        .collect();
    let lock_path = locks_dir.join(format!("{safe_name}.lock"));
    let deadline = Instant::now() + timeout;
    let mut first_seen_at: Option<Instant> = None;
    let mut last_observed_sig: Option<(u64, Option<SystemTime>)> = None;

    loop {
        match OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&lock_path)
        {
            Ok(mut f) => {
                let _ = writeln!(
                    f,
                    "pid={} device={} utc={}",
                    std::process::id(),
                    current_device_label(),
                    chrono::Utc::now().to_rfc3339()
                );
                return Ok(HubLockGuard { lock_path });
            }
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {
                if let Ok(meta) = fs::metadata(&lock_path) {
                    let modified = meta.modified().ok();
                    let sig = (meta.len(), modified);
                    let now_inst = Instant::now();
                    if last_observed_sig != Some(sig) {
                        last_observed_sig = Some(sig);
                        first_seen_at = Some(now_inst);
                    }

                    let observed_stale = first_seen_at
                        .map(|t| now_inst.duration_since(t).as_secs() > STALE_SECS)
                        .unwrap_or(false);

                    // Cross-check mtime against the lockfile's UTC timestamp so dual-OS clock skew
                    // neither evicts active locks prematurely nor fails to evict truly stale ones.
                    let timestamp_stale = match modified {
                        Some(m) => match SystemTime::now().duration_since(m) {
                            Ok(elapsed) if elapsed.as_secs() > STALE_SECS => match parse_lock_utc(&lock_path) {
                                Some(lock_utc) => {
                                    chrono::Utc::now()
                                        .signed_duration_since(lock_utc)
                                        .num_seconds()
                                        > STALE_SECS as i64
                                }
                                None => true,
                            },
                            _ => false,
                        },
                        None => false,
                    };

                    if observed_stale || timestamp_stale {
                        let _ = fs::remove_file(&lock_path);
                        first_seen_at = None;
                        last_observed_sig = None;
                        continue;
                    }
                }
                if Instant::now() >= deadline {
                    return Err(anyhow!(
                        "同步仓正在被另一台设备写入（锁文件：{}），请稍后重试。",
                        lock_path.display()
                    ));
                }
                std::thread::sleep(Duration::from_millis(80));
            }
            Err(e) => return Err(e.into()),
        }
    }
}

pub fn save_hub_config(hub_dir: &Path, cfg: &HubConfig) -> Result<()> {
    if hub_dir.as_os_str().is_empty() {
        return Err(anyhow!("同步仓目录不能为空"));
    }
    fs::create_dir_all(hub_dir)?;
    let _lock = acquire_hub_lock(hub_dir, "hub-config", Duration::from_secs(5))?;
    atomic_write_json(&hub_dir.join("hub-config.json"), cfg)
}

pub fn mutate_hub_config<F>(hub_dir: &Path, mutator: F) -> Result<HubConfig>
where
    F: FnOnce(&mut HubConfig) -> Result<()>,
{
    if hub_dir.as_os_str().is_empty() {
        return Err(anyhow!("同步仓目录不能为空"));
    }
    fs::create_dir_all(hub_dir)?;
    let _lock = acquire_hub_lock(hub_dir, "hub-config", Duration::from_secs(5))?;
    let mut cfg = load_hub_config(hub_dir)?;
    mutator(&mut cfg)?;
    atomic_write_json(&hub_dir.join("hub-config.json"), &cfg)?;
    Ok(cfg)
}

pub fn atomic_write_json<T: Serialize>(path: &Path, value: &T) -> Result<()> {
    let parent = path
        .parent()
        .ok_or_else(|| anyhow!("无效目标路径：{}", path.display()))?;
    fs::create_dir_all(parent)?;
    let mut text = serde_json::to_string_pretty(value)?;
    text.push('\n');
    let tmp = parent.join(format!(
        ".{}.{}.tmp",
        path.file_name().and_then(|s| s.to_str()).unwrap_or("file"),
        Uuid::new_v4().simple()
    ));
    fs::write(&tmp, text.as_bytes())?;
    let mut last_err = None;
    for attempt in 0..6u64 {
        match fs::rename(&tmp, path) {
            Ok(()) => return Ok(()),
            Err(e) => {
                last_err = Some(e);
                std::thread::sleep(Duration::from_millis(30 * (attempt + 1)));
            }
        }
    }
    let _ = fs::remove_file(&tmp);
    Err(last_err
        .map(anyhow::Error::from)
        .unwrap_or_else(|| anyhow!("原子写入失败：{}", path.display())))
}
