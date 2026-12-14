use pixcake_core::config::{
    acquire_hub_lock, atomic_write_json, detect_runtime_paths, load_hub_config, mutate_hub_config,
    save_hub_config, save_local_config, HubConfig, LocalConfig, PathMappingRule,
    ProjectSelectionMode, SyncPolicy,
};
use pixcake_core::daemon::{SyncEngineService, SyncProgressEvent, SyncTrigger};
use pixcake_core::db::{compute_project_fingerprint, list_local_projects};
use pixcake_core::hub::{
    heal_synced_markers, inspect_project_detail, load_local_sync_state, pull_project_from_hub,
    push_project_to_hub, resolve_conflict, restore_project_revision,
    restore_project_revision_and_sync_state, rollback_backup_and_sync_state, scan_projects,
    ConflictResolution, SyncStatus,
};
use pixcake_core::paths::{
    detect_unmapped_prefixes, extract_drive_or_volume_prefix, extract_unmapped_prefixes_from_error,
    is_mac_abs_path, is_prefix_mapped, is_windows_abs_path, is_windows_unc_path,
    normalize_windows_path, parent_dir_string, translate_path, TargetOs,
};
use pixcake_core::snapshot::{
    export_snapshot, import_snapshot, recover_incomplete_journals, rollback_import,
    verify_snapshot, ImportJournalState, ImportOptions,
};
use rusqlite::Connection;
use std::fs;
use std::path::{Path, PathBuf};
use tempfile::TempDir;

fn create_user_base(path: &Path, with_is_unify: bool) {
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    let conn = Connection::open(path).unwrap();
    let extra = if with_is_unify {
        ", isUnify int default 0"
    } else {
        ""
    };
    conn.execute_batch(&format!(
        "CREATE TABLE project (
            id int, userId int, name char, projectIcon char, type int, path TEXT,
            update_time TIMESTAMP, created_time TIMESTAMP, temporaryStoragePath char,
            visit_time TIMESTAMP default null, disable boolean, appVersion char default null,
            lastSelectImagePath char, cloudProjectType int default -1,
            thumbnailCount int default 0, editedCount int default -1, extraBlob BLOB{extra},
            constraint un_id unique(id)
        );
        CREATE TABLE recycle_bin_project (id int, name char);"
    ))
    .unwrap();
}

fn create_project_db(
    path: &Path,
    pid: i64,
    uid: i64,
    ori: &str,
    preset: &str,
    palette: &str,
    star: i64,
) {
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    let conn = Connection::open(path).unwrap();
    conn.execute_batch(
        "CREATE TABLE thumbnail (
            id INTEGER PRIMARY KEY, projectId INTEGER, userId INTEGER,
            originalImagePath TEXT, extendId TEXT, importParentPath TEXT,
            thumbnailImagePath TEXT, smallOriginPath TEXT, starLevel INTEGER DEFAULT 0,
            currentOptRecordId INTEGER DEFAULT 1, lastOptRecordId INTEGER DEFAULT 1,
            update_time INTEGER DEFAULT 1000, oriFileFastMD5 TEXT DEFAULT 'abc',
            uuidKey TEXT
        );
        CREATE TABLE thumb_opt_record (
            id INTEGER PRIMARY KEY, uuid TEXT, thumbnailId INTEGER,
            presetJsonPath TEXT, paletteJsonPath TEXT, created_time INTEGER, optJson TEXT
        );
        CREATE TABLE thumb_opt_record_bak (
            id INTEGER PRIMARY KEY, thumbnailId INTEGER, presetJsonPath TEXT, paletteJsonPath TEXT
        );
        CREATE TABLE presets_config_detail (
            id INTEGER PRIMARY KEY, projectId INTEGER, thumbId INTEGER,
            beautifyCfg TEXT, paletteCfg TEXT, update_time INTEGER
        );
        CREATE TABLE fr_cluster2thumb (
            id INTEGER PRIMARY KEY, thumb_id INTEGER, project_id TEXT, icon TEXT
        );",
    )
    .unwrap();
    let parent = ori.rsplit_once('/').map(|(p, _)| p).unwrap_or("");
    conn.execute(
        "INSERT INTO thumbnail (id, projectId, userId, originalImagePath, extendId, importParentPath, starLevel, uuidKey)
         VALUES (1, ?1, ?2, ?3, ?4, ?5, ?6, ?7)",
        rusqlite::params![
            pid,
            uid,
            ori,
            format!("{ori}_{pid}"),
            parent,
            star,
            format!("{uid}_00000000000000000000000000000001")
        ],
    )
    .unwrap();
    conn.execute(
        "INSERT INTO thumb_opt_record (id, uuid, thumbnailId, presetJsonPath, paletteJsonPath, created_time, optJson)
         VALUES (1, 'u1', 1, ?1, ?2, 1000, '{\"labName\":\"saved\"}')",
        rusqlite::params![preset, palette],
    )
    .unwrap();
    conn.execute(
        "INSERT INTO presets_config_detail (id, projectId, thumbId, beautifyCfg, paletteCfg, update_time)
         VALUES (1, ?1, 1, '{\"a\":1}', '{\"b\":2}', 1000)",
        rusqlite::params![pid],
    )
    .unwrap();
}

#[test]
fn test_bidirectional_path_translation() {
    let rules = vec![
        PathMappingRule {
            id: "1".into(),
            label: "Photos".into(),
            windows_prefix: "V:/".into(),
            mac_prefix: "/Volumes/3T-1".into(),
        },
        PathMappingRule {
            id: "2".into(),
            label: "Specific".into(),
            windows_prefix: "V:/A7C2/Sub".into(),
            mac_prefix: "/Volumes/FastSSD/Sub".into(),
        },
    ];
    assert_eq!(
        translate_path("V:/A7C2/2026/a.jpg", TargetOs::MacOs, &rules).as_deref(),
        Some("/Volumes/3T-1/A7C2/2026/a.jpg")
    );
    // Longest prefix wins
    assert_eq!(
        translate_path("V:/A7C2/Sub/b.jpg", TargetOs::MacOs, &rules).as_deref(),
        Some("/Volumes/FastSSD/Sub/b.jpg")
    );
    // Reverse: macOS -> Windows
    assert_eq!(
        translate_path("/Volumes/3T-1/A7C2/2026/a.jpg", TargetOs::Windows, &rules).as_deref(),
        Some("V:/A7C2/2026/a.jpg")
    );
}

