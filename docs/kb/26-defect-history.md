# 26 已知缺陷与修复史（Defect & Fix History）

> 知识单元 ID: `magnet-viewer-26-defect-history` ｜ 层: knowledge ｜ 证据: `REVIEW.md`、`REVIEW-2026-09.md`、`full_audit_report_2026-09-29.md`、`PROGRESS_AUDIT_2026-10-11.md`、`REMEDIATION_PLAN_2026-10-12.md`、`CHANGELOG.md`、`docs/contract_spec.md:416-535`、源码内「审计 2026-09-29」注释

## 功能名

**历史缺陷的「已堵 vs 未堵」台账**：三份审计（`REVIEW.md` / `REVIEW-2026-09.md` / `full_audit_report_2026-09-29.md`）+ 契约差异登记（C 编号）的处置状态。

用途有两个：① **不再重犯**——同一根因的第二次出现能被 grep 命中；② **不重复修**——避免把「已修复」当「新发现」报出来。

## 生效条件

- 发现一个疑似缺陷，要先判断「这是已知已修 / 已知未修 / 全新」
- 审计或 code review 前，需要知道的既有结论
- 改动了历史上出过 P0 的区域（播放门控、流服务、元数据注入、清理）

## 子功能

### 1. 已修复的 P0（实测回源确认）

| ID | 现象 | 根因 | 修复形态 | 现行防线 |
|---|---|---|---|---|
| **P0-1** | 单文件种子预览完全不可用 | 清单构造统一套 `root/root`，单文件多一层目录 → 落盘路径与 `TorrentFile.path` 不匹配 | 单文件不套前缀、真多文件剥根段（`core/resolver.py:384` `on_metadata_received`） | `tests/single_file_test.py`（断言 `path` 不含多余目录层，`:105`） |
| **P0-2** | BEP-52 v2 / 混合种子 `info_hash` 计算错误 | 混合种子 `info_hash()` 返回 v2 截断 20 字节 ≠ v1 → 查表 miss | `metacache.alias_keys(ti)` 多落别名（`:242`）+ `_matches_key`（`:273`） | `tests/hybrid_v2_test.py`（两入口矩阵）+ parity `state_constants` 组 |
| **P0-3** | 稀疏零数据喂给播放器（`moov not found`） | 未下载区间返回逻辑大小数据 / 把「未下载」当「区间非法」回 416 | 只暴露已下载分块（`_range_available`）+ 未就绪走点播等待 + 503（不是 416） | `tests/smoke_test.py`（鉴权/206/503 不喂零数据）+ `wait_timeout_test.py` |
| **P0-4** | 「清理缓存」误删用户数据 | 设置对话框绕开 `CLEANUP_KEEP` 二次清空整个目录 | 双守卫 `guard_ok_for_cleanup` + `CACHE_MARKER`（`core/cache_guard.py:80`） | `close_lag_test`（keep 快照在 shutdown 之前抓）+ 契约 `CACHE_MARKER` 冻结 |
| **P0-5** | 4MB 大块种子缓冲恒 0%、30s 不出画面 | `LOOKAHEAD_PIECES=60` 与块尺寸脱钩 → 4MB 块下等价 240MB 全 ASAP | `window_pieces()` 按字节预算换算（`core/scheduler.py:39`） | `playback_window_test`（16KB/4MB 双口径）+ parity `window_pieces` 9 条 |
| **P0-6** | 回环可达前播放卡死 / 长尾窗拖慢开播 | 尾窗整窗必须就绪才开门控（4.1GB 下 44MB / ≈18s） | 尾窗按字节收敛 + 门控只等「尾部入口」（最末 2MB）（`core/scheduler.py:62,81`） | 真机实测 36.0s → 10.0s；`moov_stream_test.py` |
| **P0-7** | 拖动后卡死、进度条失灵 | `bytes=X-` 无上界请求要求整区间就绪 → 超时 416 → FFmpeg 判致命 | 渐进服务 `PROGRESSIVE_MIN=256KB` 即回 206（`core/stream_server.py:36,454`） | `qt_stream_open_test.py` + `moov_stream_test.py` |

### 2. 已修复的 P1/P2/P3（要点）

