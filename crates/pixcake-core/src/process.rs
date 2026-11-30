use anyhow::{anyhow, Result};
use std::sync::{Mutex, OnceLock};
use sysinfo::{ProcessRefreshKind, ProcessesToUpdate, System};

static PROCESS_SYS: OnceLock<Mutex<System>> = OnceLock::new();

/// Check whether PixCake (`pixcake` / `pix-worker` on macOS, `pixcake.exe` on Windows) is currently running.
/// Reuses a single `System` instance and only refreshes process names to keep idle CPU near 0%.
pub fn is_pixcake_running() -> bool {
    let lock = PROCESS_SYS.get_or_init(|| Mutex::new(System::new()));
    let Ok(mut sys) = lock.lock() else {
        return false;
    };
    sys.refresh_processes_specifics(ProcessesToUpdate::All, true, ProcessRefreshKind::nothing());
    for proc_info in sys.processes().values() {
        let name = proc_info.name().to_string_lossy().to_ascii_lowercase();
        if name == "pixcake"
            || name == "pixcake.exe"
            || name == "pix-worker"
            || name == "pix-worker.exe"
        {
            return true;
        }
    }
    false
}

pub fn ensure_pixcake_closed() -> Result<()> {
    if is_pixcake_running() {
        return Err(anyhow!("请先正常退出像素蛋糕客户端，再执行写库操作。"));
    }
    Ok(())
}