#[test]
fn test_hub_bidirectional_sync_conflict_and_rollback() {
    let tmp = TempDir::new().unwrap();
    let root = tmp.path();
    let photos = root.join("photos");
    fs::create_dir_all(photos.join("Shoot")).unwrap();
    let photo_file = photos.join("Shoot/IMG_1.JPG");
    fs::write(&photo_file, b"jpeg-bytes").unwrap();

    let hub_dir = root.join("SyncHub");
    let dev_a_app = root.join("portable_a");
    let dev_b_app = root.join("portable_b");
    let data_a = root.join("pixcake_a");
    let data_b = root.join("pixcake_b");

    let uid = 8149099i64;
    let account = "user_8149099";
    let pid = 470888111i64;

    // Setup device A with one project
    let idx_a = data_a.join(format!("db/{account}/db/personal/user-base.db"));
    create_user_base(&idx_a, true);
    let ws_a = data_a.join(format!("project/{account}/{pid}"));
    let preset_a = ws_a.join("thumbnail_cache/thumbnail_1_00000000000000000000000000000001/opt_record/preset/p1");
    let palette_a = ws_a.join("thumbnail_cache/thumbnail_1_00000000000000000000000000000001/opt_record/palette/c1");
    let cover_a = ws_a.join("albumnThumbnail/cover.jpg");
    fs::create_dir_all(preset_a.parent().unwrap()).unwrap();
    fs::create_dir_all(palette_a.parent().unwrap()).unwrap();
    fs::create_dir_all(cover_a.parent().unwrap()).unwrap();
    fs::write(&preset_a, b"{\"v\":1}").unwrap();
    fs::write(&palette_a, b"{\"v\":1}").unwrap();
    fs::write(&cover_a, b"cover").unwrap();

    let ori_str = photo_file.to_string_lossy().replace('\\', "/");
    {
        let conn = Connection::open(&idx_a).unwrap();
        conn.execute(
            "INSERT INTO project (id, userId, name, projectIcon, type, path, update_time, created_time, visit_time, disable, appVersion, lastSelectImagePath, cloudProjectType, thumbnailCount, editedCount, extraBlob, isUnify)
             VALUES (?1, ?2, 'BidirectionalTest', ?3, 1, ?4, 1000, 1000, 1000, 0, '10.1.0-343', ?4, -1, 1, 1, ?5, 0)",
            rusqlite::params![
                pid,
                uid,
                format!("project/{account}/{pid}/albumnThumbnail/cover.jpg"),
                ori_str,
                vec![1u8, 2u8, 3u8, 255u8]
            ],
        )
        .unwrap();
    }
    create_project_db(
        &data_a.join(format!("db/{account}/project_{pid}/project.db")),
        pid,
        uid,
        &ori_str,
        &preset_a.to_string_lossy().replace('\\', "/"),
        &palette_a.to_string_lossy().replace('\\', "/"),
        5,
    );

    // Setup device B with an existing unrelated project (474214753)
    let idx_b = data_b.join(format!("db/{account}/db/personal/user-base.db"));
    create_user_base(&idx_b, false);
    {
        let conn = Connection::open(&idx_b).unwrap();
        conn.execute(
            "INSERT INTO project (id, userId, name, projectIcon, type, path, disable, cloudProjectType, thumbnailCount)
             VALUES (474214753, ?1, 'UntouchedB', '', 1, '/tmp/x.jpg', 0, -1, 1)",
            rusqlite::params![uid],
        )
        .unwrap();
    }

    let paths_a = detect_runtime_paths(Some(&dev_a_app));
    let paths_b = detect_runtime_paths(Some(&dev_b_app));
    assert!(paths_a.portable);

    let cfg_a = LocalConfig {
        device_id: "dev-a".into(),
        device_name: "DevA".into(),
        pixcake_data_dir: data_a.to_string_lossy().into_owned(),
        sync_hub_dir: hub_dir.to_string_lossy().into_owned(),
        ..LocalConfig::default()
    };
    let cfg_b = LocalConfig {
        device_id: "dev-b".into(),
        device_name: "DevB".into(),
        pixcake_data_dir: data_b.to_string_lossy().into_owned(),
        sync_hub_dir: hub_dir.to_string_lossy().into_owned(),
        ..LocalConfig::default()
    };

    let mut hub_cfg = HubConfig::default();
    hub_cfg.selection_mode = ProjectSelectionMode::AllLocal;
    save_hub_config(&hub_dir, &hub_cfg).unwrap();

    // 1. Device A pushes project -> Device B sees RemoteOnly -> pulls it
    let head1 = push_project_to_hub(&paths_a, &cfg_a, &hub_cfg, account, pid, false).unwrap();
    let views_b = scan_projects(&cfg_b, &hub_cfg, &load_local_sync_state(&paths_b), false).unwrap();
    let view_b = views_b.iter().find(|v| v.project_id == pid).unwrap();
    assert_eq!(view_b.status, SyncStatus::RemoteOnly);

    let pull1 = pull_project_from_hub(&paths_b, &cfg_b, &hub_cfg, account, pid, false, false, true).unwrap();
    assert!(pull1.applied);

    // Both devices should now report Synced
    let views_b2 = scan_projects(&cfg_b, &hub_cfg, &load_local_sync_state(&paths_b), false).unwrap();
    assert_eq!(
        views_b2.iter().find(|v| v.project_id == pid).unwrap().status,
        SyncStatus::Synced
    );

    // 2. Edit ONLY on device B -> push -> device A sees RemoteAhead -> fast-forward pulls!
    {
        let conn = Connection::open(data_b.join(format!("db/{account}/project_{pid}/project.db"))).unwrap();
        conn.execute("UPDATE thumbnail SET starLevel=3, update_time=2000 WHERE id=1", []).unwrap();
    }
    let head2 = push_project_to_hub(&paths_b, &cfg_b, &hub_cfg, account, pid, false).unwrap();
    assert_eq!(head2.parent_rev.as_deref(), Some(head1.rev_id.as_str()));

    let views_a = scan_projects(&cfg_a, &hub_cfg, &load_local_sync_state(&paths_a), false).unwrap();
    assert_eq!(
        views_a.iter().find(|v| v.project_id == pid).unwrap().status,
        SyncStatus::RemoteAhead
    );

    let pull_a = pull_project_from_hub(&paths_a, &cfg_a, &hub_cfg, account, pid, false, false, true).unwrap();
    assert!(pull_a.applied);
    {
        let conn = Connection::open(data_a.join(format!("db/{account}/project_{pid}/project.db"))).unwrap();
        let star: i64 = conn.query_row("SELECT starLevel FROM thumbnail WHERE id=1", [], |r| r.get(0)).unwrap();
        assert_eq!(star, 3);
    }

    // 3. Test rollback of update restores previous starLevel=5 on device A!
    let jdir = pull_a.journal_dir.unwrap();
    let rb = rollback_import(&jdir, true).unwrap();
    assert_eq!(rb.status, "rolled_back");
    {
        let conn = Connection::open(data_a.join(format!("db/{account}/project_{pid}/project.db"))).unwrap();
        let star: i64 = conn.query_row("SELECT starLevel FROM thumbnail WHERE id=1", [], |r| r.get(0)).unwrap();
        assert_eq!(star, 5);
    }

    // 4. Create a TRUE CONFLICT: edit BOTH device A and device B
    {
        let conn = Connection::open(data_a.join(format!("db/{account}/project_{pid}/project.db"))).unwrap();
        conn.execute("UPDATE thumbnail SET starLevel=4, update_time=3000 WHERE id=1", []).unwrap();
    }
    {
        let conn = Connection::open(data_b.join(format!("db/{account}/project_{pid}/project.db"))).unwrap();
        conn.execute("UPDATE thumbnail SET starLevel=1, update_time=3500 WHERE id=1", []).unwrap();
    }
    push_project_to_hub(&paths_b, &cfg_b, &hub_cfg, account, pid, false).unwrap();

    let views_a_conflict = scan_projects(&cfg_a, &hub_cfg, &load_local_sync_state(&paths_a), false).unwrap();
    assert_eq!(
        views_a_conflict.iter().find(|v| v.project_id == pid).unwrap().status,
        SyncStatus::Conflict
    );
    // Non-forced push & pull MUST fail on conflict!
    assert!(push_project_to_hub(&paths_a, &cfg_a, &hub_cfg, account, pid, false).is_err());
    assert!(pull_project_from_hub(&paths_a, &cfg_a, &hub_cfg, account, pid, false, false, true).is_err());

    // Resolve conflict with UseRemote -> Device A gets starLevel=1
    resolve_conflict(
        &paths_a,
        &cfg_a,
        &hub_cfg,
        account,
        pid,
        ConflictResolution::UseRemote,
        true,
    )
    .unwrap();
    {
        let conn = Connection::open(data_a.join(format!("db/{account}/project_{pid}/project.db"))).unwrap();
        let star: i64 = conn.query_row("SELECT starLevel FROM thumbnail WHERE id=1", [], |r| r.get(0)).unwrap();
        assert_eq!(star, 1);
    }

    // Ensure unrelated project 474214753 on device B was NEVER touched
    let conn_b = Connection::open(&idx_b).unwrap();
    let untouched: String = conn_b
        .query_row("SELECT name FROM project WHERE id=474214753", [], |r| r.get(0))
        .unwrap();
    assert_eq!(untouched, "UntouchedB");
}

