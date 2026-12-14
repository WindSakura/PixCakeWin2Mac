use crate::config::{current_os_name, PathMappingRule};
use anyhow::{anyhow, Result};
use std::fs;
use std::path::{Component, Path, PathBuf};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TargetOs {
    Windows,
    MacOs,
}

impl TargetOs {
    pub fn current() -> Self {
        if current_os_name() == "windows" {
            Self::Windows
        } else {
            Self::MacOs
        }
    }

    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Windows => "windows",
            Self::MacOs => "macos",
        }
    }

    pub fn from_str(s: &str) -> Result<Self> {
        match s.to_ascii_lowercase().as_str() {
            "windows" | "win" => Ok(Self::Windows),
            "macos" | "darwin" | "mac" => Ok(Self::MacOs),
            other => Err(anyhow!("未知系统类型：{other}")),
        }
    }
}

pub fn reject_symlink(path: &Path) -> Result<()> {
    if let Ok(meta) = fs::symlink_metadata(path) {
        if meta.file_type().is_symlink() {
            return Err(anyhow!("安全策略拒绝符号链接：{}", path.display()));
        }
        #[cfg(windows)]
        {
            use std::os::windows::fs::MetadataExt;
            const FILE_ATTRIBUTE_REPARSE_POINT: u32 = 0x0400;
            if (meta.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT) != 0 {
                return Err(anyhow!("安全策略拒绝重解析点/目录联接：{}", path.display()));
            }
        }
    }
    Ok(())
}

/// Validates and normalizes a POSIX relative path (no leading slash, no `..` or `.`).
pub fn safe_rel_posix(raw: &str) -> Result<String> {
    let cleaned = raw.replace('\\', "/");
    if cleaned.starts_with('/') || cleaned.is_empty() {
        return Err(anyhow!("非法相对路径：{raw}"));
    }
    let mut parts = Vec::new();
    for seg in cleaned.split('/') {
        if seg.is_empty() || seg == "." || seg == ".." {
            return Err(anyhow!("非法相对路径段：{raw}"));
        }
        parts.push(seg);
    }
    Ok(parts.join("/"))
}

pub fn safe_sql_ident(ident: &str) -> Result<&str> {
    let bytes = ident.as_bytes();
    if bytes.is_empty() {
        return Err(anyhow!("空的 SQL 标识符"));
    }
    if !(bytes[0].is_ascii_alphabetic() || bytes[0] == b'_') {
        return Err(anyhow!("非法 SQL 标识符：{ident}"));
    }
    if !bytes
        .iter()
        .all(|b| b.is_ascii_alphanumeric() || *b == b'_')
    {
        return Err(anyhow!("非法 SQL 标识符：{ident}"));
    }
    Ok(ident)
}

pub fn parse_account_uid(account: &str) -> Result<i64> {
    let rest = account
        .strip_prefix("user_")
        .ok_or_else(|| anyhow!("无效的账号目录名：{account}"))?;
    if rest.is_empty() || !rest.chars().all(|c| c.is_ascii_digit()) {
        return Err(anyhow!("无效的账号目录名：{account}"));
    }
    rest.parse::<i64>()
        .map_err(|_| anyhow!("账号 ID 超出范围：{account}"))
}

fn parse_windows_unc_root(raw: &str) -> Option<(String, String, String)> {
    let trimmed = raw.trim();
    let rest = if let Some(r) = trimmed.strip_prefix("\\\\") {
        r
    } else if let Some(r) = trimmed.strip_prefix("//") {
        r
    } else {
        return None;
    };
    let normalized = rest.replace('\\', "/");
    let mut parts = normalized.splitn(3, '/');
    let server = parts.next()?.trim_end();
    let share = parts.next()?.trim_end();
    if server.is_empty()
        || share.is_empty()
        || server == "."
        || server == ".."
        || share == "."
        || share == ".."
        || server.contains(':')
        || server.starts_with(' ')
        || share.starts_with(' ')
    {
        return None;
    }
    let tail = parts.next().unwrap_or("").trim_end_matches('/').to_string();
    Some((server.to_string(), share.to_string(), tail))
}

pub fn is_windows_unc_path(s: &str) -> bool {
    parse_windows_unc_root(s).is_some()
}

pub fn normalize_windows_path(raw: &str) -> String {
    if let Some((server, share, tail)) = parse_windows_unc_root(raw) {
        if tail.is_empty() {
            return format!("//{server}/{share}");
        }
        return format!("//{server}/{share}/{tail}");
    }
    let mut s = raw.trim().replace('\\', "/");
    if s.len() == 2 && s.as_bytes()[0].is_ascii_alphabetic() && s.as_bytes()[1] == b':' {
        s.push('/');
    }
    // Trim trailing slash except for root like "V:/"
    while s.len() > 3 && s.ends_with('/') {
        s.pop();
    }
    s
}

