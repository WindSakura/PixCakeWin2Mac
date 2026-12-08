mod autostart;
mod commands;

use commands::AppState;
use pixcake_core::config::{detect_runtime_paths, load_local_config, save_local_config};
use pixcake_core::daemon::SyncEngineService;
use std::fs;
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tauri::menu::{Menu, MenuItem};
#[cfg(target_os = "macos")]
use tauri::menu::{PredefinedMenuItem, Submenu};
#[cfg(not(target_os = "macos"))]
use tauri::tray::{MouseButton, MouseButtonState, TrayIconEvent};
use tauri::tray::TrayIconBuilder;
use tauri::{AppHandle, Emitter, Manager, RunEvent, WindowEvent};
use tauri_plugin_notification::NotificationExt;
use uuid::Uuid;

const SINGLE_INSTANCE_SHOW: &str = "PIXCAKE_SYNC_SHOW_V2:";
const SINGLE_INSTANCE_PING: &str = "PIXCAKE_SYNC_PING_V2:";
const SINGLE_INSTANCE_ACK: &str = "PIXCAKE_SYNC_OK_V2:";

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
        let mut was_running = pixcake_core::process::is_pixcake_running();
        loop {
            std::thread::sleep(Duration::from_secs(3));
            let now_running = pixcake_core::process::is_pixcake_running();
            let state_flipped = now_running != was_running;
            let just_exited = was_running && !now_running;
            was_running = now_running;

            if state_flipped {
                if let Some(ref handle) = *bg_handle_slot.lock().unwrap_or_else(|e| e.into_inner()) {
                    let _ = handle.emit("state-changed", "process");
                }
            }

            let interval = load_local_config(&bg_service.paths)
                .map(|c| c.poll_interval_secs.max(5))
                .unwrap_or(20);

            if just_exited || last_poll.elapsed() >= Duration::from_secs(interval) {
                last_poll = Instant::now();
                match bg_service.run_sync_cycle(false) {
                    Ok(_) => {
                        if let Some(ref handle) = *bg_handle_slot.lock().unwrap_or_else(|e| e.into_inner()) {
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

            // If launched at login with --background, stay silently in the menu bar / system tray
            if start_in_background {
                #[cfg(target_os = "macos")]
                let _ = app.set_activation_policy(tauri::ActivationPolicy::Accessory);
                if let Some(win) = app.get_webview_window("main") {
                    let _ = win.hide();
                }
                let _ = app.handle().emit("window-visibility", false);
            }

            let show_i = MenuItem::with_id(app, "show", "打开 PixCake Sync", true, None::<&str>)?;
            let sync_i = MenuItem::with_id(app, "sync_now", "立即扫描同步", true, None::<&str>)?;
            let pause_i = MenuItem::with_id(app, "toggle_pause", "暂停 / 恢复后台同步", true, None::<&str>)?;
            let quit_i = MenuItem::with_id(app, "quit", "退出 PixCake Sync", true, None::<&str>)?;
            let menu = Menu::with_items(app, &[&show_i, &sync_i, &pause_i, &quit_i])?;

            let tray_service = service.clone();
            let mut tray_builder = TrayIconBuilder::new()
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
                            let _ = svc.run_sync_cycle(true);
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
            Ok(())
        })
        .on_window_event(move |window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                let keep_in_tray = load_local_config(&close_service.paths)
                    .map(|c| c.close_to_tray)
                    .unwrap_or(true);
                if keep_in_tray {
                    let _ = window.hide();
                    let _ = window.app_handle().emit("window-visibility", false);
                    api.prevent_close();
                }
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
