# macOS 端开发交接（历史归档）

> **状态说明**：本文档记录了早期 Python 原型阶段的 Windows ⇄ macOS 数据库逆向笔记与 `pixcake-local-project-v1` 快照协议设计，现已由纯 Rust 同步内核 [`crates/pixcake-core`](crates/pixcake-core) 与 Tauri v2 桌面客户端全面实现双向同步、冲突检测与一键回滚。保留本文档仅作数据结构逆向参考，最新构建与使用方式请查阅 [`README.md`](README.md)。

## 目标与状态

用户在同一台电脑的 Windows 和 macOS 间重启切换，需要把一个现有本地项目及其逐图修图数据带到 Mac，打开后继续编辑，全程无需上传。当前代码已实现 Windows 导出，以及跨平台快照校验和数据库路径暂存。下一阶段是编写并实测 Mac 原生项目注册与回滚。

## Windows 实机观察

- 观察版本为 10.1.0。本机的应用数据根目录为 `%APPDATA%\PixCake-qt_pro`。
- 新版实际项目索引是 `db/user_<ID>/db/personal/user-base.db`，表名 `project`。也探测同一账号下 `db/user-base.db`。已观察到可正常列出的本地项目条件为 `disable=0 AND cloudProjectType=-1`。部分索引行存在但目录已缺失，工具会标出这种项目。
- 项目目录是 `db/user_<ID>/project_<project.id>/`，`project.db` 存照片和编辑记录，部分项目有 `craft.db`、WAL 及其他附件。用 SQLite Backup API 取得独立数据库，校验通过后发布快照。
- 实际样本中的 `thumbnail.originalImagePath` 有 Windows 绝对路径，`thumb_opt_record.presetJsonPath` 与 `paletteJsonPath` 可引用没有扩展名的外部文件。新版索引 `project.path` 样本值很长，应先解析其真实结构再转换。也要检查 `projectIcon`、`lastSelectImagePath`、`temporaryStoragePath` 等字段，不应对整库做盘符替换。

## 快照协议 v1

| 文件 | 用途 |
| --- | --- |
| `manifest.json` | UTF-8 JSON。`format` 为 `pixcake-local-project-v1`。`files` 以 POSIX 相对路径作为键，值是 `bytes` 与 `sha256`。`path_references` 按表名、列名和原值记录引用，状态可为 `copied`、`reference`、`missing`。 |
| `index-row.json` | 该项目的 Windows 索引行，SQLite BLOB 编码为 `{"base64":"..."}`。`source_index` 在清单内给出账号内相对路径。 |
| `project/` | 独立 SQLite 快照及项目目录原有文件。 |
| `attachments/`、`originals/` | 可选文件。引用在 `path_references[].file` 中，使用相对快照根目录的路径。 |

Mac 上运行 `verify` 后用 `stage` 生成暂存副本。`--map 'V:/Photos=/Volumes/Photos'` 可重复传入，对不同源根目录分别处理。暂存只改写 `pixcake_sync.py` 中 `PATH_FIELDS` 列出的字段，索引行和额外数据库仍需确定迁移规则。`path-report.json` 分别列出已替换和未找到的引用。

## Mac 实机开发步骤

1. 用同一个像素蛋糕账号、相同版本系列，在 Mac 上创建一个含两张测试照片的本地项目。分别做基础调色、手动修复、标星，再正常退出客户端。记录精确版本与安装来源。使用 `~/Library/Application Support` 和容器目录作为候选，通过文件变更或进程打开文件确认数据根目录。目录名和结构均以实机发现为准。
2. 备份测试账号的 Mac 数据。用只读 SQLite 连接对比占位项目与 Windows 快照的 `sqlite_master`、`table_info`、用户和项目 ID、`user_version`、索引列约束及关联表。对比路径字段实际值，确认索引 `path` 的编码和字段语义，并找出本地项目显示所需的附加索引或缓存。
3. 优先验证“Mac 客户端创建占位项目，再导入一份暂存数据”能否沿用 Mac 分配的 ID。识别哪些 `projectId`、`userId`、缩略图 ID、编辑记录 ID 和目录名确实参与关联。若需保留 Windows ID，先检查目标项目与历史表中有无冲突。对已存在的 Mac 项目明确拒绝覆盖，源码的 `stage` 只负责路径转换。
4. 确认可迁移的路径字段后，在暂存区完成转换并校验照片、修复参数、关联附件和依赖的原图。记录所有未解析引用。首次测试用一份不含云关联、自定义预设或素材的项目，再增加覆盖面。所有查询使用参数绑定，对已核实的列名使用允许列表。
5. 为 Mac 端实现 `inspect`、默认预演和显式 `import --apply`。执行前确认 Mac 客户端已正常退出并对受影响的数据库做一致性备份。先发布带唯一 ID 的项目目录，再在索引事务中注册，记录状态以便中断后恢复。失败时回滚索引，恢复原项目目录或移除仅由该次导入创建的暂存数据。保留 Mac 账号和其他项目的原数据。
6. 在 Mac 客户端首页核对项目名、照片数量和缩略图。逐张检查原片可打开、调色与手动修复仍可编辑、标星可见。修改一个参数后正常退出并重新打开，确认能保存。覆盖缺失原图、损坏快照、ID 冲突、重复导入、导入过程中断，以及已有 Mac 项目未受影响等情况。

本轮交接方向为 Windows → macOS。Mac → Windows 回传以及同一项目双向合并需另外验证，尤其应保留各系统每次编辑前的数据快照。