pub fn normalize_mac_path(raw: &str) -> String {
    let mut s = raw.trim().replace('\\', "/");
    while s.len() > 1 && s.ends_with('/') {
        s.pop();
    }
    s
}

pub fn is_windows_abs_path(s: &str) -> bool {
    let b = s.as_bytes();
    if b.len() >= 3 && b[0].is_ascii_alphabetic() && b[1] == b':' && (b[2] == b'/' || b[2] == b'\\')
    {
        return true;
    }
    is_windows_unc_path(s)
}

pub fn is_mac_abs_path(s: &str) -> bool {
    s.starts_with('/') && !is_windows_unc_path(s)
}

pub fn detect_path_os(path: &str) -> Option<TargetOs> {
    if is_windows_abs_path(path) {
        Some(TargetOs::Windows)
    } else if is_mac_abs_path(path) {
        Some(TargetOs::MacOs)
    } else {
        None
    }
}

/// Returns parent directory string matching the style of the input path (forward slashes for both Win & Mac, matching PixCake).
pub fn parent_dir_string(path: &str) -> Option<String> {
    if let Some((server, share, tail)) = parse_windows_unc_root(path) {
        if tail.is_empty() {
            return None;
        }
        let full = format!("//{server}/{share}/{tail}");
        let idx = full.rfind('/')?;
        return Some(full[..idx].to_string());
    }
    let norm = path.replace('\\', "/");
    let idx = norm.rfind('/')?;
    if idx == 0 {
        return Some("/".to_string());
    }
    if idx == 2 && norm.as_bytes().get(1) == Some(&b':') {
        return Some(format!("{}/", &norm[..2]));
    }
    Some(norm[..idx].to_string())
}

/// Extract relative path under `project/<account>/<project_id>/...` regardless of OS prefix or slash style.
pub fn extract_workspace_relative(path_str: &str, account: &str, project_id: i64) -> Option<String> {
    if path_str.is_empty() {
        return None;
    }
    let normalized = path_str.replace('\\', "/");
    let marker = format!("project/{account}/{project_id}/");
    let lower_norm = normalized.to_ascii_lowercase();
    let lower_marker = marker.to_ascii_lowercase();
    let idx = lower_norm.find(&lower_marker)?;
    let rel = normalized[idx + marker.len()..].trim_start_matches('/');
    safe_rel_posix(rel).ok()
}

