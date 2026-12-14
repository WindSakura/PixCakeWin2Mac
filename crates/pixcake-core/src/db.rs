use crate::paths::{parse_account_uid, reject_symlink, safe_sql_ident};
use anyhow::{anyhow, Context, Result};
use base64::Engine;
use rusqlite::backup::Backup;
use rusqlite::types::{Value, ValueRef};
use rusqlite::{Connection, OpenFlags};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value as JsonValue};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, UNIX_EPOCH};

pub const INDEX_RELATIVES: [&str; 2] = ["db/personal/user-base.db", "db/user-base.db"];

/// Allowlisted path fields inside `project.db` (aligned 1:1 with `pixcake_sync.py` v1 protocol).
pub const PATH_FIELDS: [(&str, &str, &str); 11] = [
    ("thumbnail", "originalImagePath", "original"),
    ("thumbnail", "thumbnailImagePath", "attachment"),
    ("thumbnail", "smallOriginPath", "attachment"),
    ("sub_thumbnail", "originalImagePath", "original"),
    ("thumb_opt_record", "presetJsonPath", "attachment"),
    ("thumb_opt_record", "paletteJsonPath", "attachment"),
    ("thumb_opt_record_bak", "presetJsonPath", "attachment"),
    ("thumb_opt_record_bak", "paletteJsonPath", "attachment"),
    ("cloud_preset_record_v2", "presetJsonPath", "attachment"),
    ("cloud_preset_record_v2", "paletteJsonPath", "attachment"),
    ("scene_enhance_cache", "cachePath", "attachment"),
];

pub const NON_FATAL_ATTACHMENT_TABLES: [&str; 3] = [
    "thumb_opt_record_bak",
    "cloud_preset_record_v2",
    "scene_enhance_cache",
];

const MAX_CACHE_ENTRIES: usize = 512;

#[derive(Debug, Clone, PartialEq, Eq)]
struct DbFileStamp {
    entries: Vec<(String, u64, u128, u64, u128)>,
}

#[derive(Debug, Clone)]
struct CachedStarCount {
    stamp: DbFileStamp,
    star_count: i64,
}

#[derive(Debug, Clone)]
struct CachedFingerprint {
    stamp: DbFileStamp,
    name: String,
    update_time: i64,
    thumbnail_count: i64,
    edited_count: i64,
    fingerprint: String,
}

static STAR_CACHE: OnceLock<Mutex<HashMap<PathBuf, CachedStarCount>>> = OnceLock::new();
static FP_CACHE: OnceLock<Mutex<HashMap<PathBuf, CachedFingerprint>>> = OnceLock::new();

fn file_stamp_pair(path: &Path) -> (u64, u128) {
    match fs::metadata(path) {
        Ok(meta) => {
            let mtime = meta
                .modified()
                .ok()
                .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                .map(|d| d.as_nanos())
                .unwrap_or(0);
            (meta.len(), mtime)
        }
        Err(_) => (0, 0),
    }
}

fn single_db_stamp(name: String, path: &Path) -> (String, u64, u128, u64, u128) {
    let (db_len, db_mtime_nanos) = file_stamp_pair(path);
    let mut wal_os = path.as_os_str().to_os_string();
    wal_os.push("-wal");
    let (wal_len, wal_mtime_nanos) = file_stamp_pair(Path::new(&wal_os));
    (name, db_len, db_mtime_nanos, wal_len, wal_mtime_nanos)
}

fn db_file_stamp(project_db: &Path) -> DbFileStamp {
    let mut entries = Vec::new();
    if let Some(parent) = project_db.parent() {
        if let Ok(rd) = fs::read_dir(parent) {
            for entry in rd.flatten() {
                let path = entry.path();
                let is_db = path
                    .extension()
                    .and_then(|s| s.to_str())
                    .map(|s| s.eq_ignore_ascii_case("db"))
                    .unwrap_or(false);
                if !is_db || !path.is_file() {
                    continue;
                }
                let name = entry.file_name().to_string_lossy().into_owned();
                entries.push(single_db_stamp(name, &path));
            }
        }
    }
    if entries.is_empty() && project_db.is_file() {
        let name = project_db
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_else(|| "project.db".to_string());
        entries.push(single_db_stamp(name, project_db));
    }
    entries.sort_by(|a, b| a.0.cmp(&b.0));
    DbFileStamp { entries }
}