#[test]
fn test_real_windows_project_export_and_import_on_mac_backup_copy() {
    let Ok(win_env) = std::env::var("PIXCAKE_TEST_WIN_DATA") else {
        return;
    };
    let Ok(mac_env) = std::env::var("PIXCAKE_TEST_MAC_BACKUP") else {
        return;
    };
    let win_data = PathBuf::from(win_env);
    let mac_bak = PathBuf::from(mac_env);
    if !win_data.is_dir() || !mac_bak.is_dir() {
        return;
    }

    let tmp = TempDir::new().unwrap();
    let mac_copy = tmp.path().join("mac_copy");
    let snaps = tmp.path().join("snaps");
    // Copy mac_backup_initial into mac_copy
    fn copy_all(src: &Path, dst: &Path) {
        fs::create_dir_all(dst).unwrap();
        for e in fs::read_dir(src).unwrap() {
            let e = e.unwrap();
            let sp = e.path();
            let dp = dst.join(e.file_name());
            if sp.is_dir() {
                copy_all(&sp, &dp);
            } else {
                fs::copy(&sp, &dp).unwrap();
            }
        }
    }
    copy_all(&mac_bak, &mac_copy);

    let rules = vec![
        PathMappingRule {
            id: "d".into(),
            label: "D".into(),
            windows_prefix: "D:/".into(),
            mac_prefix: "/Volumes/WDX SN770".into(),
        },
        PathMappingRule {
            id: "v".into(),
            label: "V".into(),
            windows_prefix: "V:/".into(),
            mac_prefix: "/Volumes/3T-1".into(),
        },
    ];

    let exp = export_snapshot(
        &win_data,
        470357728,
        Some("user_8149099"),
        &snaps,
        false,
        &rules,
        None,
        Some(TargetOs::Windows),
    )
    .unwrap();
    assert_eq!(exp.missing_active, 0);
    assert_eq!(exp.workspace_assets_count, 46);

    let manifest = verify_snapshot(&exp.snapshot_dir).unwrap();
    assert_eq!(manifest.project_id, 470357728);

    let imp = import_snapshot(
        &exp.snapshot_dir,
        &mac_copy,
        &rules,
        &ImportOptions {
            apply: true,
            skip_process_check: true,
            ..Default::default()
        },
    )
    .unwrap();
    assert!(imp.applied);
    assert_eq!(imp.extend_id_updated, 68);
    assert_eq!(imp.import_parent_updated, 68);
}

#[test]
fn test_unmapped_drive_detection_and_error_parsing() {
    let rules = vec![PathMappingRule {
        id: "v".into(),
        label: "Photos".into(),
        windows_prefix: "V:/".into(),
        mac_prefix: "/Volumes/3T-1".into(),
    }];

    assert_eq!(
        extract_drive_or_volume_prefix("e:\\Photos\\01.jpg"),
        Some("E:/".to_string())
    );
    assert_eq!(
        extract_drive_or_volume_prefix("/Volumes/MySSD/Shoot/a.arw"),
        Some("/Volumes/MySSD".to_string())
    );

    let unmapped_for_mac = detect_unmapped_prefixes(
        &[
            "V:/Shoot/1.jpg".into(),
            "E:/Archive/2.jpg".into(),
            "z:\\RAW\\3.cr3".into(),
            "/Volumes/3T-1/local.jpg".into(),
        ],
        TargetOs::MacOs,
        &rules,
    );
    assert_eq!(unmapped_for_mac, vec!["E:/".to_string(), "Z:/".to_string()]);
    assert!(is_prefix_mapped("V:/", TargetOs::MacOs, &rules));
    assert!(!is_prefix_mapped("E:/", TargetOs::MacOs, &rules));

    let unmapped_for_win = detect_unmapped_prefixes(
        &[
            "/Volumes/3T-1/1.jpg".into(),
            "/Volumes/External4T/2.jpg".into(),
        ],
        TargetOs::Windows,
        &rules,
    );
    assert_eq!(unmapped_for_win, vec!["/Volumes/External4T".to_string()]);

    let err_msg = "无法执行导入：\n- 有 12 条原图引用未在本机找到（检测到未映射盘符/卷：E:/, Z:/，请添加路径映射规则）。";
    assert_eq!(
        extract_unmapped_prefixes_from_error(err_msg),
        vec!["E:/".to_string(), "Z:/".to_string()]
    );
}

