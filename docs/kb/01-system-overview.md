# 01 系统总览

> 知识单元 ID: `magnet-viewer-01-overview` ｜ 层: knowledge ｜ 证据: `README.md:1-24`、`docs/ARCHITECTURE.md:12-90`、`main.py`

# 功能名
magnet-viewer 是「磁力链/种子**实时解析 + 边下边播 + 下载管理**」工具：输入磁力链或 `.torrent`，
**不下载资源本体**即可查看完整文件清单（名称/大小/目录结构/做种健康度）；对视频支持边下边播，对图片支持即点即看。

# 生效条件
- 桌面端：Windows x64 + Python 3.10+（已在 3.13.12 验证）+ `libtorrent` 2.1.1 + `PySide6` 6.11.2（需 Essentials **和** Addons）
- 安卓端：Kotlin + Jetpack Compose + libtorrent4j 2.1.0-39，`minSdk` 见 `android/app/build.gradle.kts`
- 磁力链解析必须存在在线 Peer（DHT + BEP-9 `ut_metadata` 拿元数据，仅几十 KB）

# 子功能
- **实时解析**：磁力链走 DHT + `ut_metadata`；`.torrent` 走本地 bencode 直接解码（`core/parser.py`）。全程不下载资源本体。
- **文件树视图**：目录层级 / 单文件大小 / 占比；双击媒体文件直接预览（`ui/file_tree.py`）。
- **视频边下边播**：单文件锁定 + 分块顺序下载 + 索引块（moov）优先 → 本地 HTTP 流服务（仅 `127.0.0.1`）→ 内嵌 QMediaPlayer（`core/scheduler.py` → `core/stream_server.py` → `ui/preview_player.py`）。
- **图片画廊**：按需下载到临时缓存，完成后自动载入缩略图，Ctrl+滚轮缩放、翻页（`ui/gallery.py`）。
- **下载管理**：预览任务「转正」为持久下载任务；暂停/恢复/优先级/移除（`core/taskops.py`）。
- **双端独立实现**：桌面 Python 与安卓 Kotlin 各写一遍，以**行为契约**（`docs/contract_spec.md`）+ **跨语言 parity 夹具**保一致（`docs/adr/0004-跨平台双轨策略.md`）。

# 执行
```
用户输入磁力链/.torrent
  → [解析] core/resolver.py ResolverCore.resolve
       本地 .torrent → core/parser.py bdecode
       磁力链 → add_torrent 等 DHT/ut_metadata
       先查元数据缓存 core/metacache.py (<cache>/.meta/<ih>.torrent)，命中即注入 ti，免网络往返
  → metadata_received_alert（core/session.py 告警循环分发）
  → [注册] core/registry.py TaskRegistry.put_record_locked（持唯一任务锁）
       info_hash → TaskRecord；gen 换代防旧解析覆盖
  → [调度] core/scheduler.py PreviewScheduler.begin
       单文件锁定 + 顺序分块 + MP4/MOV 尾部 moov 索引窗口优先
  → [流媒体] core/stream_server.py（仅 127.0.0.1，支持 Range）
       Range 请求 → PieceView/PreviewCore 判定分块可用性 → 只暴露已下载分块
       未就绪区间 → demand 点播回调 → scheduler.request_range 补拉 → 503+Retry-After 等待
  → [播放/下载] ui/preview_player.py 内嵌 QMediaPlayer；完整下载走 core/taskops.py add_task
  → [持久化] core/persist.py
       .tasks.json（清单，taskstore.py 原子写）+ .resume/<ih>.fastresume（续传）
       目录隔离：下载 <cache>/downloads/<ih>/，预览 <cache>/.preview/<ih>/
```
（该数据流与 `docs/ARCHITECTURE.md:64-89` 一致。）

**规模实测**（2026-10-10 / v1.1.1 基线）：
- 桌面：`core/` 26 个 `.py`（不含 `__init__.py`，约 8800 行）+ `ui/` 15 个模块（约 4000 行）；`tests/` 29 个套件脚本。
- 安卓：`android/app/src/main` 59 个 `.kt`。
- 契约：`tests/contract_check.py` **208 项**；回归 **27 套**；覆盖率 TOTAL **81%**。

# 验证方式
```bash
# 无 GUI 冒烟（解析/流服务/鉴权/缓存配额/模块导入）
.venv/Scripts/python.exe tests/smoke_test.py
# 全量回归（27 套，约 5 分钟）
.venv/Scripts/python.exe regression_run.py
# 契约自检（秒级，重构安全网）
.venv/Scripts/python.exe tests/contract_check.py   # 期望 208 项通过
```
判据：退出码 `0`=通过 / `1`=失败 / `2`=SKIP（依赖缺失显式跳过，绝不假装通过）。

# 不适用条件
- **纯 v2 种子**（仅含 `file tree`）不支持，解析时明确报错；支持 v1 与 v1+v2 混合（BEP-52）。
- **冷门资源**：0 做种拿不到元数据，默认 90 秒超时（协议本质限制，非 bug）。
- **MKV / faststart MP4** 体验最佳；moov 在尾部的普通 MP4 需先补拉尾部索引块（约 4MB，开播慢几秒）。
- **AVI/WMV** 依赖系统解码器，可能无法播放。
- 边下边播会下载**被预览的那个文件**的分块（不是整个资源）；「查看文件清单」仍零下载。

## 复用速查
- 端到端流程 → 本章「执行」段（唯一权威流程图）
- 分层与依赖规则 → [02](02-desktop-core-layering.md)；锁 → [03](03-concurrency-locking.md)
- 播放为什么慢 → [04](04-playback-scheduling.md) + [19](19-perf-timeout-diagnosis.md)
- 打包/发版 → [18](18-build-test-release.md) + [21](21-runbooks.md)

## 陷阱
- **「不下载本体」与「边下边播」不矛盾**：查看清单零下载；双击预览才开始下该文件的分块。
- **`README.md` 的套件计数与契约项数历史上多次落后**（曾写 169 实际 208、写 126 实际 275），引用计数前先实测。
- **两版关系**：桌面 Python 版是**行为参照**（调度语义、落盘布局、设置键名逐条对齐），安卓是移植端；改一端必须问「另一端有没有同型缺陷」。
- 打包机与目标机均需 Windows x64；`onedir + windowed`，不压 UPX（杀软误报头号诱因）。
