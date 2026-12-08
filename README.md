<div align="center">

<img src="assets/logo.svg" alt="PixCake Sync Logo" width="128" height="128" />

# PixCake Sync

**像素蛋糕（PixCake 10.x）Windows ⇄ macOS 双系统本地项目双向同步桌面客户端**

*纯 Rust 同步内核 · Tauri v2 原生宿主 · ColorOS 17（COUI）交互体验 · 全程本地离线、零云端依赖*

[![Rust](https://img.shields.io/badge/Core-Rust%20%2B%20SQLite3-DEA584?style=flat-square&logo=rust&logoColor=white)](crates/pixcake-core)
[![Tauri v2](https://img.shields.io/badge/Desktop-Tauri%20v2-24C8DB?style=flat-square&logo=tauri&logoColor=white)](src-tauri)
[![COUI 17](https://img.shields.io/badge/UI-suqi8%2Fcoui%202.1.0-3482FF?style=flat-square)](ui-coui)
[![Platforms](https://img.shields.io/badge/Platform-macOS%20%7C%20Windows-18181B?style=flat-square)](#快速开始与下载)

</div>

---

## 项目简介

**PixCake Sync**（仓库 `PixCakeWin2Mac`）面向在同一台双系统电脑或多台 Win / Mac 设备间切换修图的摄影与后期工作流：无需上传云端、无需重复导片，只需通过一块共享硬盘 / NAS / 本地同步目录作为 **Sync Hub**，即可把像素蛋糕（PixCake 10.x）的本地项目索引、逐图调色参数、标星、手动修复记录与外部附件在 **Windows ⇄ macOS** 间安全双向同步。

- 实测验证版本：Windows `10.1.0-331` ⇄ macOS `10.1.0-343`
- 原图存储在共享盘时仅同步项目数据库与轻量配置，秒级完成跨系统无缝续修

---

## 核心特性

### 双向同步与数据库安全
- **零侵入写库红线**：后台守护每 3 秒轻量检测像素蛋糕进程（macOS `pixcake` / `pix-worker`，Windows `pixcake.exe`），**绝不在像素蛋糕运行期间写入 SQLite 数据库**。
- **两阶段安全队列（Outbox / Inbox）**：
  - 像素蛋糕退出后，自动通过 SQLite Online Backup API 只读抓拍变更项目并推送到 Sync Hub；
  - 若 Sync Hub 出现对端新版本且本机像素蛋糕正在运行，自动进入「待应用队列」，待客户端退出后立即安全入库。
- **双端冲突可视化 Diff**：单端修改自动快进；双端同时修改严格拦截，在界面中直出照片数 / 已修数 / 标星数 / 修改时间对比，支持「保留本机并推送」或「采用对端（自动备份本机）」。
- **事务级备份与一键回滚**：每次导入或覆盖前自动生成带日志清单的一致性备份，涵盖 `user-base.db`、`project_<id>` 与工作区，随时可在「回滚」页一键恢复，并支持旧备份空间清理。

### 跨系统路径与高效管理
- **双向路径自动重写**：自动在 Windows 盘符（如 `V:/`、`D:/`）与 macOS 挂载卷（如 `/Volumes/...`）间安全映射原图与外部预设路径，并在首页状态卡实时显示各挂载盘绿灯可达状态。
- **未映射盘符智能检测**：自动识别快照中未配置映射的盘符 / 卷前缀，在项目页与设置页顶部直出一键「添加映射」并接入原生系统文件夹选择器。
- **项目详情与历史快照恢复**：点击任意项目卡片可查看封面、原图目录一键定位（Finder / 资源管理器）、缺失原图清单（支持「忽略缺失导入」）以及同步仓历史版本一键恢复。
- **多选批量操作与实时进度**：支持顶栏多选与长按卡片进入多选模式，通过底部悬浮编辑栏一键批量开启 / 关闭自动同步、批量推送与批量拉取，实时展示同步进度浮条。

### ColorOS 17 原生质感与后台常驻
- **官方 `suqi8/coui` 2.1.0 前端**：基于 Compose Multiplatform `wasmJs` 构建，内嵌官方 OPPO Sans 4.0 字体（零 Base64 高速冷启动），支持浅色 / 深色 / 跟随系统主题、悬浮毛玻璃底栏、舒适 / 紧凑视图密度切换以及桌面快捷键（`⌘F / Ctrl+F` 搜索、`⌘R / Ctrl+R` 立即同步、`Esc` 退出弹窗/多选）。
- **系统托盘常驻与开机自启**：支持关闭窗口最小化到菜单栏 / 系统托盘、单实例重复启动自动唤起窗口、以及跨平台开机静默自启动（`--background`）。
- **绿色便携模式（Portable Mode）**：放共享盘随身携带，零系统目录残留。

---

## 工作原理

```mermaid
flowchart LR
    WIN["Windows 像素蛋糕<br/>(user-base.db + project.db)"] <-->|"路径映射 V:/ ⇄ /Volumes/..."| HUB[("Sync Hub 共享仓<br/>版本快照 · 冲突检测")]
    HUB <-->|"进程安全锁 + SQLite 备份"| MAC["macOS 像素蛋糕<br/>(user-base.db + project.db)"]
    HUB -.->|"覆盖前自动留存"| BAK["事务回滚备份<br/>一键安全还原"]
```

---

## 快速开始与下载

### 1. 获取客户端

前往本仓库的 **[Releases](https://github.com/WindSakura/PixCakeWin2Mac/releases)** 页面下载对应平台产物（每次推送 `main` 会自动构建并更新 `latest` 预发布版）：

| 平台与架构 | 产物文件 | 说明 |
| --- | --- | --- |
| macOS Apple Silicon (`arm64`) 安装镜像 | `PixCakeSync-v<版本号>-macos-arm64.dmg` | 双击打开并拖入「应用程序」的标准安装包 |
| macOS Apple Silicon (`arm64`) 便携版 | `PixCakeSync-v<版本号>-macos-arm64-portable.zip` | 解压即用的便携版（含 `PixCake Sync.app` 与 `portable/`） |
| macOS Intel (`x64`) 安装镜像 | `PixCakeSync-v<版本号>-macos-x64.dmg` | 双击打开并拖入「应用程序」的标准安装包 |
| macOS Intel (`x64`) 便携版 | `PixCakeSync-v<版本号>-macos-x64-portable.zip` | 解压即用的便携版（含 `PixCake Sync.app` 与 `portable/`） |
| Windows (`x64`) 便携版 | `PixCakeSync-v<版本号>-windows-x64-portable.zip` | 绿色免安装（含 `PixCakeSync.exe` 与 `portable/`） |
| Windows (`x64`) 安装包 | `PixCakeSync-v<版本号>-windows-x64-setup.exe` | 标准 NSIS 安装向导 |

### 2. 首次配置（3 步完成）

1. 打开 **设置 → 核心目录**：确认「像素蛋糕数据目录」已自动探测，并将「Sync Hub 同步仓目录」指向双系统共享盘或 NAS 中的同一目录。
2. 在 **双系统路径映射** 中点击「自动探测本机盘符与常用共享卷」或手动添加映射规则（例如 `V:/ ⇄ /Volumes/Photos`），确认状态标签显示为 **可达**。
3. 回到 **项目** 页，为需要跨系统同步的项目打开「自动」开关（或使用多选批量操作），之后正常使用与退出像素蛋糕即可自动后台同步。

### 3. 便携模式 vs 标准模式

- **便携模式（Portable Mode）**：只要在可执行文件同级目录存在 `portable/` 文件夹或 `portable.flag` 文件，程序自动将 `local-config.json`、`local-state.json`、`pixcake-sync.log` 与事务回滚备份全部存入 `portable/`，不写系统应用目录。
- **标准模式**：无 `portable` 标记时，macOS 存储在 `~/Library/Application Support/PixCakeSync`，Windows 存储在 `%APPDATA%\PixCakeSync`。

---

## 仓库架构

| 模块 | 路径 | 说明 |
| --- | --- | --- |
| 纯 Rust 同步内核 & CLI | [`crates/pixcake-core`](crates/pixcake-core) | 内置 SQLite 3（`rusqlite` bundled）、`pixcake-local-project-v1` 快照协议、双端路径重写、Sync Hub 谱系与冲突检测、扫描缓存、失败退避、事务备份与一键回滚 |
| Tauri v2 桌面宿主 | [`src-tauri`](src-tauri) | 25 个异步 IPC 命令、单实例锁、原生托盘与菜单栏、3 秒进程守护线程、原生文件夹选择器（`tauri-plugin-dialog`）、跨平台开机自启 |
| COUI 17 桌面前端 | [`ui-coui`](ui-coui) | 官方 [suqi8/coui](https://github.com/suqi8/coui) `2.1.0` Compose Multiplatform `wasmJs` 前端，内嵌 OPPO Sans 4.0 字体，4 页签 + 多选浮空编辑栏 + 详情/冲突弹窗 |
| 品牌与图标资产 | [`assets/logo.svg`](assets/logo.svg) | 呼应像素蛋糕官方视觉语言的配套矢量 Logo，桌面图标集位于 [`src-tauri/icons`](src-tauri/icons) |
| Python 参考实现 | [`pixcake_sync.py`](pixcake_sync.py) | 零第三方依赖的标准库参考 CLI 与算法对照（保留完整单元测试） |

---

## 本地构建与测试

### 环境依赖

- **Rust**（stable）与 **Tauri v2 CLI**：`cargo install tauri-cli --version "^2" --locked`
- **JDK 21**（推荐 Eclipse Temurin 21 LTS，用于编译 `ui-coui` 的 Kotlin/WasmJs 前端）
- Windows 端需 Visual Studio C++ Build Tools 与 WebView2 Runtime

### 构建桌面客户端

```bash
# macOS（自动经本地 APFS 缓存编译 ui-coui，避免 NTFS 外置盘运行 Gradle 报错）
bash scripts/build-macos.sh
```

```powershell
# Windows PowerShell（输出绿色便携版与 NSIS 安装包）
.\scripts\build-windows.ps1
```

### 运行测试

```bash
# 纯 Rust 核心集成测试（双向路径重写、同步冲突、未映射盘符、详情/历史恢复与回滚）
cargo test -p pixcake-core

# Python 协议参考实现单元测试
python3 -B -m unittest -v test_pixcake_sync.py
```

### 重新生成全平台应用图标

修改 [`assets/logo.svg`](assets/logo.svg) 后，可直接使用 Tauri CLI 重新生成 `.icns` / `.ico` 与各尺寸 PNG：

```bash
cargo tauri icon assets/logo.svg -o src-tauri/icons
```

### 自动发布（GitHub Actions）

- 推送至 `main`：自动构建 `macOS arm64`、`macOS x64`、`Windows x64` 并滚动更新 `latest` 预发布版。
- 推送 `v*` 标签（如 `git tag v0.1.0 && git push origin v0.1.0`）或在 Actions 页面手动 `workflow_dispatch` 填写 `release_tag`：发布正式版本 Release。
