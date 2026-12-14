mod autostart;
mod commands;

use commands::AppState;
use pixcake_core::config::{detect_runtime_paths, load_local_config, save_local_config};
use pixcake_core::daemon::{DaemonStatusSnapshot, SyncEngineService, SyncTrigger};
use serde::{Deserialize, Serialize};
use std::fs;
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
#[cfg(target_os = "macos")]
use tauri::menu::Submenu;
#[cfg(not(target_os = "macos"))]
use tauri::tray::{MouseButton, MouseButtonState, TrayIconEvent};
use tauri::tray::TrayIconBuilder;
use tauri::{
    AppHandle, Emitter, Manager, PhysicalPosition, PhysicalSize, Position, RunEvent, Size,
    WindowEvent,
};
use tauri_plugin_notification::NotificationExt;
use uuid::Uuid;

const SINGLE_INSTANCE_SHOW: &str = "PIXCAKE_SYNC_SHOW_V2:";
const SINGLE_INSTANCE_PING: &str = "PIXCAKE_SYNC_PING_V2:";
const SINGLE_INSTANCE_ACK: &str = "PIXCAKE_SYNC_OK_V2:";
const MAIN_TRAY_ID: &str = "main-tray";
const WINDOW_STATE_FILE: &str = "window-state.json";
const WINDOW_SAVE_THROTTLE: Duration = Duration::from_millis(400);

pub struct TrayController {
    status_item: MenuItem<tauri::Wry>,
    pause_item: MenuItem<tauri::Wry>,
    last_rendered: Mutex<Option<(String, String, String)>>,
    refresh_inflight: AtomicBool,
    refresh_pending: AtomicBool,
}

pub fn refresh_tray_status(app: &AppHandle, snapshot: &DaemonStatusSnapshot) {
    let pause_text = if snapshot.auto_sync_paused {
        "恢复后台自动同步"
    } else {
        "暂停后台自动同步"
    };

    let pending_count = snapshot.pending_queue.len();
    let mut issue_parts: Vec<String> = Vec::new();
    if snapshot.conflict_count > 0 {
        issue_parts.push(format!("冲突 {}", snapshot.conflict_count));
    }
    if snapshot.failed_count > 0 {
        issue_parts.push(format!("失败 {}", snapshot.failed_count));
    }
    if pending_count > 0 {
        issue_parts.push(format!("待应用 {pending_count}"));
    }

    let status_text = if snapshot.auto_sync_paused {
        "状态：已暂停".to_string()
    } else if snapshot.pixcake_running {
        "状态：像素蛋糕运行中".to_string()
    } else if !issue_parts.is_empty() {
        format!("状态：{}", issue_parts.join(" · "))
    } else {
        format!("状态：正常（{} 个项目）", snapshot.projects.len())
    };

    let mut tooltip_parts: Vec<String> = Vec::new();
    if snapshot.auto_sync_paused {
        tooltip_parts.push("已暂停".to_string());
    } else if snapshot.pixcake_running {
        tooltip_parts.push("像素蛋糕运行中".to_string());
    }
    tooltip_parts.extend(issue_parts);
    let tooltip_text = if tooltip_parts.is_empty() {
        format!("PixCake Sync — 正常（{} 个项目）", snapshot.projects.len())
    } else {
        format!("PixCake Sync — {}", tooltip_parts.join(" · "))
    };

    if let Some(ctrl) = app.try_state::<TrayController>() {
        let next_state = (status_text.clone(), pause_text.to_string(), tooltip_text.clone());
        {
            let mut guard = ctrl.last_rendered.lock().unwrap_or_else(|e| e.into_inner());
            if guard.as_ref() == Some(&next_state) {
                return;
            }
            *guard = Some(next_state);
        }
        let _ = ctrl.status_item.set_text(&status_text);
        let _ = ctrl.pause_item.set_text(pause_text);
    }
    if let Some(tray) = app.tray_by_id(MAIN_TRAY_ID) {
        let _ = tray.set_tooltip(Some(tooltip_text.as_str()));
    }
}

