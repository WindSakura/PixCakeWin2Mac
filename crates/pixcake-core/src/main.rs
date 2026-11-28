use anyhow::{anyhow, Result};
use pixcake_core::config::{default_pixcake_data_dir, PathMappingRule};
use pixcake_core::db::list_local_projects;
use pixcake_core::paths::{normalize_mac_path, normalize_windows_path};
use pixcake_core::snapshot::{
    export_snapshot, import_snapshot, inspect_snapshot, rollback_import, verify_snapshot,
    ImportOptions,
};
use std::env;
use std::path::PathBuf;

fn parse_map_arg(raw: &str) -> Result<PathMappingRule> {
    let (left, right) = raw
        .split_once('=')
        .ok_or_else(|| anyhow!("映射格式应为 Windows路径=Mac路径，收到：{raw}"))?;
    Ok(PathMappingRule {
        id: "cli".into(),
        label: raw.to_string(),
        windows_prefix: normalize_windows_path(left),
        mac_prefix: normalize_mac_path(right),
    })
}

fn main() -> Result<()> {
    let args: Vec<String> = env::args().skip(1).collect();
    if args.is_empty() {
        eprintln!(
            "用法：pixcake-sync [--data <dir>] <list|export|verify|inspect|import|rollback> ..."
        );
        std::process::exit(1);
    }

    let mut data_dir = default_pixcake_data_dir();
    let mut i = 0;
    while i < args.len() && args[i] == "--data" {
        i += 1;
        data_dir = PathBuf::from(args.get(i).ok_or_else(|| anyhow!("--data 缺少参数"))?);
        i += 1;
    }

    let cmd = args
        .get(i)
        .map(|s| s.as_str())
        .ok_or_else(|| anyhow!("缺少子命令"))?;
    let rest = &args[i + 1..];

    let mut mappings = Vec::new();
    let mut positional = Vec::new();
    let mut apply = false;
    let mut allow_missing = false;
    let mut allow_update = false;
    let mut include_originals = false;
    let mut account: Option<String> = None;

    let mut j = 0;
    while j < rest.len() {
        match rest[j].as_str() {
            "--map" => {
                j += 1;
                let v = rest.get(j).ok_or_else(|| anyhow!("--map 缺少参数"))?;
                mappings.push(parse_map_arg(v)?);
            }
            "--account" => {
                j += 1;
                account = Some(
                    rest.get(j)
                        .ok_or_else(|| anyhow!("--account 缺少参数"))?
                        .clone(),
                );
            }
            "--apply" => apply = true,
            "--allow-missing" => allow_missing = true,
            "--allow-update" => allow_update = true,
            "--include-originals" => include_originals = true,
            other => positional.push(other.to_string()),
        }
        j += 1;
    }

    match cmd {
        "list" => {
            let list = list_local_projects(&data_dir)?;
            for p in list {
                let state = if p.has_project_db { "" } else { " [项目库缺失]" };
                println!("{}  {}  {}{}", p.project_id, p.account, p.name, state);
            }
        }
        "export" => {
            let pid: i64 = positional
                .first()
                .ok_or_else(|| anyhow!("缺少 project_id"))?
                .parse()?;
            let out = PathBuf::from(positional.get(1).ok_or_else(|| anyhow!("缺少输出目录"))?);
            let res = export_snapshot(
                &data_dir,
                pid,
                account.as_deref(),
                &out,
                include_originals,
                &mappings,
                None,
                None,
            )?;
            println!(
                "快照已保存：{}\n文件数：{}（工作区资产 {}），缺失活动引用：{}（历史归档缺失：{}）",
                res.snapshot_dir.display(),
                res.files_count,
                res.workspace_assets_count,
                res.missing_active,
                res.missing_history
            );
        }
        "verify" => {
            let snap = PathBuf::from(positional.first().ok_or_else(|| anyhow!("缺少快照路径"))?);
            let m = verify_snapshot(&snap)?;
            println!("项目 {} 校验通过，共 {} 个文件。", m.project_id, m.files.len());
        }
        "inspect" => {
            let snap = PathBuf::from(positional.first().ok_or_else(|| anyhow!("缺少快照路径"))?);
            let rep = inspect_snapshot(
                &snap,
                &data_dir,
                &mappings,
                account.as_deref(),
                None,
                allow_update,
            )?;
            println!("{}", serde_json::to_string_pretty(&rep)?);
            if !rep.ready {
                std::process::exit(2);
            }
        }
        "import" => {
            let snap = PathBuf::from(positional.first().ok_or_else(|| anyhow!("缺少快照路径"))?);
            let out = import_snapshot(
                &snap,
                &data_dir,
                &mappings,
                &ImportOptions {
                    account_override: account.as_deref(),
                    workspace_override: None,
                    apply,
                    allow_missing,
                    allow_update,
                    journal_root: None,
                    skip_process_check: false,
                },
            )?;
            println!("{}", serde_json::to_string_pretty(&out)?);
            if !apply && !out.report.ready {
                std::process::exit(2);
            }
        }
        "rollback" => {
            let jdir = PathBuf::from(positional.first().ok_or_else(|| anyhow!("缺少导入日志目录"))?);
            let st = rollback_import(&jdir, false)?;
            println!("已回滚项目 {}（状态：{}）。", st.project_id, st.status);
        }
        other => return Err(anyhow!("未知命令：{other}")),
    }
    Ok(())
}