#[test]
fn test_sync_engine_progress_listener_and_unmapped_status() {
    let tmp = TempDir::new().unwrap();
    let app_dir = tmp.path().join("app");
    let data_dir = tmp.path().join("pixcake_data");
    let hub_dir = tmp.path().join("hub");
    fs::create_dir_all(app_dir.join("portable")).unwrap();
    fs::create_dir_all(&hub_dir).unwrap();

    // Create one isolated local project so we can verify unmapped_prefixes propagates into status
    let idx_db = data_dir.join("db/user_1/db/personal/user-base.db");
    create_user_base(&idx_db, false);
    {
        let conn = Connection::open(&idx_db).unwrap();
        conn.execute(
            "INSERT INTO project (id, userId, name, type, path, update_time, created_time, disable, thumbnailCount, editedCount)
             VALUES (101, 1, 'Shoot E', 0, '', 1000, 1000, 0, 1, 0)",
            [],
        )
        .unwrap();
    }
    create_project_db(
        &data_dir.join("db/user_1/project_101/project.db"),
        101,
        1,
        "E:/Shoot/01.jpg",
        "",
        "",
        0,
    );

    let paths = detect_runtime_paths(Some(&app_dir));
    let local_cfg = LocalConfig {
        pixcake_data_dir: data_dir.to_string_lossy().into_owned(),
        sync_hub_dir: hub_dir.to_string_lossy().into_owned(),
        ..LocalConfig::default()
    };
    save_local_config(&paths, &local_cfg).unwrap();
    save_hub_config(&hub_dir, &HubConfig::default()).unwrap();

    let svc = SyncEngineService::new(paths);

    let events = std::sync::Arc::new(std::sync::Mutex::new(Vec::<SyncProgressEvent>::new()));
    let captured = events.clone();
    svc.set_progress_listener(move |ev| {
        captured.lock().unwrap().push(ev);
    });
    svc.emit_progress(SyncProgressEvent {
        active: true,
        operation: "batch_pull".into(),
        current: 1,
        total: 3,
        project_id: Some(101),
        project_name: "Shoot E".into(),
        phase: "pulling".into(),
    });
    assert_eq!(events.lock().unwrap().len(), 1);
    assert_eq!(events.lock().unwrap()[0].current, 1);

    let foreign_prefix = if TargetOs::current() == TargetOs::Windows {
        "/Volumes/DiskE"
    } else {
        "E:/"
    };
    svc.record_failure(
        "user_1",
        101,
        Some("rev-1"),
        &format!(
            "无法执行导入：\n- 有 5 条原图引用未在本机找到（检测到未映射盘符/卷：{foreign_prefix}，请添加路径映射规则）。"
        ),
    );
    let status = svc.get_status_snapshot().unwrap();
    assert_eq!(status.projects.len(), 1);
    assert_eq!(
        status.projects[0].unmapped_prefixes,
        vec![foreign_prefix.to_string()]
    );
    assert_eq!(status.unmapped_prefixes, vec![foreign_prefix.to_string()]);

    // Once E:/ <-> /Volumes/DiskE is mapped in HubConfig, it should disappear from unmapped_prefixes automatically
    let mut hub_with_rule = HubConfig::default();
    hub_with_rule.mappings.push(PathMappingRule {
        id: "e".into(),
        label: "Disk E".into(),
        windows_prefix: "E:/".into(),
        mac_prefix: "/Volumes/DiskE".into(),
    });
    save_hub_config(&hub_dir, &hub_with_rule).unwrap();
    let status_after = svc.get_status_snapshot().unwrap();
    assert!(status_after.unmapped_prefixes.is_empty());
    assert!(status_after.projects[0].unmapped_prefixes.is_empty());
    assert_eq!(status_after.mounts.len(), 1);
    assert_eq!(status_after.mounts[0].label, "Disk E");
}