pub fn spawn_tray_refresh(app: AppHandle, service: Arc<SyncEngineService>) {
    let Some(ctrl) = app.try_state::<TrayController>() else {
        return;
    };
    ctrl.refresh_pending.store(true, Ordering::Release);
    if ctrl
        .refresh_inflight
        .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
        .is_err()
    {
        return;
    }
    tauri::async_runtime::spawn_blocking(move || loop {
        if let Some(ctrl) = app.try_state::<TrayController>() {
            ctrl.refresh_pending.store(false, Ordering::Release);
        }
        if let Ok(snap) = service.get_status_snapshot() {
            refresh_tray_status(&app, &snap);
        }
        let Some(ctrl) = app.try_state::<TrayController>() else {
            break;
        };
        if !ctrl.refresh_pending.load(Ordering::Acquire) {
            ctrl.refresh_inflight.store(false, Ordering::Release);
            if !ctrl.refresh_pending.load(Ordering::Acquire)
                || ctrl
                    .refresh_inflight
                    .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
                    .is_err()
            {
                break;
            }
        }
    });
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
struct WindowBounds {
    width: u32,
    height: u32,
    x: i32,
    y: i32,
}

impl WindowBounds {
    fn is_valid_size(&self) -> bool {
        (520..=7680).contains(&self.width) && (560..=4320).contains(&self.height)
    }

    fn is_valid(&self) -> bool {
        self.is_valid_size()
            && self.x > -16000
            && self.y > -16000
            && self.x < 32000
            && self.y < 32000
    }
}

struct WindowStateTracker {
    path: PathBuf,
    current: Option<WindowBounds>,
    last_saved: Option<WindowBounds>,
    last_write_at: Instant,
}

impl WindowStateTracker {
    fn new(path: PathBuf, initial: Option<WindowBounds>) -> Self {
        Self {
            path,
            current: initial,
            last_saved: initial,
            last_write_at: Instant::now() - WINDOW_SAVE_THROTTLE,
        }
    }

    fn record(&mut self, bounds: WindowBounds, immediate: bool) {
        if !bounds.is_valid() {
            return;
        }
        self.current = Some(bounds);
        if self.last_saved == Some(bounds) {
            return;
        }
        if immediate || self.last_write_at.elapsed() >= WINDOW_SAVE_THROTTLE {
            self.write_bounds(bounds);
        }
    }

    fn flush(&mut self) {
        if let Some(bounds) = self.current {
            if self.last_saved != Some(bounds) && bounds.is_valid() {
                self.write_bounds(bounds);
            }
        }
    }

    fn write_bounds(&mut self, bounds: WindowBounds) {
        let Ok(json) = serde_json::to_vec_pretty(&bounds) else {
            return;
        };
        if let Some(parent) = self.path.parent() {
            let _ = fs::create_dir_all(parent);
        }
        let tmp = self.path.with_extension(format!(
            "json.{}.tmp",
            Uuid::new_v4().simple()
        ));
        let ok = if fs::write(&tmp, &json).is_ok() {
            if fs::rename(&tmp, &self.path).is_ok() {
                true
            } else {
                let _ = fs::remove_file(&tmp);
                fs::write(&self.path, &json).is_ok()
            }
        } else {
            let _ = fs::remove_file(&tmp);
            false
        };
        if ok {
            self.last_saved = Some(bounds);
            self.last_write_at = Instant::now();
        }
    }
}

fn load_window_bounds(path: &Path) -> Option<WindowBounds> {
    let raw = fs::read_to_string(path).ok()?;
    let bounds: WindowBounds = serde_json::from_str(&raw).ok()?;
    bounds.is_valid_size().then_some(bounds)
}

fn position_within_monitors(win: &tauri::WebviewWindow, x: i32, y: i32, width: u32) -> bool {
    let Ok(monitors) = win.available_monitors() else {
        return false;
    };
    let w = width.min(i32::MAX as u32) as i32;
    monitors.iter().any(|m| {
        let area = m.work_area();
        let left = area.position.x;
        let top = area.position.y;
        let right = left.saturating_add(area.size.width as i32);
        let bottom = top.saturating_add(area.size.height as i32);
        // Allow small negative offset on Windows for DWM invisible frame border
        let min_x = left.saturating_sub(32);
        let max_x = right.saturating_sub(80);
        let min_y = top.saturating_sub(16);
        let max_y = bottom.saturating_sub(60);
        x >= min_x
            && x <= max_x
            && x.saturating_add(w) >= left.saturating_add(80)
            && y >= min_y
            && y <= max_y
    })
}

fn capture_window_bounds(window: &tauri::Window) -> Option<WindowBounds> {
    if window.is_minimized().unwrap_or(false) {
        return None;
    }
    let size = window.inner_size().ok()?;
    let pos = window.outer_position().ok()?;
    let bounds = WindowBounds {
        width: size.width,
        height: size.height,
        x: pos.x,
        y: pos.y,
    };
    bounds.is_valid().then_some(bounds)
}

fn try_wake_existing_instance(lock_file: &Path, start_in_background: bool) -> bool {
    let Ok(content) = fs::read_to_string(lock_file) else {
        return false;
    };
    let Some((port_str, token)) = content.trim().split_once(':') else {
        return false;
    };
    let Ok(port) = port_str.parse::<u16>() else {
        return false;
    };
    if token.len() < 16 {
        return false;
    }
    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    let Ok(mut stream) = TcpStream::connect_timeout(&addr, Duration::from_millis(400)) else {
        return false;
    };
    let _ = stream.set_read_timeout(Some(Duration::from_millis(400)));
    let _ = stream.set_write_timeout(Some(Duration::from_millis(400)));
    let req = if start_in_background {
        format!("{SINGLE_INSTANCE_PING}{token}")
    } else {
        format!("{SINGLE_INSTANCE_SHOW}{token}")
    };
    if stream.write_all(req.as_bytes()).is_ok() {
        let mut buf = [0u8; 96];
        if let Ok(n) = stream.read(&mut buf) {
            let expected = format!("{SINGLE_INSTANCE_ACK}{token}");
            if &buf[..n] == expected.as_bytes() {
                return true;
            }
        }
    }
    false
}

fn show_main_window(app: &AppHandle) {
    #[cfg(target_os = "macos")]
    let _ = app.set_activation_policy(tauri::ActivationPolicy::Regular);
    if let Some(win) = app.get_webview_window("main") {
        let _ = win.show();
        let _ = win.unminimize();
        let _ = win.set_focus();
    }
    let _ = app.emit("window-visibility", true);
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let start_in_background = std::env::args().any(|a| a == "--background");
    let paths = detect_runtime_paths(None);
    let _ = fs::create_dir_all(&paths.app_dir);
    let lock_file = paths.app_dir.join(".instance.lock");
    let window_state_path = paths.app_dir.join(WINDOW_STATE_FILE);
    let initial_window_bounds = load_window_bounds(&window_state_path);
    let window_tracker = Arc::new(Mutex::new(WindowStateTracker::new(
        window_state_path,
        initial_window_bounds,
    )));

    if try_wake_existing_instance(&lock_file, start_in_background) {
        return;
    }

    let instance_token = Uuid::new_v4().simple().to_string();
    let instance_listener = TcpListener::bind("127.0.0.1:0").ok().and_then(|listener| {
        let port = listener.local_addr().ok()?.port();
        let _ = fs::write(&lock_file, format!("{port}:{instance_token}"));
        Some((listener, instance_token))
    });

    let service = SyncEngineService::new(paths);
    let _ = service.recover_incomplete_imports();

    if start_in_background {
        service.log("info", "以开机自启动模式静默启动，后台常驻同步已激活");
    }

    let shared_app_handle: Arc<Mutex<Option<AppHandle>>> = Arc::new(Mutex::new(None));

    // Background sync watcher loop:
    // - Polls PixCake process state every 3s so exit triggers immediate outbox/inbox sync
    // - Runs periodic sync check every `poll_interval_secs`
    let bg_service = service.clone();
    let bg_handle_slot = shared_app_handle.clone();
    std::thread::spawn(move || {
        let mut last_poll = Instant::now() - Duration::from_secs(3600);
        loop {
            std::thread::sleep(Duration::from_secs(3));
            let (_now_running, state_flipped, just_exited) = bg_service.poll_pixcake_running();

            if state_flipped {
                if let Some(handle) = bg_handle_slot
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .as_ref()
                {
                    let _ = handle.emit("state-changed", "process");
                    if !just_exited {
                        if let Ok(snap) = bg_service.get_status_snapshot() {
                            refresh_tray_status(handle, &snap);
                        }
                    }
                }
            }

            let interval = bg_service
                .load_local_config_cached()
                .map(|c| c.poll_interval_secs.max(5))
                .unwrap_or(20);

            if just_exited || last_poll.elapsed() >= Duration::from_secs(interval) {
                last_poll = Instant::now();
                let trigger = if just_exited {
                    SyncTrigger::PixCakeExited
                } else {
                    SyncTrigger::Periodic
                };
                match bg_service.run_sync_cycle_with_trigger(trigger) {
                    Ok(snapshot) => {
                        if let Some(handle) = bg_handle_slot
                            .lock()
                            .unwrap_or_else(|e| e.into_inner())
                            .as_ref()
                        {
                            refresh_tray_status(handle, &snapshot);
                            let _ = handle.emit("state-changed", "sync_cycle");
                        }
                    }
                    Err(err) => {
                        bg_service.log("error", format!("后台同步异常：{err}"));
                    }
                }
            }
        }
    });

    let close_service = service.clone();
    let setup_handle_slot = shared_app_handle.clone();
    let event_window_tracker = window_tracker.clone();
    let exit_window_tracker = window_tracker.clone();
    let app = tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_notification::init())
        .manage(AppState {
            service: service.clone(),
        })
        .setup(move |app| {
            *setup_handle_slot.lock().unwrap_or_else(|e| e.into_inner()) = Some(app.handle().clone());

            // Forward backend sync progress events to the COUI frontend
            let progress_handle = app.handle().clone();
            service.set_progress_listener(move |ev| {
                let _ = progress_handle.emit("sync-progress", &ev);
            });

            // Forward backend notifications to OS native notification center
            let notify_handle = app.handle().clone();
            service.set_notification_listener(move |title, body| {
                let _ = notify_handle
                    .notification()
                    .builder()
                    .title(title)
                    .body(body)
                    .show();
            });

            // Wake main window when a duplicate instance is launched with matching auth token
            if let Some((listener, expected_token)) = instance_listener {
                let wake_handle = app.handle().clone();
                std::thread::spawn(move || {
                    let expected_show = format!("{SINGLE_INSTANCE_SHOW}{expected_token}");
                    let expected_ping = format!("{SINGLE_INSTANCE_PING}{expected_token}");
                    let ack = format!("{SINGLE_INSTANCE_ACK}{expected_token}");
                    for stream in listener.incoming().flatten() {
                        let mut s = stream;
                        let _ = s.set_read_timeout(Some(Duration::from_millis(300)));
                        let mut buf = [0u8; 96];
                        if let Ok(n) = s.read(&mut buf) {
                            let req = &buf[..n];
                            if req == expected_show.as_bytes() {
                                let _ = s.write_all(ack.as_bytes());
                                show_main_window(&wake_handle);
                            } else if req == expected_ping.as_bytes() {
                                let _ = s.write_all(ack.as_bytes());
                            }
                        }
                    }
                });
            }

            // On macOS, install standard App + Edit menus so Cmd+C/V/X/A/Z and Cmd+Q work natively in WKWebView.
            #[cfg(target_os = "macos")]
            {
                let app_sub = Submenu::with_items(
                    app,
                    "PixCake Sync",
                    true,
                    &[
                        &PredefinedMenuItem::about(app, None, None)?,
                        &PredefinedMenuItem::separator(app)?,
                        &PredefinedMenuItem::hide(app, None)?,
                        &PredefinedMenuItem::hide_others(app, None)?,
                        &PredefinedMenuItem::show_all(app, None)?,
                        &PredefinedMenuItem::separator(app)?,
                        &PredefinedMenuItem::quit(app, None)?,
                    ],
                )?;
                let edit_sub = Submenu::with_items(
                    app,
                    "编辑",
                    true,
                    &[
                        &PredefinedMenuItem::undo(app, None)?,
                        &PredefinedMenuItem::redo(app, None)?,
                        &PredefinedMenuItem::separator(app)?,
                        &PredefinedMenuItem::cut(app, None)?,
                        &PredefinedMenuItem::copy(app, None)?,
                        &PredefinedMenuItem::paste(app, None)?,
                        &PredefinedMenuItem::select_all(app, None)?,
                    ],
                )?;
                let win_sub = Submenu::with_items(
                    app,
                    "窗口",
                    true,
                    &[
                        &PredefinedMenuItem::minimize(app, None)?,
                        &PredefinedMenuItem::close_window(app, None)?,
                    ],
                )?;
                let app_menu = Menu::with_items(app, &[&app_sub, &edit_sub, &win_sub])?;
                let _ = app.set_menu(app_menu);
            }

            // Restore saved window bounds when valid and visible on a currently attached monitor
            if let Some(saved) = initial_window_bounds {
                if let Some(win) = app.get_webview_window("main") {
                    let _ = win.set_size(Size::Physical(PhysicalSize::new(
                        saved.width,
                        saved.height,
                    )));
                    if saved.is_valid()
                        && position_within_monitors(&win, saved.x, saved.y, saved.width)
                    {
                        let _ = win.set_position(Position::Physical(PhysicalPosition::new(
                            saved.x, saved.y,
                        )));
                    }
                }
            }

            // If launched at login with --background, stay silently in the menu bar / system tray
            if start_in_background {
                #[cfg(target_os = "macos")]
                let _ = app.set_activation_policy(tauri::ActivationPolicy::Accessory);
                if let Some(win) = app.get_webview_window("main") {
                    let _ = win.hide();
                }
                let _ = app.handle().emit("window-visibility", false);
            }

            let initial_paused = load_local_config(&service.paths)
                .map(|c| c.auto_sync_paused)
                .unwrap_or(false);
            let status_i = MenuItem::with_id(
                app,
                "status_summary",
                if initial_paused {
                    "状态：已暂停"
                } else {
                    "状态：正在检测…"
                },
                false,
                None::<&str>,
            )?;
            let sep_top = PredefinedMenuItem::separator(app)?;
            let show_i = MenuItem::with_id(app, "show", "打开 PixCake Sync", true, None::<&str>)?;
            let sync_i = MenuItem::with_id(app, "sync_now", "立即扫描同步", true, None::<&str>)?;
            let pause_i = MenuItem::with_id(
                app,
                "toggle_pause",
                if initial_paused {
                    "恢复后台自动同步"
                } else {
                    "暂停后台自动同步"
                },
                true,
                None::<&str>,
            )?;
            let sep_bottom = PredefinedMenuItem::separator(app)?;
            let quit_i = MenuItem::with_id(app, "quit", "退出 PixCake Sync", true, None::<&str>)?;
            let menu = Menu::with_items(
                app,
                &[
                    &status_i,
                    &sep_top,
                    &show_i,
                    &sync_i,
                    &pause_i,
                    &sep_bottom,
                    &quit_i,
                ],
            )?;

            app.manage(TrayController {
                status_item: status_i,
                pause_item: pause_i,
                last_rendered: Mutex::new(None),
                refresh_inflight: AtomicBool::new(false),
                refresh_pending: AtomicBool::new(false),
            });

            let tray_service = service.clone();
            let mut tray_builder = TrayIconBuilder::with_id(MAIN_TRAY_ID)
                .menu(&menu)
                .tooltip("PixCake Sync — 双系统后台同步")
                .on_menu_event(move |app, event| match event.id.as_ref() {
                    "show" => {
                        show_main_window(app);
                    }
                    "sync_now" => {
                        let svc = tray_service.clone();
                        let emit_handle = app.clone();
                        std::thread::spawn(move || {
                            if let Ok(snap) = svc.run_sync_cycle_with_trigger(SyncTrigger::Manual) {
                                refresh_tray_status(&emit_handle, &snap);
                            }
                            let _ = emit_handle.emit("state-changed", "tray_sync");
                        });
                    }
                    "toggle_pause" => {
                        if let Ok(mut cfg) = load_local_config(&tray_service.paths) {
                            cfg.auto_sync_paused = !cfg.auto_sync_paused;
                            let _ = save_local_config(&tray_service.paths, &cfg);
                            tray_service.log(
                                "info",
                                if cfg.auto_sync_paused {
                                    "已从托盘暂停后台自动同步"
                                } else {
                                    "已从托盘恢复后台自动同步"
                                },
                            );
                            let _ = app.emit("state-changed", "tray_pause");
                            spawn_tray_refresh(app.clone(), tray_service.clone());
                        }
                    }
                    "quit" => {
                        app.exit(0);
                    }
                    _ => {}
                });

            #[cfg(target_os = "macos")]
            {
                tray_builder = tray_builder
                    .show_menu_on_left_click(true)
                    .icon(tauri::include_image!("icons/tray-template.png"))
                    .icon_as_template(true);
            }
            #[cfg(not(target_os = "macos"))]
            {
                tray_builder = tray_builder.on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click {
                        button: MouseButton::Left,
                        button_state: MouseButtonState::Up,
                        ..
                    } = event
                    {
                        show_main_window(tray.app_handle());
                    }
                });
                if let Some(icon) = app.default_window_icon().cloned() {
                    tray_builder = tray_builder.icon(icon);
                }
            }
            tray_builder.build(app)?;
            spawn_tray_refresh(app.handle().clone(), service.clone());
            Ok(())
        })
        .on_window_event(move |window, event| {
            if window.label() != "main" {
                return;
            }
            match event {
                WindowEvent::Resized(size) => {
                    if size.width == 0 || size.height == 0 || window.is_minimized().unwrap_or(false)
                    {
                        return;
                    }
                    if let Ok(pos) = window.outer_position() {
                        let bounds = WindowBounds {
                            width: size.width,
                            height: size.height,
                            x: pos.x,
                            y: pos.y,
                        };
                        event_window_tracker
                            .lock()
                            .unwrap_or_else(|e| e.into_inner())
                            .record(bounds, false);
                    }
                }
                WindowEvent::Moved(pos) => {
                    if pos.x <= -16000 || pos.y <= -16000 || window.is_minimized().unwrap_or(false)
                    {
                        return;
                    }
                    if let Ok(size) = window.inner_size() {
                        let bounds = WindowBounds {
                            width: size.width,
                            height: size.height,
                            x: pos.x,
                            y: pos.y,
                        };
                        event_window_tracker
                            .lock()
                            .unwrap_or_else(|e| e.into_inner())
                            .record(bounds, false);
                    }
                }
                WindowEvent::CloseRequested { api, .. } => {
                    {
                        let mut tracker = event_window_tracker
                            .lock()
                            .unwrap_or_else(|e| e.into_inner());
                        if let Some(bounds) = capture_window_bounds(window) {
                            tracker.record(bounds, true);
                        } else {
                            tracker.flush();
                        }
                    }
                    let keep_in_tray = load_local_config(&close_service.paths)
                        .map(|c| c.close_to_tray)
                        .unwrap_or(true);
                    if keep_in_tray {
                        let _ = window.hide();
                        let _ = window.app_handle().emit("window-visibility", false);
                        api.prevent_close();
                    }
                }
                _ => {}
            }
        })
        .invoke_handler(tauri::generate_handler![
            commands::get_status,
            commands::get_configs,
            commands::save_configs,
            commands::set_autostart,
            commands::trigger_sync_now,
            commands::set_auto_sync_paused,
            commands::set_project_auto_sync,
            commands::batch_set_project_auto_sync,
            commands::batch_push_projects,
            commands::batch_pull_projects,
            commands::push_project,
            commands::pull_project,
            commands::resolve_conflict,
            commands::rollback_backup,
            commands::prune_backups,
            commands::clear_logs,
            commands::open_log_folder,
            commands::check_mappings,
            commands::auto_detect_mappings,
            commands::list_mounted_volumes,
            commands::hide_main_window,
            commands::pick_folder,
            commands::get_project_detail,
            commands::restore_project_revision,
            commands::load_project_cover,
            commands::open_path_in_finder,
            commands::load_system_cjk_font,
        ])
        .build(tauri::generate_context!())
        .expect("PixCake Sync 客户端初始化失败");

    let exit_lock_file = lock_file.clone();
    app.run(move |app_handle, event| {
        if let RunEvent::Exit = event {
            exit_window_tracker
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .flush();
            let _ = fs::remove_file(&exit_lock_file);
        }
        #[cfg(target_os = "macos")]
        if let RunEvent::Reopen {
            has_visible_windows,
            ..
        } = event
        {
            if !has_visible_windows {
                show_main_window(app_handle);
            }
        }
        #[cfg(not(target_os = "macos"))]
        {
            let _ = app_handle;
        }
    });
}