| ID | 问题 | 修复 | 防线 |
|---|---|---|---|
| P1-1 | 纯 v2 种子解析直接抛 `KeyError: b'length'` | `parser.is_pure_v2()` 给明确报错 | `hybrid_v2_test` |
| P1-2 | 宽泛异常捕获静默吞错（曾记 31 处） | 收窄至 **27 处**（`docs/ARCHITECTURE.md:257-272` 有逐文件分布），每处必须 `log` + 注释 | 人工 review + 该节基线 |
| P1-3 | `shutdown()` 未加锁且不 join 线程 | 四步 shutdown + `SHUTDOWN_JOIN_TIMEOUT=2.0` 有界 join（`core/session.py:38,540-580`） | `session_test.py`（断言四步顺序 + drain 恰一次） |
| P2-1 | 缓冲区计算 O(分片数) 且高频调用 | `PieceView` 增量连续前缀 + `status(flags)` 免位图 | `pieceview_test.py`（与位图路径对拍） |
| P2-2 | 预览缓存无淘汰策略、磁盘无界增长 | `enforce_preview_limit` LRU + 保留名单 | 见 [10](10-cache-governance.md) |
| P3-1 | 目录穿越（`startswith` 同前缀兄弟目录误判） | `_is_within` 改 `commonpath` + `normcase`（`core/stream_server.py:51`） | `smoke_test`（`/../cacheT_evil/` 必须拒绝） |
| P3-2 | 本地 `.torrent` 预览静默降级 | 显式报错路径 | `local_torrent_test` |
| R-1 | 裸写 `_resolving` 绕过锁 | 走 `*_locked` 族 | `registry_test`（锁探针 4 线程 × 500 轮） |
| R-3 | 锁内调 `handle.status()` | `tasks()` 锁内浅拷贝、出锁派生 | `taskops_test`（R-3 探针） |
| R-6b | `shutdown` 在锁内落盘 | 锁内只取快照、落盘出锁 | `concurrency_test` |
| R-7 | 清理 TOCTOU（取名单→删除窗口） | `keep_dirs` 支持回调、每删前复核 | `close_lag_test` |
| R-10 | 持 `reg.lock` 调 `scheduler.stop()`（锁序边） | 锁内记 `stop_sched`、出锁再停（`core/taskops.py:434-476`） | `concurrency_test §F` AST 检查 |

### 3. 已修复的安卓侧 P0/P1（`full_audit_report_2026-09-29`）

| ID | 问题 | 修复 |
|---|---|---|
| P0（3 条） | 安卓深色模式文字不可读（`okSoft`/`dangerSoft`/`altRow` 深色对比度） | 深色板独立取值，登记豁免 C61-C64 |
| P1 | `keep_fn() or ()` 在名单取用失败时退化为「空名单 → 删光」 | 改保守停手（null → 本轮不删） |
| P1 | 会话随机端口回退第二次 try 缺失 → 裸异常崩启动 | 补二级回退 + 带两级原因重抛（`core/session.py:349-363`） |
| P1 | `drainResume` 只处理焦点任务 | 扩展到非焦点任务 |
| P1 | `writeResumeFromAlert` 跨任务污染 | 按 handle 归属写入 |
| P1 | `StreamServer` 写空闲无看门狗 | 补写空闲看门狗 |

### 4. 已知**未修复**/开放项（截至 2026-10-20）

| 项 | 现状 | 影响 | 依据 |
|---|---|---|---|
| `android/build_release.bat` 路径 bug | `:5` `cd /d "%~dp0"` 进 `android\`，`:6` 仍拼 `android\tools\...` → `can't open file` | 该 bat **跑不通**，必须从仓库根直调 `publish_apk.py` | [18](18-build-test-release.md) / [21](21-runbooks.md) 均有记载 |
| 契约豁免项（C61-C64 等） | 「豁免 ≠ 已对齐」，带登记待办 | 真机回归后可能翻案 | `docs/contract_spec.md:522-533` |
| `mv_*` 临时目录泄漏 | **根因已修**（`test_support.sweep_stale_temp_dirs`，98bb512），但各套件仍各自 `mkdtemp` | 长期运行需靠 24h 阈值清扫 | [20](20-pitfalls.md) §5 |
| mypy 基线 88 errors / 18 files | 未设硬门禁（`plan/mypy_baseline_2026-10-12.md`） | 类型检查不进 CI | REMEDIATION_PLAN Phase 4b |
| `_bootstrap()` 抽取 | ADR-0002 决策③**未实施** | `SessionManager.__init__` 仍偏长 | [25](25-adr-cheatsheet.md) |
| keystore 口令转存 | 用户侧待办 | 丢失则后续发版需换签名（用户需卸载重装） | CHANGELOG |
| `com/example/` 空残留、`statusText.contains("复用既有任务")` 文案耦合、`MainScreen.kt` 模板死代码 | P3 整洁项 | 低风险 | `full_audit_report:60` |

### 5. 契约差异登记（C 编号，`docs/contract_spec.md`）

- **总表**：`docs/contract_spec.md:416`（每条含编号/所属流程/桌面行为/安卓行为/严重度/处置/证据）
- **已修复登记**：`:504`；**豁免登记**：`:522`；**C21 连带说明**：`:535`；**遗留不确定项**：`:475`
- **C21**：`LOOKAHEAD_PIECES=60` 从「点播块数口径」降级为「块数上限」但仍被 `windowPieces` 引用，**常量不许删**
- **C53**：`cache_guard` 安卓无对应，平台性豁免
- **C16/C17**：`.torrent` 新添加口 / `connect_peer` 手动直连，功能集差异