#[test]
fn test_project_detail_cover_and_revision_restore() {
    let tmp = TempDir::new().unwrap();
    let root = tmp.path();
    let photo_dir = root.join("photos/ShootDetail");
    fs::create_dir_all(&photo_dir).unwrap();
    let photo_file = photo_dir.join("DSC001.JPG");
    fs::write(&photo_file, b"img-data").unwrap();

    let app_dir = root.join("app");
    let data_dir = root.join("data");
    let hub_dir = root.join("hub");
    fs::create_dir_all(app_dir.join("portable")).unwrap();
    fs::create_dir_all(&hub_dir).unwrap();

    let account = "user_99";
    let pid = 777001i64;
    let idx_db = data_dir.join(format!("db/{account}/db/personal/user-base.db"));
    create_user_base(&idx_db, false);
    let cover_file = data_dir.join(format!("project/{account}/{pid}/albumnThumbnail/cover.jpg"));
    fs::create_dir_all(cover_file.parent().unwrap()).unwrap();
    fs::write(&cover_file, b"\xff\xd8\xff\xd9").unwrap();

    let ori_str = photo_file.to_string_lossy().replace('\\', "/");
    {
        let conn = Connection::open(&idx_db).unwrap();
        conn.execute(
            "INSERT INTO project (id, userId, name, projectIcon, type, path, update_time, created_time, disable, cloudProjectType, thumbnailCount, editedCount)
             VALUES (?1, 99, 'DetailTest', ?2, 1, ?3, 1000, 1000, 0, -1, 1, 0)",
            rusqlite::params![
                pid,
                format!("project/{account}/{pid}/albumnThumbnail/cover.jpg"),
                ori_str
            ],
        )
        .unwrap();
    }
    let proj_db = data_dir.join(format!("db/{account}/project_{pid}/project.db"));
    create_project_db(&proj_db, pid, 99, &ori_str, "", "", 2);

    let paths = detect_runtime_paths(Some(&app_dir));
    let local_cfg = LocalConfig {
        pixcake_data_dir: data_dir.to_string_lossy().into_owned(),
        sync_hub_dir: hub_dir.to_string_lossy().into_owned(),
        ..LocalConfig::default()
    };
    let hub_cfg = HubConfig::default();
    save_local_config(&paths, &local_cfg).unwrap();
    save_hub_config(&hub_dir, &hub_cfg).unwrap();

    // Push rev 1 (star = 2)
    let head1 = push_project_to_hub(&paths, &local_cfg, &hub_cfg, account, pid, false).unwrap();

    // Edit local project (star = 5) and push rev 2
    {
        let conn = Connection::open(&proj_db).unwrap();
        conn.execute("UPDATE thumbnail SET starLevel = 5", []).unwrap();
    }
    let head2 = push_project_to_hub(&paths, &local_cfg, &hub_cfg, account, pid, false).unwrap();
    assert_ne!(head1.rev_id, head2.rev_id);

    // Inspect project detail: should see cover, local root path, and 2 history revisions
    let detail = inspect_project_detail(&local_cfg, &hub_cfg, account, pid).unwrap();
    assert!(detail.cover_path.is_some());
    assert!(detail.local_root_exists);
    assert_eq!(detail.history.len(), 2);
    assert_eq!(detail.history[0].rev_id, head2.rev_id);
    assert!(detail.history[0].is_current_head);
    assert_eq!(detail.history[1].rev_id, head1.rev_id);
    assert!(detail.history[1].snapshot_available);

    // Restore historical rev 1 and verify starLevel rolls back to 2
    let outcome = restore_project_revision(
        &paths,
        &local_cfg,
        &hub_cfg,
        account,
        pid,
        &head1.rev_id,
        false,
        true,
    )
    .unwrap();
    assert!(outcome.applied);
    {
        let conn = Connection::open(&proj_db).unwrap();
        let star: i64 = conn
            .query_row("SELECT starLevel FROM thumbnail LIMIT 1", [], |r| r.get(0))
            .unwrap();
        assert_eq!(star, 2);
    }

    // Simulate switching from portable to standard mode (fresh empty local-state.json) while
    // local copy is still at historical ancestor head1 and remote HEAD is at head2:
    // scan_projects must classify as RemoteAhead (fast-forward), NOT Conflict!
    let fresh_app = root.join("app_standard_fresh");
    fs::create_dir_all(fresh_app.join("portable")).unwrap();
    let fresh_paths = detect_runtime_paths(Some(&fresh_app));
    save_local_config(&fresh_paths, &local_cfg).unwrap();
    let empty_state = load_local_sync_state(&fresh_paths);
    let views = scan_projects(&local_cfg, &hub_cfg, &empty_state, false).unwrap();
    assert_eq!(views.len(), 1);
    assert_eq!(views[0].status, SyncStatus::RemoteAhead);

    // Fast-forward pull without force should succeed cleanly because head1 is a known ancestor
    let ff = pull_project_from_hub(
        &fresh_paths,
        &local_cfg,
        &hub_cfg,
        account,
        pid,
        false,
        false,
        true,
    )
    .unwrap();
    assert!(ff.applied);

    // Now clear local-state.json again while synced -> heal_synced_markers should auto-heal 1 marker
    let _ = fs::remove_file(&fresh_paths.local_state_file);
    let healed = heal_synced_markers(&fresh_paths, &local_cfg).unwrap();
    assert_eq!(healed, 1);
    let healed_state = load_local_sync_state(&fresh_paths);
    assert!(healed_state.projects.contains_key(&format!("{account}:{pid}")));
}

#[test]
fn test_rollback_syncs_state_and_disables_auto_sync() {
    let tmp = TempDir::new().unwrap();
    let root = tmp.path();
    let photo = root.join("photos/a.jpg");
    fs::create_dir_all(photo.parent().unwrap()).unwrap();
    fs::write(&photo, b"jpg").unwrap();

    let app_dir = root.join("app");
    let data_dir = root.join("data");
    let hub_dir = root.join("hub");
    fs::create_dir_all(app_dir.join("portable")).unwrap();
    fs::create_dir_all(&hub_dir).unwrap();

    let account = "user_42";
    let pid = 10042i64;
    let idx_db = data_dir.join(format!("db/{account}/db/personal/user-base.db"));
    create_user_base(&idx_db, false);
    let ori_str = photo.to_string_lossy().replace('\\', "/");
    {
        let conn = Connection::open(&idx_db).unwrap();
        conn.execute(
            "INSERT INTO project (id, userId, name, type, path, update_time, created_time, disable, cloudProjectType, thumbnailCount, editedCount)
             VALUES (?1, 42, 'RollbackSafety', 1, ?2, 1000, 1000, 0, -1, 1, 0)",
            rusqlite::params![pid, ori_str],
        )
        .unwrap();
    }
    let proj_db = data_dir.join(format!("db/{account}/project_{pid}/project.db"));
    create_project_db(&proj_db, pid, 42, &ori_str, "", "", 1);

    let paths = detect_runtime_paths(Some(&app_dir));
    let local_cfg = LocalConfig {
        pixcake_data_dir: data_dir.to_string_lossy().into_owned(),
        sync_hub_dir: hub_dir.to_string_lossy().into_owned(),
        ..LocalConfig::default()
    };
    let mut hub_cfg = HubConfig::default();
    hub_cfg.set_project_auto_sync_for(account, pid, true);
    save_local_config(&paths, &local_cfg).unwrap();
    save_hub_config(&hub_dir, &hub_cfg).unwrap();

    // Push rev1 (star=1), edit to star=4 & push rev2, restore rev1 via pull/restore, then rollback
    let head1 = push_project_to_hub(&paths, &local_cfg, &hub_cfg, account, pid, false).unwrap();
    {
        let conn = Connection::open(&proj_db).unwrap();
        conn.execute("UPDATE thumbnail SET starLevel = 4", []).unwrap();
    }
    let _head2 = push_project_to_hub(&paths, &local_cfg, &hub_cfg, account, pid, false).unwrap();

    // Restore rev1 creates a backup journal of rev2; then pull rev2 creates a backup journal of rev1
    let _ = restore_project_revision(&paths, &local_cfg, &hub_cfg, account, pid, &head1.rev_id, false, true).unwrap();
    let pull2 = pull_project_from_hub(&paths, &local_cfg, &hub_cfg, account, pid, false, false, true).unwrap();
    assert!(pull2.applied);

    // Now roll back pull2 -> starLevel returns to 1 AND auto_sync is automatically disabled!
    let jdir = pull2.journal_dir.unwrap();
    let (st, disabled_auto) =
        rollback_backup_and_sync_state(&paths, &local_cfg, &mut hub_cfg, &jdir, true).unwrap();
    assert_eq!(st.status, "rolled_back");
    assert!(disabled_auto);
    assert!(!hub_cfg.is_project_auto_sync_for(account, pid));

    // Local state marker must now point to head1 (not head2), and status is RemoteAhead with auto_sync=false
    let state = load_local_sync_state(&paths);
    let marker = state.projects.get(&format!("{account}:{pid}")).unwrap();
    assert_eq!(marker.last_synced_rev, head1.rev_id);
    let views = scan_projects(&local_cfg, &hub_cfg, &state, false).unwrap();
    assert_eq!(views[0].status, SyncStatus::RemoteAhead);
    assert!(!views[0].auto_sync);
}