pub const CONFLICT_TABLES: [(&str, &str); 8] = [
    ("project", "id"),
    ("recycle_bin_project", "id"),
    ("cloudTrash", "id"),
    ("craft_project", "projectId"),
    ("scene_enhance_project", "localProjectId"),
    ("cheese_project_map", "projectId"),
    ("typeset", "projectId"),
    ("camera_custom_name", "projectId"),
];

pub fn lookup_path_field_kind(table: &str, field: &str) -> Option<&'static str> {
    PATH_FIELDS
        .iter()
        .find(|(t, f, _)| *t == table && *f == field)
        .map(|(_, _, k)| *k)
}

pub fn is_non_fatal_attachment_table(table: &str) -> bool {
    NON_FATAL_ATTACHMENT_TABLES.contains(&table)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalProjectEntry {
    pub project_id: i64,
    pub account: String,
    pub user_id: i64,
    pub name: String,
    pub app_version: Option<String>,
    pub thumbnail_count: i64,
    pub edited_count: i64,
    pub star_count: i64,
    pub update_time: i64,
    pub visit_time: i64,
    pub index_db: PathBuf,
    pub project_dir: PathBuf,
    pub has_project_db: bool,
    pub index_row: Map<String, JsonValue>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProjectDbStats {
    pub thumbnails: i64,
    pub starred: i64,
    pub active_opt_records: i64,
    pub presets_config_detail: i64,
}

pub fn open_readonly(path: &Path) -> Result<Connection> {
    reject_symlink(path)?;
    let flags = OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_NO_MUTEX;
    let conn = Connection::open_with_flags(path, flags)
        .with_context(|| format!("只读打开数据库失败：{}", path.display()))?;
    conn.busy_timeout(Duration::from_secs(5))?;
    Ok(conn)
}

pub fn open_readwrite(path: &Path) -> Result<Connection> {
    reject_symlink(path)?;
    let flags = OpenFlags::SQLITE_OPEN_READ_WRITE | OpenFlags::SQLITE_OPEN_NO_MUTEX;
    let conn = Connection::open_with_flags(path, flags)
        .with_context(|| format!("读写打开数据库失败：{}", path.display()))?;
    conn.busy_timeout(Duration::from_secs(10))?;
    Ok(conn)
}

pub fn quick_check(conn: &Connection) -> Result<()> {
    let mut stmt = conn.prepare("PRAGMA quick_check")?;
    let rows: Vec<String> = stmt
        .query_map([], |r| r.get(0))?
        .collect::<std::result::Result<Vec<_>, _>>()?;
    if rows != vec!["ok".to_string()] {
        return Err(anyhow!("数据库完整性检查失败：{rows:?}"));
    }
    Ok(())
}

/// Consistent snapshot of an SQLite database using the official SQLite Online Backup API.
pub fn backup_sqlite(source: &Path, destination: &Path) -> Result<()> {
    reject_symlink(source)?;
    if let Some(parent) = destination.parent() {
        fs::create_dir_all(parent)?;
    }
    if destination.exists() {
        fs::remove_file(destination)?;
    }
    let src = open_readonly(source)?;
    let mut dst = Connection::open(destination)
        .with_context(|| format!("创建备份库失败：{}", destination.display()))?;
    {
        let backup = Backup::new(&src, &mut dst)?;
        backup.run_to_completion(100, Duration::from_millis(5), None)?;
    }
    dst.execute_batch("PRAGMA journal_mode=DELETE;")?;
    quick_check(&dst)?;
    Ok(())
}

pub fn table_columns(conn: &Connection, table: &str) -> Result<Vec<String>> {
    safe_sql_ident(table)?;
    let sql = format!("PRAGMA table_info(\"{table}\")");
    let mut stmt = conn.prepare(&sql)?;
    let cols = stmt
        .query_map([], |r| r.get::<_, String>(1))?
        .collect::<std::result::Result<Vec<_>, _>>()?;
    Ok(cols)
}

pub fn existing_tables(conn: &Connection) -> Result<HashSet<String>> {
    let mut stmt = conn.prepare("SELECT name FROM sqlite_master WHERE type='table'")?;
    let set = stmt
        .query_map([], |r| r.get::<_, String>(0))?
        .collect::<std::result::Result<HashSet<_>, _>>()?;
    Ok(set)
}

pub fn sql_value_ref_to_json(val: ValueRef<'_>) -> JsonValue {
    match val {
        ValueRef::Null => JsonValue::Null,
        ValueRef::Integer(i) => JsonValue::from(i),
        ValueRef::Real(f) => serde_json::Number::from_f64(f)
            .map(JsonValue::Number)
            .unwrap_or(JsonValue::Null),
        ValueRef::Text(bytes) => JsonValue::String(String::from_utf8_lossy(bytes).into_owned()),
        ValueRef::Blob(bytes) => {
            let mut m = Map::new();
            m.insert(
                "base64".to_string(),
                JsonValue::String(base64::engine::general_purpose::STANDARD.encode(bytes)),
            );
            JsonValue::Object(m)
        }
    }
}

pub fn json_to_sql_value(val: &JsonValue) -> Result<Value> {
    match val {
        JsonValue::Null => Ok(Value::Null),
        JsonValue::Bool(b) => Ok(Value::Integer(if *b { 1 } else { 0 })),
        JsonValue::Number(n) => {
            if let Some(i) = n.as_i64() {
                Ok(Value::Integer(i))
            } else if let Some(u) = n.as_u64() {
                Ok(Value::Integer(u as i64))
            } else if let Some(f) = n.as_f64() {
                Ok(Value::Real(f))
            } else {
                Err(anyhow!("不支持的数字类型：{n}"))
            }
        }
        JsonValue::String(s) => Ok(Value::Text(s.clone())),
        JsonValue::Object(map) => {
            if map.len() == 1 {
                if let Some(JsonValue::String(b64)) = map.get("base64") {
                    let bytes = base64::engine::general_purpose::STANDARD
                        .decode(b64)
                        .context("解码 index-row.json 中的 base64 BLOB 失败")?;
                    return Ok(Value::Blob(bytes));
                }
            }
            Ok(Value::Text(serde_json::to_string(val)?))
        }
        JsonValue::Array(_) => Ok(Value::Text(serde_json::to_string(val)?)),
    }
}

pub fn find_target_index(data_dir: &Path, account: &str) -> Option<PathBuf> {
    let user_dir = data_dir.join("db").join(account);
    for rel in INDEX_RELATIVES {
        let cand = user_dir.join(rel);
        if cand.is_file() {
            return Some(cand);
        }
    }
    None
}

pub fn discover_accounts(data_dir: &Path) -> Vec<String> {
    let db_dir = data_dir.join("db");
    let Ok(rd) = fs::read_dir(&db_dir) else {
        return Vec::new();
    };
    let mut accounts = Vec::new();
    for entry in rd.flatten() {
        let name = entry.file_name().to_string_lossy().into_owned();
        if parse_account_uid(&name).is_ok() && entry.path().is_dir() {
            accounts.push(name);
        }
    }
    accounts.sort();
    accounts
}

pub fn read_project_db_stats(project_db: &Path) -> Result<ProjectDbStats> {
    let conn = open_readonly(project_db)?;
    let tables = existing_tables(&conn)?;

    let thumbnails = if tables.contains("thumbnail") {
        conn.query_row("SELECT count(*) FROM thumbnail", [], |r| r.get(0))?
    } else {
        0
    };
    let starred = if tables.contains("thumbnail") {
        let cols = table_columns(&conn, "thumbnail")?;
        if cols.iter().any(|c| c == "starLevel") {
            conn.query_row(
                "SELECT count(*) FROM thumbnail WHERE starLevel > 0",
                [],
                |r| r.get(0),
            )?
        } else {
            0
        }
    } else {
        0
    };
    let active_opt_records = if tables.contains("thumb_opt_record") {
        conn.query_row("SELECT count(*) FROM thumb_opt_record", [], |r| r.get(0))?
    } else {
        0
    };
    let presets_config_detail = if tables.contains("presets_config_detail") {
        conn.query_row("SELECT count(*) FROM presets_config_detail", [], |r| r.get(0))?
    } else {
        0
    };

    Ok(ProjectDbStats {
        thumbnails,
        starred,
        active_opt_records,
        presets_config_detail,
    })
}

pub fn list_local_projects(data_dir: &Path) -> Result<Vec<LocalProjectEntry>> {
    let db_dir = data_dir.join("db");
    if !db_dir.is_dir() {
        return Ok(Vec::new());
    }

    let mut seen: HashSet<(String, i64)> = HashSet::new();
    let mut results = Vec::new();

    for account in discover_accounts(data_dir) {
        let uid = parse_account_uid(&account)?;
        let user_dir = db_dir.join(&account);
        for rel in INDEX_RELATIVES {
            let index_path = user_dir.join(rel);
            if !index_path.is_file() {
                continue;
            }
            let conn = match open_readonly(&index_path) {
                Ok(c) => c,
                Err(_) => continue,
            };
            let cols = table_columns(&conn, "project")?;
            let col_set: HashSet<&str> = cols.iter().map(|s| s.as_str()).collect();
            if !["id", "name", "disable", "cloudProjectType"]
                .iter()
                .all(|req| col_set.contains(req))
            {
                continue;
            }
            let mut stmt = conn.prepare(
                "SELECT * FROM project WHERE disable=0 AND cloudProjectType=-1",
            )?;
            let col_names: Vec<String> = stmt
                .column_names()
                .iter()
                .map(|s| (*s).to_string())
                .collect();
            let mut rows = stmt.query([])?;
            while let Some(row) = rows.next()? {
                let mut map = Map::new();
                for (i, name) in col_names.iter().enumerate() {
                    map.insert(name.clone(), sql_value_ref_to_json(row.get_ref(i)?));
                }
                let pid = map.get("id").and_then(|v| v.as_i64()).unwrap_or(-1);
                if pid < 0 || !seen.insert((account.clone(), pid)) {
                    continue;
                }
                let project_dir = user_dir.join(format!("project_{pid}"));
                let project_db = project_dir.join("project.db");
                let has_project_db = project_db.is_file();
                let star_count = if has_project_db {
                    cached_project_star_count(&project_db)
                } else {
                    0
                };
                results.push(LocalProjectEntry {
                    project_id: pid,
                    account: account.clone(),
                    user_id: map.get("userId").and_then(|v| v.as_i64()).unwrap_or(uid),
                    name: map
                        .get("name")
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string(),
                    app_version: map
                        .get("appVersion")
                        .and_then(|v| v.as_str())
                        .map(ToString::to_string),
                    thumbnail_count: map
                        .get("thumbnailCount")
                        .and_then(|v| v.as_i64())
                        .unwrap_or(0),
                    edited_count: map
                        .get("editedCount")
                        .and_then(|v| v.as_i64())
                        .unwrap_or(0),
                    star_count,
                    update_time: map
                        .get("update_time")
                        .and_then(|v| v.as_i64())
                        .unwrap_or(0),
                    visit_time: map
                        .get("visit_time")
                        .and_then(|v| v.as_i64())
                        .unwrap_or(0),
                    index_db: index_path.clone(),
                    project_dir,
                    has_project_db,
                    index_row: map,
                });
            }
        }
    }

    results.sort_by(|a, b| b.visit_time.cmp(&a.visit_time).then_with(|| b.update_time.cmp(&a.update_time)));
    Ok(results)
}

/// Check whether a project was explicitly deleted or moved to recycle bin locally in `user-base.db`.
pub fn is_project_deleted_locally(data_dir: &Path, account: &str, project_id: i64) -> bool {
    let Some(index_db) = find_target_index(data_dir, account) else {
        return false;
    };
    let Ok(conn) = open_readonly(&index_db) else {
        return false;
    };
    let Ok(tables) = existing_tables(&conn) else {
        return false;
    };
    if tables.contains("project") {
        let disabled: Option<i64> = conn
            .query_row(
                "SELECT 1 FROM \"project\" WHERE \"id\"=?1 AND \"disable\" != 0 LIMIT 1",
                [project_id],
                |r| r.get(0),
            )
            .ok();
        if disabled.is_some() {
            return true;
        }
    }
    for trash_table in ["recycle_bin_project", "cloudTrash"] {
        if tables.contains(trash_table) {
            if let Ok(cols) = table_columns(&conn, trash_table) {
                if cols.iter().any(|c| c == "id") {
                    let sql = format!("SELECT 1 FROM \"{trash_table}\" WHERE \"id\"=?1 LIMIT 1");
                    if conn.query_row(&sql, [project_id], |r| r.get::<_, i64>(0)).is_ok() {
                        return true;
                    }
                }
            }
        }
    }
    false
}

pub fn check_target_conflicts(
    index_db: Option<&Path>,
    data_dir: &Path,
    workspace_root: &Path,
    account: &str,
    project_id: i64,
    allow_existing_project: bool,
) -> Result<Vec<String>> {
    let mut conflicts = Vec::new();
    let project_db_dir = data_dir
        .join("db")
        .join(account)
        .join(format!("project_{project_id}"));
    let workspace_project_dir = workspace_root
        .join("project")
        .join(account)
        .join(project_id.to_string());

    if !allow_existing_project {
        if project_db_dir.exists() || project_db_dir.is_symlink() {
            conflicts.push(format!("项目数据库目录已存在：{}", project_db_dir.display()));
        }
        if workspace_project_dir.exists() || workspace_project_dir.is_symlink() {
            conflicts.push(format!(
                "工作区项目目录已存在：{}",
                workspace_project_dir.display()
            ));
        }
    }

    if let Some(idx) = index_db {
        if idx.is_file() {
            let conn = open_readonly(idx)?;
            let tables = existing_tables(&conn)?;
            for (table, id_col) in CONFLICT_TABLES {
                if allow_existing_project && table == "project" {
                    continue;
                }
                if !tables.contains(table) {
                    continue;
                }
                let cols = table_columns(&conn, table)?;
                if !cols.iter().any(|c| c == id_col) {
                    continue;
                }
                safe_sql_ident(table)?;
                safe_sql_ident(id_col)?;
                let sql = format!("SELECT 1 FROM \"{table}\" WHERE \"{id_col}\"=?1 LIMIT 1");
                let hit: Option<i64> = conn
                    .query_row(&sql, [project_id], |r| r.get(0))
                    .ok();
                if hit.is_some() {
                    conflicts.push(format!("索引库表 {table}.{id_col} 中已存在项目 {project_id}"));
                }
            }
        }
    }

    Ok(conflicts)
}

/// Extract ordered distinct text paths for allowlisted fields in `project.db`.
pub fn extract_distinct_path_fields(
    project_db: &Path,
) -> Result<Vec<(String, String, String, String)>> {
    let conn = open_readonly(project_db)?;
    let tables = existing_tables(&conn)?;
    let mut out = Vec::new();
    for (table, field, kind) in PATH_FIELDS {
        if !tables.contains(table) {
            continue;
        }
        let cols = table_columns(&conn, table)?;
        if !cols.iter().any(|c| c == field) {
            continue;
        }
        safe_sql_ident(table)?;
        safe_sql_ident(field)?;
        let sql = format!(
            "SELECT DISTINCT \"{field}\" FROM \"{table}\" WHERE typeof(\"{field}\")='text' AND \"{field}\" != '' ORDER BY \"{field}\""
        );
        let mut stmt = conn.prepare(&sql)?;
        let vals: Vec<String> = stmt
            .query_map([], |r| r.get::<_, String>(0))?
            .collect::<std::result::Result<Vec<_>, _>>()?;
        for val in vals {
            out.push((
                table.to_string(),
                field.to_string(),
                kind.to_string(),
                val,
            ));
        }
    }
    Ok(out)
}

fn cached_project_star_count(project_db: &Path) -> i64 {
    let stamp = db_file_stamp(project_db);
    let cache = STAR_CACHE.get_or_init(|| Mutex::new(HashMap::new()));
    if let Ok(guard) = cache.lock() {
        if let Some(hit) = guard.get(project_db) {
            if hit.stamp == stamp {
                return hit.star_count;
            }
        }
    }
    let star_count = (|| -> Result<i64> {
        let conn = open_readonly(project_db)?;
        let tables = existing_tables(&conn)?;
        if !tables.contains("thumbnail") {
            return Ok(0);
        }
        let cols = table_columns(&conn, "thumbnail")?;
        if cols.iter().any(|c| c == "starLevel") {
            Ok(conn.query_row(
                "SELECT count(*) FROM thumbnail WHERE starLevel > 0",
                [],
                |r| r.get(0),
            )?)
        } else {
            Ok(0)
        }
    })()
    .unwrap_or(0);
    if let Ok(mut guard) = cache.lock() {
        if guard.len() >= MAX_CACHE_ENTRIES {
            guard.clear();
        }
        guard.insert(
            project_db.to_path_buf(),
            CachedStarCount { stamp, star_count },
        );
    }
    star_count
}

fn append_sql_value_summary(acc: &mut String, val: rusqlite::Result<ValueRef<'_>>) {
    use sha2::{Digest, Sha256};

    match val {
        Ok(ValueRef::Integer(i)) => acc.push_str(&i.to_string()),
        Ok(ValueRef::Text(b)) => acc.push_str(&String::from_utf8_lossy(b)),
        Ok(ValueRef::Real(f)) => acc.push_str(&f.to_string()),
        Ok(ValueRef::Blob(b)) => {
            acc.push_str(&format!("b:{}:{:x}", b.len(), Sha256::digest(b)));
        }
        _ => {}
    }
}

fn summarize_table_columns(
    conn: &Connection,
    table: &str,
    wanted: &[&str],
) -> Result<Option<String>> {
    let cols: HashSet<String> = table_columns(conn, table)?.into_iter().collect();
    let selected: Vec<&str> = wanted
        .iter()
        .copied()
        .filter(|c| cols.contains(*c))
        .collect();
    if selected.is_empty() {
        return Ok(None);
    }
    let order = if cols.contains("id") {
        " ORDER BY \"id\""
    } else {
        ""
    };
    let col_expr = selected
        .iter()
        .map(|c| format!("\"{c}\""))
        .collect::<Vec<_>>()
        .join(", ");
    let sql = format!("SELECT {col_expr} FROM \"{table}\"{order}");
    let mut stmt = conn.prepare(&sql)?;
    let mut acc = String::new();
    let mut rows = stmt.query([])?;
    while let Some(r) = rows.next()? {
        for idx in 0..selected.len() {
            if idx > 0 {
                acc.push('|');
            }
            append_sql_value_summary(&mut acc, r.get_ref(idx));
        }
        acc.push(';');
    }
    Ok(Some(acc))
}

fn is_path_like_column(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    lower.contains("path") || lower.contains("dir") || lower.contains("file")
}

fn summarize_aux_db(
    db_name: &str,
    db_path: &Path,
    ordered_summary: &mut BTreeMap<String, String>,
) -> Result<()> {
    let conn = open_readonly(db_path)?;
    let mut tables: Vec<String> = existing_tables(&conn)?
        .into_iter()
        .filter(|t| !t.to_ascii_lowercase().starts_with("sqlite_") && safe_sql_ident(t).is_ok())
        .collect();
    tables.sort();

    for table in tables {
        let Ok(all_cols) = table_columns(&conn, &table) else {
            continue;
        };
        let selected: Vec<&str> = all_cols
            .iter()
            .map(String::as_str)
            .filter(|c| !is_path_like_column(c) && safe_sql_ident(c).is_ok())
            .collect();
        if selected.is_empty() {
            continue;
        }
        let col_expr = selected
            .iter()
            .map(|c| format!("\"{c}\""))
            .collect::<Vec<_>>()
            .join(", ");
        let order = if all_cols.iter().any(|c| c == "id") {
            " ORDER BY \"id\"".to_string()
        } else {
            let ordinals = (1..=selected.len())
                .map(|i| i.to_string())
                .collect::<Vec<_>>()
                .join(", ");
            format!(" ORDER BY {ordinals}")
        };
        let sql = format!("SELECT {col_expr} FROM \"{table}\"{order}");
        let Ok(mut stmt) = conn.prepare(&sql) else {
            continue;
        };
        let Ok(mut rows) = stmt.query([]) else {
            continue;
        };
        let mut acc = String::new();
        while let Ok(Some(r)) = rows.next() {
            for idx in 0..selected.len() {
                if idx > 0 {
                    acc.push('|');
                }
                append_sql_value_summary(&mut acc, r.get_ref(idx));
            }
            acc.push(';');
        }
        ordered_summary.insert(format!("aux:{db_name}:{table}"), acc);
    }
    Ok(())
}

fn collect_aux_db_summaries(
    project_dir: &Path,
    ordered_summary: &mut BTreeMap<String, String>,
) {
    let Ok(rd) = fs::read_dir(project_dir) else {
        return;
    };
    let mut aux_dbs: Vec<(String, PathBuf)> = rd
        .flatten()
        .filter_map(|e| {
            let path = e.path();
            if !path.is_file() {
                return None;
            }
            let is_db = path
                .extension()
                .and_then(|s| s.to_str())
                .map(|s| s.eq_ignore_ascii_case("db"))
                .unwrap_or(false);
            if !is_db {
                return None;
            }
            let name = e.file_name().to_string_lossy().into_owned();
            if name.eq_ignore_ascii_case("project.db") {
                return None;
            }
            Some((name, path))
        })
        .collect();
    aux_dbs.sort_by(|a, b| a.0.cmp(&b.0));

    for (db_name, db_path) in aux_dbs {
        // Ignore unreadable auxiliary DBs so they never block syncing the primary project.
        let _ = summarize_aux_db(&db_name, &db_path, ordered_summary);
    }
}

/// Compute a stable content fingerprint of a local project (project.db tables & auxiliary DBs)
/// independent of OS-specific absolute prefixes so Win/Mac comparisons are deterministic.
/// Uses a `(project_dir *.db + wal mtime/size, index metadata)` cache so unchanged projects avoid SQLite reads.
pub fn compute_project_fingerprint(entry: &LocalProjectEntry) -> Result<String> {
    use sha2::{Digest, Sha256};

    let pdb = entry.project_dir.join("project.db");
    let stamp = if pdb.is_file() {
        Some(db_file_stamp(&pdb))
    } else {
        None
    };

    if let Some(ref st) = stamp {
        let cache = FP_CACHE.get_or_init(|| Mutex::new(HashMap::new()));
        if let Ok(guard) = cache.lock() {
            if let Some(hit) = guard.get(&pdb) {
                if hit.stamp == *st
                    && hit.name == entry.name
                    && hit.update_time == entry.update_time
                    && hit.thumbnail_count == entry.thumbnail_count
                    && hit.edited_count == entry.edited_count
                {
                    return Ok(hit.fingerprint.clone());
                }
            }
        }
    }

    let mut hasher = Sha256::new();
    hasher.update(entry.project_id.to_le_bytes());
    hasher.update(entry.name.as_bytes());
    hasher.update(entry.update_time.to_le_bytes());
    hasher.update(entry.thumbnail_count.to_le_bytes());
    hasher.update(entry.edited_count.to_le_bytes());

    let mut ordered_summary: BTreeMap<String, String> = BTreeMap::new();

    if pdb.is_file() {
        let conn = open_readonly(&pdb)?;
        let tables = existing_tables(&conn)?;

        if tables.contains("thumbnail") {
            let wanted = [
                "id",
                "starLevel",
                "currentOptRecordId",
                "lastOptRecordId",
                "update_time",
                "oriFileFastMD5",
                "uuidKey",
            ];
            if let Some(acc) = summarize_table_columns(&conn, "thumbnail", &wanted)? {
                ordered_summary.insert("thumbnail".into(), acc);
            }
        }
        if tables.contains("sub_thumbnail") {
            let wanted = [
                "id",
                "uuid",
                "thumbnailId",
                "starLevel",
                "editState",
                "isEdited",
                "status",
                "update_time",
            ];
            if let Some(acc) = summarize_table_columns(&conn, "sub_thumbnail", &wanted)? {
                ordered_summary.insert("sub_thumbnail".into(), acc);
            }
        }
        if tables.contains("presets_config_detail") {
            let cols: HashSet<String> =
                table_columns(&conn, "presets_config_detail")?.into_iter().collect();
            let wanted = ["id", "thumbId", "beautifyCfg", "paletteCfg", "update_time"];
            let selected: Vec<&str> = wanted
                .iter()
                .copied()
                .filter(|c| cols.contains(*c))
                .collect();
            if !selected.is_empty() {
                let order = if cols.contains("id") {
                    " ORDER BY \"id\""
                } else {
                    ""
                };
                let col_expr = selected
                    .iter()
                    .map(|c| format!("\"{c}\""))
                    .collect::<Vec<_>>()
                    .join(", ");
                let sql = format!("SELECT {col_expr} FROM \"presets_config_detail\"{order}");
                let mut stmt = conn.prepare(&sql)?;
                let mut acc = String::new();
                let mut rows = stmt.query([])?;
                while let Some(r) = rows.next()? {
                    for (idx, col_name) in selected.iter().enumerate() {
                        if idx > 0 {
                            acc.push('|');
                        }
                        match r.get_ref(idx) {
                            Ok(ValueRef::Integer(i)) => acc.push_str(&i.to_string()),
                            Ok(ValueRef::Text(b)) => {
                                if *col_name == "beautifyCfg" || *col_name == "paletteCfg" {
                                    acc.push_str(&b.len().to_string());
                                    hasher.update(b);
                                } else {
                                    acc.push_str(&String::from_utf8_lossy(b));
                                }
                            }
                            Ok(ValueRef::Real(f)) => acc.push_str(&f.to_string()),
                            _ => {}
                        }
                    }
                    acc.push(';');
                }
                ordered_summary.insert("presets_config_detail".into(), acc);
            }
        }
        if tables.contains("thumb_opt_record") {
            let wanted = ["id", "uuid", "thumbnailId", "created_time", "optJson"];
            if let Some(acc) = summarize_table_columns(&conn, "thumb_opt_record", &wanted)? {
                ordered_summary.insert("thumb_opt_record".into(), acc);
            }
        }
        if tables.contains("fr_cluster2thumb") {
            let wanted = ["id", "thumb_id", "project_id"];
            if let Ok(Some(acc)) = summarize_table_columns(&conn, "fr_cluster2thumb", &wanted) {
                ordered_summary.insert("fr_cluster2thumb".into(), acc);
            }
        }
    }

    collect_aux_db_summaries(&entry.project_dir, &mut ordered_summary);

    for (k, v) in ordered_summary {
        hasher.update(k.as_bytes());
        hasher.update(v.as_bytes());
    }

    let fp = format!("{:x}", hasher.finalize());
    if let Some(st) = stamp {
        let cache = FP_CACHE.get_or_init(|| Mutex::new(HashMap::new()));
        if let Ok(mut guard) = cache.lock() {
            if guard.len() >= MAX_CACHE_ENTRIES {
                guard.clear();
            }
            guard.insert(
                pdb,
                CachedFingerprint {
                    stamp: st,
                    name: entry.name.clone(),
                    update_time: entry.update_time,
                    thumbnail_count: entry.thumbnail_count,
                    edited_count: entry.edited_count,
                    fingerprint: fp.clone(),
                },
            );
        }
    }
    Ok(fp)
}