/// Map a path between Windows and macOS using `PathMappingRule`s (longest prefix wins).
/// Works in BOTH directions: Windows -> macOS and macOS -> Windows!
pub fn translate_path(
    raw_path: &str,
    target_os: TargetOs,
    rules: &[PathMappingRule],
) -> Option<String> {
    if raw_path.is_empty() {
        return None;
    }
    let src_os = detect_path_os(raw_path)?;
    if src_os == target_os {
        return Some(match target_os {
            TargetOs::Windows => normalize_windows_path(raw_path),
            TargetOs::MacOs => normalize_mac_path(raw_path),
        });
    }

    match (src_os, target_os) {
        (TargetOs::Windows, TargetOs::MacOs) => {
            let norm = normalize_windows_path(raw_path);
            let norm_lower = norm.to_ascii_lowercase();
            let mut sorted: Vec<_> = rules
                .iter()
                .map(|r| (normalize_windows_path(&r.windows_prefix), normalize_mac_path(&r.mac_prefix)))
                .filter(|(w, m)| is_windows_abs_path(w) && is_mac_abs_path(m))
                .collect();
            sorted.sort_by(|a, b| b.0.len().cmp(&a.0.len()));

            for (win_pre, mac_pre) in sorted {
                let win_pre_lower = win_pre.to_ascii_lowercase();
                if norm_lower == win_pre_lower {
                    return Some(mac_pre);
                }
                let prefix_with_slash = if win_pre_lower.ends_with('/') {
                    win_pre_lower.clone()
                } else {
                    format!("{win_pre_lower}/")
                };
                if norm_lower.starts_with(&prefix_with_slash) {
                    let rel = &norm[prefix_with_slash.len()..];
                    if rel.split('/').any(|seg| seg == "..") {
                        continue;
                    }
                    if rel.is_empty() {
                        return Some(mac_pre);
                    }
                    let joined = if mac_pre == "/" {
                        format!("/{rel}")
                    } else {
                        format!("{mac_pre}/{rel}")
                    };
                    return Some(joined);
                }
            }
            None
        }
        (TargetOs::MacOs, TargetOs::Windows) => {
            let norm = normalize_mac_path(raw_path);
            let norm_lower = norm.to_ascii_lowercase();
            let mut sorted: Vec<_> = rules
                .iter()
                .map(|r| (normalize_mac_path(&r.mac_prefix), normalize_windows_path(&r.windows_prefix)))
                .filter(|(m, w)| is_mac_abs_path(m) && is_windows_abs_path(w))
                .collect();
            sorted.sort_by(|a, b| b.0.len().cmp(&a.0.len()));

            let match_mac_rules = |case_insensitive: bool| -> Option<String> {
                let hay = if case_insensitive { &norm_lower } else { &norm };
                for (mac_pre, win_pre) in &sorted {
                    let pre_cmp = if case_insensitive {
                        mac_pre.to_ascii_lowercase()
                    } else {
                        mac_pre.clone()
                    };
                    if hay == &pre_cmp {
                        return Some(win_pre.clone());
                    }
                    let prefix_with_slash = if pre_cmp == "/" {
                        "/".to_string()
                    } else {
                        format!("{pre_cmp}/")
                    };
                    if hay.starts_with(&prefix_with_slash) {
                        let rel = &norm[prefix_with_slash.len()..];
                        if rel.split('/').any(|seg| seg == "..") {
                            continue;
                        }
                        if rel.is_empty() {
                            return Some(win_pre.clone());
                        }
                        let joined = if win_pre.ends_with('/') {
                            format!("{win_pre}{rel}")
                        } else {
                            format!("{win_pre}/{rel}")
                        };
                        return Some(joined);
                    }
                }
                None
            };

            match_mac_rules(false).or_else(|| match_mac_rules(true))
        }
        _ => None,
    }
}

/// Extract the top-level Windows drive (`E:/`), UNC share (`//NAS/Photos`), or macOS external volume (`/Volumes/MyDisk`) prefix
/// from a raw absolute path, suitable as a suggested mapping rule prefix.
pub fn extract_drive_or_volume_prefix(raw_path: &str) -> Option<String> {
    let trimmed = raw_path.trim();
    if let Some((server, share, _)) = parse_windows_unc_root(trimmed) {
        return Some(format!("//{server}/{share}"));
    }
    if is_windows_abs_path(trimmed) {
        let drive = trimmed.as_bytes()[0].to_ascii_uppercase() as char;
        return Some(format!("{drive}:/"));
    }
    if is_mac_abs_path(trimmed) {
        let norm = normalize_mac_path(trimmed);
        if let Some(rest) = norm.strip_prefix("/Volumes/") {
            let vol = rest.split('/').next().unwrap_or("").trim();
            if !vol.is_empty() {
                return Some(format!("/Volumes/{vol}"));
            }
        }
    }
    None
}

/// Check whether a drive or volume prefix is already covered by existing mapping rules for `target_os`.
pub fn is_prefix_mapped(prefix: &str, target_os: TargetOs, rules: &[PathMappingRule]) -> bool {
    if translate_path(prefix, target_os, rules).is_some() {
        return true;
    }
    let Some(src_os) = detect_path_os(prefix) else {
        return false;
    };
    if src_os == target_os {
        return true;
    }
    match (src_os, target_os) {
        (TargetOs::Windows, TargetOs::MacOs) => {
            let norm = normalize_windows_path(prefix).to_ascii_lowercase();
            let with_slash = if norm.ends_with('/') {
                norm.clone()
            } else {
                format!("{norm}/")
            };
            rules.iter().any(|r| {
                let w = normalize_windows_path(&r.windows_prefix).to_ascii_lowercase();
                is_windows_abs_path(&w)
                    && is_mac_abs_path(&normalize_mac_path(&r.mac_prefix))
                    && (w == norm || w.starts_with(&with_slash))
            })
        }
        (TargetOs::MacOs, TargetOs::Windows) => {
            let norm = normalize_mac_path(prefix).to_ascii_lowercase();
            let with_slash = format!("{norm}/");
            rules.iter().any(|r| {
                let m = normalize_mac_path(&r.mac_prefix).to_ascii_lowercase();
                is_mac_abs_path(&m)
                    && is_windows_abs_path(&normalize_windows_path(&r.windows_prefix))
                    && (m == norm || m.starts_with(&with_slash))
            })
        }
        _ => false,
    }
}

