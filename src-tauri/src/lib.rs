mod autostart;
mod commands;

use commands::AppState;
use pixcake_core::config::{detect_runtime_paths, load_local_config, save_local_config};
use pixcake_core::daemon::SyncEngineService;
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::time::{Duration, Instant};
use tauri::menu::{Menu, MenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{Emitter, Manager, RunEvent, WindowEvent};
use tauri_plugin_notification::NotificationExt;

const SINGLE_INSTANCE_ADDR: &str = "127.0.0.1:47391";
const SINGLE_INSTANCE_HELLO: &[u8] = b"PIXCAKE_SYNC_SHOW_V1";
const SINGLE_INSTANCE_ACK: &[u8] = b"PIXCAKE_SYNC_OK_V1";

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let start_in_background = std::env::args().any(|a| a == "--background");
    let instance_listener = match TcpListener::bind(SINGLE_INSTANCE_ADDR) {
        Ok(l) => Some(l),
        Err(_) => {
            if let Ok(mut stream) = TcpStream::connect_timeout(
                &SINGLE_INSTANCE_ADDR.parse().unwrap(),
                Duration::from_millis(400),
            ) {
                let _ = stream.set_read_timeout(Some(Duration::from_millis(400)));
                let _ = stream.set_write_timeout(Some(Duration::from_millis(400)));
                let msg = if start_in_background {
                    b"PIXCAKE_SYNC_PING_V1".as_slice()
                } else {
                    SINGLE_INSTANCE_HELLO
                };
                if stream.write_all(msg).is_ok() {
                    let mut buf = [0u8; 32];
                    if let Ok(n) = stream.read(&mut buf) {
                        if &buf[..n] == SINGLE_INSTANCE_ACK {
                            return;
                        }
                    }
                }
            }
            None
        }
    };
    let paths = detect_runtime_paths(None);
    let service = SyncEngineService::new(paths);

    if start_in_background {
        service.log("info", "以开机自启动模式静默启动，后台常驻同步已激活");
    }

    // Background sync watcher loop:
    // - Polls PixCake process state every 3s so exit triggers immediate outbox/inbox sync
    // - Runs periodic sync check every `poll_interval_secs`
    let bg_service = service.clone();
    std::thread::spawn(move || {
        let mut last_poll = Instant::now() - Duration::from_secs(3600);
        let mut was_running = pixcake_core::process::is_pixcake_running();
        loop {
            std::thread::sleep(Duration::from_secs(3));
            let now_running = pixcake_core::process::is_pixcake_running();
            let just_exited = was_running && !now_running;
            was_running = now_running;

            let interval = load_local_config(&bg_service.paths)
                .map(|c| c.poll_interval_secs.max(5))
                .unwrap_or(20);

            if just_exited || last_poll.elapsed() >= Duration::from_secs(interval) {
                last_poll = Instant::now();
                if let Err(err) = bg_service.run_sync_cycle(false) {
                    bg_service.log("error", format!("后台同步异常：{err}"));
                }
            }
        }
    });

    let close_service = service.clone();
    let app = tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_notification::init())
        .manage(AppState {
            service: service.clone(),
        })
        .setup(move |app| {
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

            // Wake main window when a duplicate instance is launched
            if let Some(listener) = instance_listener {
                let wake_handle = app.handle().clone();
                std::thread::spawn(move || {
                    for stream in listener.incoming().flatten() {
                        let mut s = stream;
                        let _ = s.set_read_timeout(Some(Duration::from_millis(300)));
                        let mut buf = [0u8; 32];
                        if let Ok(n) = s.read(&mut buf) {
                            let req = &buf[..n];
                            if req == SINGLE_INSTANCE_HELLO {
                                let _ = s.write_all(SINGLE_INSTANCE_ACK);
                                if let Some(win) = wake_handle.get_webview_window("main") {
                                    let _ = win.show();
                                    let _ = win.unminimize();
                                    let _ = win.set_focus();
                                }
                            } else if req == b"PIXCAKE_SYNC_PING_V1" {
                                let _ = s.write_all(SINGLE_INSTANCE_ACK);
                            }
                        }
                    }
                });
            }

            // If launched at login with --background, stay silently in the menu bar / system tray
            if start_in_background {
                if let Some(win) = app.get_webview_window("main") {
                    let _ = win.hide();
                }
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
                        if let Some(win) = app.get_webview_window("main") {
                            let _ = win.show();
                            let _ = win.unminimize();
                            let _ = win.set_focus();
                        }
                    }
                    "sync_now" => {
                        let svc = tray_service.clone();
                        std::thread::spawn(move || {
                            let _ = svc.run_sync_cycle(true);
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
                        }
                    }
                    "quit" => {
                        app.exit(0);
                    }
                    _ => {}
                })
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click {
                        button: MouseButton::Left,
                        button_state: MouseButtonState::Up,
                        ..
                    } = event
                    {
                        let app = tray.app_handle();
                        if let Some(win) = app.get_webview_window("main") {
                            let _ = win.show();
                            let _ = win.unminimize();
                            let _ = win.set_focus();
                        }
                    }
                });

            if let Some(icon) = app.default_window_icon().cloned() {
                tray_builder = tray_builder.icon(icon);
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
            commands::pick_folder,
            commands::get_project_detail,
            commands::restore_project_revision,
            commands::load_project_cover,
            commands::open_path_in_finder,
            commands::load_system_cjk_font,
        ])
        .build(tauri::generate_context!())
        .expect("PixCake Sync 客户端初始化失败");

    app.run(|app_handle, event| {
        #[cfg(target_os = "macos")]
        if let RunEvent::Reopen {
            has_visible_windows,
            ..
        } = event
        {
            if !has_visible_windows {
                if let Some(win) = app_handle.get_webview_window("main") {
                    let _ = win.show();
                    let _ = win.set_focus();
                }
            }
        }
        #[cfg(not(target_os = "macos"))]
        {
            let _ = (app_handle, event);
        }
    });
}