### 6. 版本里程碑（判断「这条修复在哪个版本」）

| 版本 | commit | 关键内容 |
|---|---|---|
| v1.1.0 | 552b705 | 正式 keystore 签名 + Release 三资产链；安卓 versionCode 参数化 + `publish_apk.py` |
| **v1.1.1** | **52e9038**（当前功能基线） | `port_mapping` 双端默认开启（实测裁决）+ 安卓横竖屏/全屏 + UI 进度条重绘 |
| KB 建立 | 98f80ad | 23 章知识库入库 |
| KB 修正 | 71e48b6 | 安卓路径省略号 + `test_support.py` 路径修正 |

> 早于 v1.1.1 的缺陷记录（如 v1.0.0 系列）在 `CHANGELOG.md` 里；本表只留判断用的版本锚点。

## 执行

```
遇到一个疑似缺陷:
1) grep 本表 ID/现象关键词（中文文案也要搜，见 [20](20-pitfalls.md) §3）
2) grep 源码注释里的审计标记：
     grep -rn "审计 2026-09-29" core/ ui/
     grep -rn "plan/11\|R-10\|R-7\|R-6b\|R-3\|R-1" core/ ui/
3) 命中「已修复」→ 查对应防线的测试是否还在跑（回归里是否 SKIP）
4) 命中「未修复」→ 看是不是已登记待办（别当新发现报）
5) 全新 → 按 [20](20-pitfalls.md) 的四段式（现象/根因/修法/为什么测试没覆盖）登记
```

## 验证方式

```bash
# 防线是否真的在跑（不能被 SKIP 掩盖）
.venv/Scripts/python.exe regression_run.py            # 全 SKIP 按失败处理（P0-3 语义）
# 历史 P0 的定点回归
.venv/Scripts/python.exe tests/single_file_test.py    # P0-1
.venv/Scripts/python.exe tests/hybrid_v2_test.py      # P0-2
.venv/Scripts/python.exe tests/smoke_test.py          # P0-3（流服务不喂零数据）
.venv/Scripts/python.exe tests/close_lag_test.py      # P0-4（清理 keep 快照）
.venv/Scripts/python.exe tests/playback_window_test.py # P0-5（字节预算）
.venv/Scripts/python.exe tests/moov_stream_test.py    # P0-6/P0-7（尾窗与渐进）
.venv/Scripts/python.exe tests/qt_stream_open_test.py # P0-7（真播放器开播）
# 源码内审计标记速查
grep -rn "审计 2026-09-29" core/ ui/ | wc -l
```

判据：全部退出码 0 或 2（SKIP 只在依赖缺失时允许，且**全 SKIP 按失败处理**）。

## 不适用条件

- **本章不是缺陷清单的实时真源**：`docs/contract_spec.md:416` 的 C 编号表才是差异权威；三份审计报告是历史快照。
- **审计报告里的行号会漂**：`REVIEW.md` 是 2026-09 的快照，引用它之前要回源码验证（如 P1-2 的「31 处」已变 27 处）。
- **「已修复」不等于「不可回归」**：每条防线都是测试，测试被 SKIP 或删掉就等于没修。
- **安卓与桌面共享 ID 但修复不一定共享**：双轨实现，一端修了另一端可能有同型缺陷（ADR-0004）。

## 复用速查

- 「这个 bug 是不是修过」→ 本表 §1/§2 + `grep "审计 2026-09-29"`
- 「有没有已知未修项」→ §4
- 「这个跨端差异是缺陷还是设计」→ 先查 `docs/contract_spec.md:522` 豁免登记（C 编号）
- 「这条修复在哪个版本」→ §6 版本锚点 + `CHANGELOG.md`
- 「审计报告说的 P1-2 宽泛捕获现在多少」→ **不要引用旧数字**，重跑 `grep -rn "except Exception" core/*.py | wc -l`

## 陷阱

- **引用坏教训的旧数字**：P1-2 从「31 处」→ 27 处（`docs/ARCHITECTURE.md:257` 有官方口径：Wave 0 基线 132 → 收窄至 27，其中 1 处是 `except BaseException`）。
- **把「豁免」当「已验证」**：C61-C64 是「故意不同 + 带待办」，真机回归可能要翻案。
- **审计报告与源码冲突时以源码为准**：报告是时间点快照，源码是现状。用户明确要求「多源交叉校对、回代码实测验证」。
- **`REVIEW.md` 的 P0 全部标「✅ 已修复」**，但那是 2026-09 的状态；修复后新增的回归防护才是不复发的保证。
- **同型缺陷跨端检查**：桌面修了 `startswith` 越权，安卓侧要查 `StreamServer.kt` 有没有同款。
- **`full_audit_report` 的 P0 是安卓深色模式**，与 `REVIEW.md` 的 P0（桌面功能失效）**编号撞车但内容完全不同**——引用时必须带报告名。