/// Given raw paths from a snapshot, return sorted, deduplicated drive/volume prefixes
/// belonging to the other OS that are not covered by `rules`.
pub fn detect_unmapped_prefixes(
    raw_paths: &[String],
    target_os: TargetOs,
    rules: &[PathMappingRule],
) -> Vec<String> {
    let mut set = std::collections::BTreeSet::new();
    for raw in raw_paths {
        let Some(src_os) = detect_path_os(raw) else {
            continue;
        };
        if src_os == target_os {
            continue;
        }
        if translate_path(raw, target_os, rules).is_none() {
            if let Some(prefix) = extract_drive_or_volume_prefix(raw) {
                set.insert(prefix);
            }
        }
    }
    set.into_iter().collect()
}

/// Parse unmapped drive/volume prefixes embedded in an import error message.
pub fn extract_unmapped_prefixes_from_error(err: &str) -> Vec<String> {
    const MARKER: &str = "未映射盘符/卷：";
    let mut set = std::collections::BTreeSet::new();
    for part in err.split(MARKER).skip(1) {
        let end = part
            .find(|c| c == '，' || c == '）' || c == ')' || c == '\n')
            .unwrap_or(part.len());
        for token in part[..end].split(|c| c == ',' || c == '、') {
            if let Some(prefix) = extract_drive_or_volume_prefix(token) {
                set.insert(prefix);
            }
        }
    }
    set.into_iter().collect()
}

/// Resolve a potentially cross-OS path into an existing local file on the CURRENT host OS.
pub fn resolve_local_file(raw_path: &str, rules: &[PathMappingRule]) -> Option<PathBuf> {
    let direct = Path::new(raw_path);
    if direct.is_absolute() && direct.is_file() {
        return Some(direct.to_path_buf());
    }
    let translated = translate_path(raw_path, TargetOs::current(), rules)?;
    let cand = PathBuf::from(&translated);
    if cand.is_file() {
        Some(cand)
    } else {
        None
    }
}

/// Resolve a potentially cross-OS path into an existing local directory on the CURRENT host OS.
pub fn resolve_local_dir(raw_path: &str, rules: &[PathMappingRule]) -> Option<PathBuf> {
    let direct = Path::new(raw_path);
    if direct.is_absolute() && direct.is_dir() {
        return Some(direct.to_path_buf());
    }
    let translated = translate_path(raw_path, TargetOs::current(), rules)?;
    let cand = PathBuf::from(&translated);
    if cand.is_dir() {
        Some(cand)
    } else {
        None
    }
}

/// Split comma-separated paths in `project.path`, preferring exact matches against known paths (handles filenames with commas).
pub fn split_project_paths(raw_path: &str, known_paths: &[String]) -> Vec<String> {
    if raw_path.is_empty() {
        return Vec::new();
    }
    if known_paths.is_empty() {
        return raw_path
            .split(',')
            .filter(|s| !s.is_empty())
            .map(ToString::to_string)
            .collect();
    }
    let mut ordered: Vec<&str> = known_paths.iter().map(|s| s.as_str()).collect();
    ordered.sort_by(|a, b| b.len().cmp(&a.len()));

    let mut result = Vec::new();
    let mut pos = 0;
    let total = raw_path.len();
    while pos < total {
        let rest = &raw_path[pos..];
        let mut matched: Option<&str> = None;
        for cand in &ordered {
            if rest.starts_with(*cand) {
                let end = pos + cand.len();
                if end == total || raw_path.as_bytes()[end] == b',' {
                    matched = Some(*cand);
                    pos = if end < total { end + 1 } else { end };
                    break;
                }
            }
        }
        if let Some(m) = matched {
            result.push(m.to_string());
        } else if let Some(comma) = rest.find(',') {
            let token = &rest[..comma];
            if !token.is_empty() {
                result.push(token.to_string());
            }
            pos += comma + 1;
        } else {
            if !rest.is_empty() {
                result.push(rest.to_string());
            }
            pos = total;
        }
    }
    result
}

pub fn ensure_safe_child(base: &Path, rel: &str) -> Result<PathBuf> {
    let safe = safe_rel_posix(rel)?;
    let mut out = base.to_path_buf();
    for seg in safe.split('/') {
        out.push(seg);
    }
    // Sanity check no parent-dir component crept in
    for comp in out.strip_prefix(base)?.components() {
        if matches!(comp, Component::ParentDir | Component::RootDir | Component::Prefix(_)) {
            return Err(anyhow!("路径穿越被拒绝：{rel}"));
        }
    }
    Ok(out)
}
