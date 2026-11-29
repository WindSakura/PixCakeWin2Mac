use anyhow::{anyhow, Context, Result};
use std::env;

#[cfg(target_os = "macos")]
const LAUNCH_AGENT_LABEL: &str = "com.pixcakesync.desktop";

#[cfg(target_os = "windows")]
const WIN_RUN_KEY: &str = r"HKCU\Software\Microsoft\Windows\CurrentVersion\Run";
#[cfg(target_os = "windows")]
const WIN_RUN_VALUE: &str = "PixCakeSync";

#[cfg(target_os = "macos")]
fn plist_path() -> Result<std::path::PathBuf> {
    let home = dirs::home_dir().ok_or_else(|| anyhow!("无法获取用户主目录"))?;
    Ok(home
        .join("Library/LaunchAgents")
        .join(format!("{LAUNCH_AGENT_LABEL}.plist")))
}

#[cfg(target_os = "macos")]
fn xml_escape(input: &str) -> String {
    input
        .replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&apos;")
}

pub fn is_autostart_enabled() -> bool {
    #[cfg(target_os = "macos")]
    {
        return plist_path().map(|p| p.is_file()).unwrap_or(false);
    }
    #[cfg(target_os = "windows")]
    {
        use std::os::windows::process::CommandExt;
        use std::process::Command;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        return Command::new("reg.exe")
            .args(["query", WIN_RUN_KEY, "/v", WIN_RUN_VALUE])
            .creation_flags(CREATE_NO_WINDOW)
            .output()
            .map(|o| o.status.success())
            .unwrap_or(false);
    }
    #[cfg(not(any(target_os = "macos", target_os = "windows")))]
    {
        false
    }
}

pub fn set_autostart_enabled(enabled: bool) -> Result<bool> {
    let exe = env::current_exe().context("无法获取当前客户端可执行文件路径")?;
    let exe_str = exe.to_string_lossy().to_string();

    #[cfg(target_os = "macos")]
    {
        use std::fs;
        let path = plist_path()?;
        if enabled {
            if let Some(parent) = path.parent() {
                fs::create_dir_all(parent)?;
            }
            let escaped_exe = xml_escape(&exe_str);
            let plist = format!(
                r#"<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>Label</key>
    <string>{LAUNCH_AGENT_LABEL}</string>
    <key>ProgramArguments</key>
    <array>
        <string>{escaped_exe}</string>
        <string>--background</string>
    </array>
    <key>RunAtLoad</key>
    <true/>
    <key>KeepAlive</key>
    <false/>
    <key>ProcessType</key>
    <string>Background</string>
</dict>
</plist>
"#
            );
            fs::write(&path, plist)
                .with_context(|| format!("写入 macOS LaunchAgent 失败：{}", path.display()))?;
            Ok(true)
        } else {
            if path.is_file() {
                fs::remove_file(&path)
                    .with_context(|| format!("移除 macOS LaunchAgent 失败：{}", path.display()))?;
            }
            Ok(false)
        }
    }

    #[cfg(target_os = "windows")]
    {
        use std::os::windows::process::CommandExt;
        use std::process::Command;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        if enabled {
            let cmd_val = format!("\"{exe_str}\" --background");
            let status = Command::new("reg.exe")
                .args([
                    "add",
                    WIN_RUN_KEY,
                    "/v",
                    WIN_RUN_VALUE,
                    "/t",
                    "REG_SZ",
                    "/d",
                    &cmd_val,
                    "/f",
                ])
                .creation_flags(CREATE_NO_WINDOW)
                .status()
                .context("调用 reg.exe 写入开机自启动项失败")?;
            if !status.success() {
                return Err(anyhow!("写入 Windows 开机自启动注册表项失败"));
            }
            Ok(true)
        } else {
            let _ = Command::new("reg.exe")
                .args(["delete", WIN_RUN_KEY, "/v", WIN_RUN_VALUE, "/f"])
                .creation_flags(CREATE_NO_WINDOW)
                .status();
            Ok(false)
        }
    }

    #[cfg(not(any(target_os = "macos", target_os = "windows")))]
    {
        let _ = (enabled, exe_str);
        Err(anyhow!("当前平台暂不支持开机自启动"))
    }
}