#[test]
fn test_deleted_local_project_not_resurrected_and_account_isolation() {
    let tmp = TempDir::new().unwrap();
    let root = tmp.path();
    let photo = root.join("photos/del.jpg");
    fs::create_dir_all(photo.parent().unwrap()).unwrap();
    fs::write(&photo, b"jpg").unwrap();

    let app_dir = root.join("app");
    let data_dir = root.join("data");
    let hub_dir = root.join("hub");
    fs::create_dir_all(app_dir.join("portable")).unwrap();
    fs::create_dir_all(&hub_dir).unwrap();

    let account = "user_77";
    let pid = 55501i64;
    let idx_db = data_dir.join(format!("db/{account}/db/personal/user-base.db"));
    create_user_base(&idx_db, false);
    let ori_str = photo.to_string_lossy().replace('\\', "/");
    {
        let conn = Connection::open(&idx_db).unwrap();
        conn.execute(
            "INSERT INTO project (id, userId, name, type, path, update_time, created_time, disable, cloudProjectType, thumbnailCount, editedCount)
             VALUES (?1, 77, 'ToBeDeleted', 1, ?2, 1000, 1000, 0, -1, 1, 0)",
            rusqlite::params![pid, ori_str],
        )
        .unwrap();
    }
    create_project_db(
        &data_dir.join(format!("db/{account}/project_{pid}/project.db")),
        pid,
        77,
        &ori_str,
        "",
        "",
        0,
    );

    let paths = detect_runtime_paths(Some(&app_dir));
    let local_cfg = LocalConfig {
        pixcake_data_dir: data_dir.to_string_lossy().into_owned(),
        sync_hub_dir: hub_dir.to_string_lossy().into_owned(),
        ..LocalConfig::default()
    };
    let mut hub_cfg = HubConfig::default();
    hub_cfg.set_project_auto_sync_for(account, pid, true);
    assert!(hub_cfg.is_project_auto_sync_for(account, pid));
    assert!(!hub_cfg.is_project_auto_sync_for("user_88", pid));

    push_project_to_hub(&paths, &local_cfg, &hub_cfg, account, pid, false).unwrap();

    // Mark project deleted in local PixCake (disable=1)
    {
        let conn = Connection::open(&idx_db).unwrap();
        conn.execute("UPDATE project SET disable = 1 WHERE id = ?1", [pid]).unwrap();
    }

    let views = scan_projects(&local_cfg, &hub_cfg, &load_local_sync_state(&paths), false).unwrap();
    assert_eq!(views.len(), 1);
    assert_eq!(views[0].status, SyncStatus::LocalDeleted);

    // Verify hub lockfile acquisition & release
    let lock = acquire_hub_lock(&hub_dir, "test-lock", std::time::Duration::from_millis(200)).unwrap();
    assert!(acquire_hub_lock(&hub_dir, "test-lock", std::time::Duration::from_millis(120)).is_err());
    drop(lock);
    assert!(acquire_hub_lock(&hub_dir, "test-lock", std::time::Duration::from_millis(200)).is_ok());

    // Verify cloud_preset_record_v2.paletteJsonPath is in PATH_FIELDS allowlist
    assert_eq!(
        pixcake_core::db::lookup_path_field_kind("cloud_preset_record_v2", "paletteJsonPath"),
        Some("attachment")
    );
}

