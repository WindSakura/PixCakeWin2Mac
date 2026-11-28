use anyhow::{anyhow, Result};
use sysinfo::{ProcessesToUpdate, System};

/// Check whether PixCake (`pixcake` / `pix-worker` on macOS, `pixcake.exe` on Windows) is currently running.
pub fn is_pixcake_running() -> bool {
    let mut sys = System::new();
    sys.refresh_processes(ProcessesToUpdate::All, true);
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
