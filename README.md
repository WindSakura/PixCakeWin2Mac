# PixCakeWin2Mac · PixCake Sync

像素蛋糕（PixCake 10.x）Windows ↔ macOS 双系统本地项目双向同步工具与桌面客户端（实测验证版本：Windows `10.1.0-331` ↔ macOS `10.1.0-343`），全程本地运行、零云端依赖。

## 架构概览

| 模块 | 路径 | 说明 |
| --- | --- | --- |
| 纯 Rust 同步核心 & CLI | `crates/pixcake-core` | 100% 纯 Rust（内置 SQLite 3、`rusqlite` Backup API、SHA-256 校验），实现 `pixcake-local-project-v1` 快照协议、Sync Hub 双向版本谱系、冲突拦截、事务入库与一键回滚 |
| COUI 17 前端 | `ui-coui` | 官方 [suqi8/coui](https://github.com/suqi8/coui)（`io.github.suqi8.coui.kmp:coui-ui:2.1.0`）Compose Multiplatform `wasmJs` 前端，ColorOS 17 视觉规范，离线加载系统 CJK 字体 |
| Tauri v2 双系统桌面宿主 | `src-tauri` | 纯 Rust 桌面宿主，原生菜单栏 / 系统托盘常驻、后台退出监听与待应用队列、支持标准版与便携版 |
| Python 参考脚本 | `pixcake_sync.py` | 原版标准库 CLI 工具（保持完全兼容） |

## 便携版与标准版

- **便携版模式（Portable Mode）**：在可执行文件同级目录（Windows `PixCakeSync.exe` 旁，或 macOS `PixCake Sync.app` 旁）放置 `portable/` 文件夹（或 `portable.flag`），客户端自动把本机配置、状态和回滚记录全部写入 `portable/`，不写系统目录或注册表，放共享盘即可随身使用。
- **标准版模式**：无 `portable` 标记时，macOS 存于 `~/Library/Application Support/PixCakeSync`，Windows 存于 `%APPDATA%\PixCakeSync`。

## 后台双向同步与安全边界

1. **绝不在像素蛋糕运行时写库**：后台守护每 3 秒检测一次像素蛋糕进程（macOS `pixcake` / `pix-worker`，Windows `pixcake.exe`）。
2. **两阶段安全同步（Outbox / Inbox）**：
   - 像素蛋糕退出后，自动将已启用同步且有变更的项目通过 SQLite Backup API 只读抓拍并推送到 Sync Hub（共享磁盘/NAS/同步盘目录）。
   - Sync Hub 出现对端新版本时：本机像素蛋糕未运行则自动备份旧库并事务入库；若像素蛋糕正在运行则先进入「待应用队列」，待像素蛋糕正常退出后自动入库。
3. **冲突拦截与一键回滚**：
   - 单端修改自动快进更新；双端均修改严格拦截，在 UI 中提供「保留本机 / 采用对端」，任何覆盖前都会自动备份旧 `user-base.db`、`project_<id>` 与工作区，可在「回滚」页一键恢复。

## 构建指南

### macOS

```bash
bash scripts/build-macos.sh
```

输出位置：
- 标准 `.app`：`$CARGO_TARGET_DIR/release/bundle/macos/PixCake Sync.app`
- 便携版目录：`dist-macos-portable/`（内含 `PixCake Sync.app` 与 `portable/` 文件夹）

### Windows

在 PowerShell（需已安装 Rust、JDK 21 与 Tauri v2 CLI `cargo install tauri-cli --version "^2" --locked`）运行：

```powershell
.\scripts\build-windows.ps1
```

输出位置：
- 绿色便携版：`dist-windows-portable\PixCakeSync.exe`（同级附带 `portable\` 文件夹）

## 测试

```bash
# 纯 Rust 核心测试（含双向同步、冲突拦截、回滚与真实 Win/Mac 数据回归）
cargo test -p pixcake-core

# Python CLI 测试
python3 -B -m unittest -v test_pixcake_sync.py
```
