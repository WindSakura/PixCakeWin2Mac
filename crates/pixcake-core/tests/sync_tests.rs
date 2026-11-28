use pixcake_core::config::{
    detect_runtime_paths, save_hub_config, HubConfig, LocalConfig, PathMappingRule,
    ProjectSelectionMode,
};
use pixcake_core::hub::{
    load_local_sync_state, pull_project_from_hub, push_project_to_hub, resolve_conflict,
    scan_projects, ConflictResolution, SyncStatus,
};
use pixcake_core::paths::{translate_path, TargetOs};
use pixcake_core::snapshot::{
    export_snapshot, import_snapshot, rollback_import, verify_snapshot, ImportOptions,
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