#[test]
fn test_unc_paths_and_macos_case_insensitive_translation() {
    assert!(is_windows_unc_path(r"\\NAS01\Photos\2026\a.jpg"));
    assert!(is_windows_unc_path("//NAS01/Photos"));
    assert!(is_windows_abs_path(r"\\NAS01\Photos\a.jpg"));
    assert!(!is_mac_abs_path("//NAS01/Photos/a.jpg"));
    assert!(is_mac_abs_path("/Volumes/Photos/a.jpg"));

    assert_eq!(
        normalize_windows_path(r"\\NAS01\Photos\2026\"),
        "//NAS01/Photos/2026"
    );
    assert_eq!(normalize_windows_path(r"\\NAS01\Photos\"), "//NAS01/Photos");
    assert_eq!(
        parent_dir_string("//NAS01/Photos/2026/a.jpg").as_deref(),
        Some("//NAS01/Photos/2026")
    );
    assert_eq!(parent_dir_string("//NAS01/Photos"), None);
    assert_eq!(
        extract_drive_or_volume_prefix(r"\\NAS01\Photos\Shoot\img.jpg").as_deref(),
        Some("//NAS01/Photos")
    );

    let rules = vec![PathMappingRule {
        id: "unc-1".into(),
        label: "NAS".into(),
        windows_prefix: r"\\NAS01\Photos".into(),
        mac_prefix: "/Volumes/NasPhotos".into(),
    }];
    assert_eq!(
        translate_path(r"\\nas01\photos\2026\IMG_01.ARW", TargetOs::MacOs, &rules).as_deref(),
        Some("/Volumes/NasPhotos/2026/IMG_01.ARW")
    );
    assert_eq!(
        translate_path("/volumes/nasphotos/2026/IMG_01.ARW", TargetOs::Windows, &rules).as_deref(),
        Some("//NAS01/Photos/2026/IMG_01.ARW")
    );
    assert!(is_prefix_mapped("//NAS01/Photos", TargetOs::MacOs, &rules));
    assert!(is_prefix_mapped(
        "/volumes/nasphotos",
        TargetOs::Windows,
        &rules
    ));
}

#[test]
fn test_mutate_hub_config_preserves_concurrent_changes() {
    let tmp = TempDir::new().unwrap();
    let hub_dir = tmp.path().join("hub");
    fs::create_dir_all(&hub_dir).unwrap();

    let mut initial = HubConfig::default();
    initial.set_project_auto_sync_for("user_10", 1001, true);
    save_hub_config(&hub_dir, &initial).unwrap();

    let updated = mutate_hub_config(&hub_dir, |cfg| {
        cfg.mappings.push(PathMappingRule {
            id: "r1".into(),
            label: "Shared".into(),
            windows_prefix: "V:/".into(),
            mac_prefix: "/Volumes/Shared".into(),
        });
        Ok(())
    })
    .unwrap();

    assert!(updated.is_project_auto_sync_for("user_10", 1001));
    assert_eq!(updated.mappings.len(), 1);
    let reloaded = load_hub_config(&hub_dir).unwrap();
    assert!(reloaded.is_project_auto_sync_for("user_10", 1001));
    assert_eq!(reloaded.mappings.len(), 1);
}

#[test]
fn test_fingerprint_covers_sub_thumbnail_and_auxiliary_db() {
    let tmp = TempDir::new().unwrap();
    let root = tmp.path();
    let data_dir = root.join("data");
    let account = "user_31";
    let pid = 3101i64;
    let idx_db = data_dir.join(format!("db/{account}/db/personal/user-base.db"));
    create_user_base(&idx_db, false);
    {
        let conn = Connection::open(&idx_db).unwrap();
        conn.execute(
            "INSERT INTO project (id, userId, name, type, path, update_time, created_time, disable, cloudProjectType, thumbnailCount, editedCount)
             VALUES (?1, 31, 'AuxFp', 1, 'V:/a.jpg', 1000, 1000, 0, -1, 1, 0)",
            rusqlite::params![pid],
        )
        .unwrap();
    }
    let proj_dir = data_dir.join(format!("db/{account}/project_{pid}"));
    let proj_db = proj_dir.join("project.db");
    create_project_db(&proj_db, pid, 31, "V:/a.jpg", "", "", 0);
    {
        let conn = Connection::open(&proj_db).unwrap();
        conn.execute_batch(
            "CREATE TABLE sub_thumbnail (id INTEGER PRIMARY KEY, uuid TEXT, thumbnailId INTEGER, originalImagePath TEXT, starLevel INTEGER);
             INSERT INTO sub_thumbnail VALUES (1, 'sub-1', 1, 'V:/a.jpg', 1);",
        )
        .unwrap();
    }
    let craft_db = proj_dir.join("craft.db");
    {
        let conn = Connection::open(&craft_db).unwrap();
        conn.execute_batch(
            "CREATE TABLE craft_item (id INTEGER PRIMARY KEY, maskState TEXT, cachePath TEXT);
             INSERT INTO craft_item VALUES (1, 'v1', 'V:/cache/1.bin');",
        )
        .unwrap();
    }

    let entry = list_local_projects(&data_dir).unwrap().remove(0);
    let fp1 = compute_project_fingerprint(&entry).unwrap();

    // Changing only cachePath (OS-specific path column) in craft.db keeps cross-OS fingerprint identical
    {
        let conn = Connection::open(&craft_db).unwrap();
        conn.execute(
            "UPDATE craft_item SET cachePath = '/Volumes/Data/cache/1.bin' WHERE id = 1",
            [],
        )
        .unwrap();
    }
    let fp_after_path_rewrite = compute_project_fingerprint(&entry).unwrap();
    assert_eq!(fp1, fp_after_path_rewrite);

    // Changing sub_thumbnail starLevel must change fingerprint
    {
        let conn = Connection::open(&proj_db).unwrap();
        conn.execute("UPDATE sub_thumbnail SET starLevel = 5 WHERE id = 1", [])
            .unwrap();
    }
    let fp2 = compute_project_fingerprint(&entry).unwrap();
    assert_ne!(fp1, fp2);

    // Changing craft_item.maskState in auxiliary craft.db must change fingerprint
    {
        let conn = Connection::open(&craft_db).unwrap();
        conn.execute("UPDATE craft_item SET maskState = 'v2' WHERE id = 1", [])
            .unwrap();
    }
    let fp3 = compute_project_fingerprint(&entry).unwrap();
    assert_ne!(fp2, fp3);
}

#[test]
fn test_incomplete_journal_crash_recovery_and_directory_swap() {
    let tmp = TempDir::new().unwrap();
    let root = tmp.path();
    let data_dir = root.join("data");
    let journal_root = root.join("backups");
    let journal_dir = journal_root.join("crash-journal-1");
    fs::create_dir_all(&journal_dir).unwrap();

    let account = "user_66";
    let pid = 6601i64;
    let idx_db = data_dir.join(format!("db/{account}/db/personal/user-base.db"));
    create_user_base(&idx_db, false);
    let idx_backup = journal_dir.join("user-base.backup.db");
    fs::copy(&idx_db, &idx_backup).unwrap();

    let project_db_dir = data_dir.join(format!("db/{account}/project_{pid}"));
    let pending_old_proj = data_dir
        .join(format!("db/{account}"))
        .join(format!(".pixcake-old-project-{pid}-deadbeef"));
    fs::create_dir_all(&pending_old_proj).unwrap();
    fs::write(pending_old_proj.join("marker.txt"), b"original-data").unwrap();
    // Simulate interrupted publish where staged dir replaced live dir before index registration
    fs::create_dir_all(&project_db_dir).unwrap();
    fs::write(project_db_dir.join("marker.txt"), b"partial-new-data").unwrap();

    let workspace_project_dir = data_dir.join(format!("project/{account}/{pid}"));
    let state = ImportJournalState {
        status: "publishing".into(),
        mode: "update".into(),
        created_utc: chrono::Utc::now().to_rfc3339(),
        committed_utc: None,
        rolled_back_utc: None,
        snapshot: root.join("snap"),
        project_id: pid,
        project_name: "CrashRecover".into(),
        account: account.into(),
        index_db: idx_db,
        index_backup: idx_backup,
        project_db_dir: project_db_dir.clone(),
        workspace_project_dir,
        old_project_db_backup: None,
        old_workspace_backup: None,
        pending_old_project_dir: Some(pending_old_proj.clone()),
        pending_old_workspace_dir: None,
        created_project_dir: true,
        created_workspace_dir: false,
        replaced_project_dir: true,
        replaced_workspace_dir: false,
        registered_in_index: false,
        error: None,
    };
    atomic_write_json(&journal_dir.join("state.json"), &state).unwrap();

    let recovered = recover_incomplete_journals(&[journal_root], true);
    assert_eq!(recovered.len(), 1);
    let restored_state = recovered[0].1.as_ref().unwrap();
    assert_eq!(restored_state.status, "rolled_back");
    assert!(!pending_old_proj.exists());
    assert_eq!(
        fs::read_to_string(project_db_dir.join("marker.txt")).unwrap(),
        "original-data"
    );
}

#[test]
fn test_restore_historical_revision_disables_auto_sync() {
    let tmp = TempDir::new().unwrap();
    let root = tmp.path();
    let photo = root.join("photos/hist.jpg");
    fs::create_dir_all(photo.parent().unwrap()).unwrap();
    fs::write(&photo, b"jpg").unwrap();

    let app_dir = root.join("app");
    let data_dir = root.join("data");
    let hub_dir = root.join("hub");
    fs::create_dir_all(app_dir.join("portable")).unwrap();
    fs::create_dir_all(&hub_dir).unwrap();

    let account = "user_52";
    let pid = 5201i64;
    let idx_db = data_dir.join(format!("db/{account}/db/personal/user-base.db"));
    create_user_base(&idx_db, false);
    let ori_str = photo.to_string_lossy().replace('\\', "/");
    {
        let conn = Connection::open(&idx_db).unwrap();
        conn.execute(
            "INSERT INTO project (id, userId, name, type, path, update_time, created_time, disable, cloudProjectType, thumbnailCount, editedCount)
             VALUES (?1, 52, 'HistGuard', 1, ?2, 1000, 1000, 0, -1, 1, 0)",
            rusqlite::params![pid, ori_str],
        )
        .unwrap();
    }
    let proj_db = data_dir.join(format!("db/{account}/project_{pid}/project.db"));
    create_project_db(&proj_db, pid, 52, &ori_str, "", "", 1);

    let paths = detect_runtime_paths(Some(&app_dir));
    let local_cfg = LocalConfig {
        pixcake_data_dir: data_dir.to_string_lossy().into_owned(),
        sync_hub_dir: hub_dir.to_string_lossy().into_owned(),
        ..LocalConfig::default()
    };
    let mut hub_cfg = HubConfig::default();
    hub_cfg.set_project_auto_sync_for(account, pid, true);
    save_local_config(&paths, &local_cfg).unwrap();
    save_hub_config(&hub_dir, &hub_cfg).unwrap();

    let head1 = push_project_to_hub(&paths, &local_cfg, &hub_cfg, account, pid, false).unwrap();
    {
        let conn = Connection::open(&proj_db).unwrap();
        conn.execute("UPDATE thumbnail SET starLevel = 5", []).unwrap();
    }
    let head2 = push_project_to_hub(&paths, &local_cfg, &hub_cfg, account, pid, false).unwrap();

    // Restoring historical rev1 must disable auto_sync so daemon does not immediately overwrite it
    let (outcome, disabled_auto) = restore_project_revision_and_sync_state(
        &paths,
        &local_cfg,
        &mut hub_cfg,
        account,
        pid,
        &head1.rev_id,
        false,
        true,
    )
    .unwrap();
    assert!(outcome.applied);
    assert!(disabled_auto);
    assert!(!hub_cfg.is_project_auto_sync_for(account, pid));
    assert!(!load_hub_config(&hub_dir)
        .unwrap()
        .is_project_auto_sync_for(account, pid));

    let svc = SyncEngineService::new(paths.clone());
    let _ = svc.run_sync_cycle_with_trigger(SyncTrigger::Periodic).unwrap();
    {
        let conn = Connection::open(&proj_db).unwrap();
        let star: i64 = conn
            .query_row("SELECT starLevel FROM thumbnail LIMIT 1", [], |r| r.get(0))
            .unwrap();
        assert_eq!(star, 1);
    }

    // Re-enable auto_sync and restore HEAD (head2) -> must NOT disable auto_sync
    mutate_hub_config(&hub_dir, |cfg| {
        cfg.set_project_auto_sync_for(account, pid, true);
        Ok(())
    })
    .unwrap();
    hub_cfg = load_hub_config(&hub_dir).unwrap();
    let (_, disabled_on_head) = restore_project_revision_and_sync_state(
        &paths,
        &local_cfg,
        &mut hub_cfg,
        account,
        pid,
        &head2.rev_id,
        false,
        true,
    )
    .unwrap();
    assert!(!disabled_on_head);
    assert!(hub_cfg.is_project_auto_sync_for(account, pid));
}

#[test]
fn test_auto_on_exit_trigger_and_backoff_recovery() {
    let tmp = TempDir::new().unwrap();
    let root = tmp.path();
    let photo = root.join("photos/exit.jpg");
    fs::create_dir_all(photo.parent().unwrap()).unwrap();
    fs::write(&photo, b"jpg").unwrap();

    let app_dir = root.join("app");
    let data_dir = root.join("data");
    let hub_dir = root.join("hub");
    fs::create_dir_all(app_dir.join("portable")).unwrap();
    fs::create_dir_all(&hub_dir).unwrap();

    let account = "user_81";
    let pid = 8101i64;
    let idx_db = data_dir.join(format!("db/{account}/db/personal/user-base.db"));
    create_user_base(&idx_db, false);
    let ori_str = photo.to_string_lossy().replace('\\', "/");
    {
        let conn = Connection::open(&idx_db).unwrap();
        conn.execute(
            "INSERT INTO project (id, userId, name, type, path, update_time, created_time, disable, cloudProjectType, thumbnailCount, editedCount)
             VALUES (?1, 81, 'AutoExitProj', 1, ?2, 1000, 1000, 0, -1, 1, 0)",
            rusqlite::params![pid, ori_str],
        )
        .unwrap();
    }
    create_project_db(
        &data_dir.join(format!("db/{account}/project_{pid}/project.db")),
        pid,
        81,
        &ori_str,
        "",
        "",
        2,
    );

    let paths = detect_runtime_paths(Some(&app_dir));
    let local_cfg = LocalConfig {
        pixcake_data_dir: data_dir.to_string_lossy().into_owned(),
        sync_hub_dir: hub_dir.to_string_lossy().into_owned(),
        sync_policy: SyncPolicy::AutoOnExit,
        ..LocalConfig::default()
    };
    let mut hub_cfg = HubConfig::default();
    hub_cfg.set_project_auto_sync_for(account, pid, true);
    save_local_config(&paths, &local_cfg).unwrap();
    save_hub_config(&hub_dir, &hub_cfg).unwrap();

    let svc = SyncEngineService::new(paths.clone());

    // Periodic tick under AutoOnExit must NOT push
    let snap_periodic = svc
        .run_sync_cycle_with_trigger(SyncTrigger::Periodic)
        .unwrap();
    assert_eq!(snap_periodic.projects[0].status, SyncStatus::LocalOnly);

    // Explicit PixCakeExited trigger must push immediately even if daemon never saw running=true
    let snap_exited = svc
        .run_sync_cycle_with_trigger(SyncTrigger::PixCakeExited)
        .unwrap();
    assert_eq!(snap_exited.projects[0].status, SyncStatus::Synced);
}
