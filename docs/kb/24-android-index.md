# 24 安卓端实现索引（Android Implementation Index）

> 知识单元 ID: `magnet-viewer-24-android-index` ｜ 层: knowledge ｜ 证据: `android/app/src/main/java/com/bitseed/magnetviewer/`（59 个 `.kt`）、`android/app/src/test/`（35 个 `*Test.kt`）、`android/tools/gen_parity_fixtures.py`、`android/ENV.md`、`android/NOTES-libtorrent4j.md`

## 功能名

安卓端（Kotlin + Jetpack Compose + libtorrent4j）**59 个源文件的细粒度索引**：每个包的职责边界、每个类的 1 句职责、对应桌面模块、是否参与 parity 夹具、以及哪些文件直接碰 JNI/SWIG。

[16 安卓端移植](16-android-port.md) 讲的是「**怎么移植/能力边界**」；本章讲的是「**某个功能在哪个文件**」——这是冷启动时要跳转的第一步。

## 生效条件

- 定位「安卓侧某逻辑在哪」（画廊/播放器/调度/任务管理）
- 判断某能力能否移植（先看桌面模块在安卓有无对应，再看 libtorrent4j 有没有绑定）
- 改安卓代码前要确认「这个文件是否被 parity 夹具或单测锁住」
- 跑安卓单测要确认「哪个 Test.kt 覆盖了目标类」

## 子功能

### 1. 包结构与规模（实测 59 个 `.kt`）

| 包 | 文件数 | 职责边界 | 桌面对应 |
|---|---|---|---|
| `com.bitseed.magnetviewer`（根） | 3 | 应用骨架：`MainActivity` / `Navigation` / `NavigationKeys` | `main.py` + `ui/main_window.py` |
| `core/` | 6（含子包） | **跨端纯函数层**（parity 夹具的消费端） | `core/models.py` / `core/scheduler.py` / `core/states.py` / `core/cache_mode.py` |
| `data/` | 11 | 持久化与数据：任务清单/续传/元数据缓存/配额/设置/日志 | `core/persist.py` / `taskstore.py` / `resume.py` / `metacache.py` / `cache_quota.py` / `config.py` / `logutil.py` |
| `engine/` | 17 | **libtorrent4j 直连层**：会话、调度、门控、进度、代理、端口映射 | `core/session.py` / `scheduler.py` / `preview.py` / `pieceview.py` / `proxycheck.py` / `inbound.py` |
| `stream/` | 2 | 本地 HTTP 流服务 | `core/stream_server.py` |
| `ui/` | 15（含子包） | Compose 界面 + 状态逻辑 | `ui/*.py`（15 模块） |
| `theme/` | 4 | 颜色/间距/字号 token | `ui/theme.py` |
| `service/` | 1 | Android 前台服务（灭屏继续下载） | **桌面无对应** |

### 2. 逐类索引

**根（3）**
- `MainActivity.kt` — 唯一 Activity，承载 Compose 导航宿主
- `Navigation.kt` — NavHost 路由表（**桌面无对应**）
- `NavigationKeys.kt` — 路由常量（**桌面无对应**）

**`core/`（6，parity 覆盖重点）**
- `core/model/PieceMap.kt` — 块位图与连续字节换算（⇔ `core/models.py`，**parity：`contiguous_bytes`/`ready_until`/`range_available`**）
- `core/model/ParseResult.kt` — 解析结果数据类（⇔ `core/models.py`）
- `core/model/TorrentFile.kt` — 文件条目（⇔ `core/models.py`）
- `core/sched/PreviewPlan.kt` — 播放窗口计划（⇔ `scheduler.window_pieces`/`tail_*`，**parity 四组**）
- `core/states/TaskStates.kt` — 任务状态常量 + tracker 列表（⇔ `core/states.py`，**parity：`state_constants`/`bootstrap_trackers`/`fallback_trackers`/`download_states`**）
- `core/http/HttpRange.kt` — HTTP Range 解析（⇔ `stream_server` 的 Range 语义）

**`data/`（11）**
- `TaskStore.kt` — 任务清单读写（⇔ `core/taskstore.py`，原子写 + `shared/task-schema.json` 约束）
- `TaskOps.kt` — 任务 CRUD/转正/移除（⇔ `core/taskops.py`）
- `ResumeStore.kt` — fastresume 编解码（⇔ `core/resume.py`）
- `RestorePlan.kt` — 启动恢复决策（⇔ `persist.restore_task`）
- `MetaCache.kt` — `.meta` 元数据缓存（⇔ `core/metacache.py`）
- `CacheQuota.kt` — 配额 LRU（⇔ `core/cache_quota.py`）
- `SettingsStore.kt` — DataStore 设置持久化（⇔ `core/config.py`，14 键见 [23](23-config-registry.md)）
- `MagnetStorage.kt` — 输入历史/磁力链文本存储（⇔ `RECENT_LIMIT` 那套）
- `DataRepository.kt` — 数据层聚合门面
- `AppLog.kt` — 日志（⇔ `core/logutil.py`）
- `MiniJson.kt` — 极简 JSON（⇔ 标准库，任务清单解析）

**`engine/`（17，**直接碰 libtorrent4j / SWIG**）**
- `BtEngine.kt` — libtorrent4j 会话创建/生命周期（⇔ `core/session.py SessionCore`）
- `ProxySwig.kt` / `ProxyConfig.kt` — SWIG 代理设置 + 配置映射（⇔ `lt_proxy_settings`，**parity：`lt_proxy_settings` 17 条**）
- `HandleAccess.kt` — 句柄访问封装（防并发失效）
- `PreviewHandleOps.kt` — 预览句柄操作
- `PreviewScheduler.kt` — 预览调度（⇔ `core/scheduler.py`）
- `PreviewGate.kt` — 开播门控（⇔ `gate_snapshot`）
- `PieceView.kt` — 块可用性视图（⇔ `core/pieceview.py`）
- `EngineTuning.kt` — 吞吐参数（⇔ `THROUGHPUT_SETTINGS`/`PEER_DISCOVERY_SETTINGS`）
- `RateLimit.kt` — 限速热更新（⇔ `apply_rate_limit`）
- `PortMapping.kt` — UPnP/NAT-PMP（⇔ `apply_port_mapping`）
- `TrackerPush.kt` — tracker 注入（⇔ `BOOTSTRAP_TRACKERS` 注入）
- `ProxyProbe.kt` — 代理自检（⇔ `core/proxycheck.py`）
- `StallWatch.kt` — 停滞判定（⇔ `STALL_POLLS`）
- `TaskProgress.kt` — 进度派生（⇔ `tasks()` 派生字段）
- `FileReadings.kt` — 文件级读取
- `EngineActivity.kt` — 引擎活动状态
- `PreviewPlan.kt` 对应物在 `core/sched/`

**`stream/`（2）**
- `StreamServer.kt` — 本地 Range 流服务（⇔ `core/stream_server.py`；超时链常量在 `:704,731,743`）
- `PieceSource.kt` — 流服务的块数据源

**`ui/`（15）**
- `magnet/MagnetScreen.kt` — 主界面（文件树/播放器/进度）
- `magnet/MagnetViewModel.kt` — 主界面状态
- `magnet/MagnetStatusLogic.kt` — 状态文案/门控派生（纯净逻辑，可单测；消费端超时 `:861-862`）
- `magnet/EmptyState.kt` — 空态
- `settings/SettingsScreen.kt` — 设置页（⇔ `ui/settings_dialog.py`）
- `gallery/GalleryScreen.kt` / `GalleryLogic.kt` — 画廊（⇔ `ui/gallery.py`）
- `main/MainScreen.kt` / `MainScreenViewModel.kt` — 任务列表主页
- `components/TaskCard.kt` / `TaskCardLogic.kt` — 任务卡片 + 逻辑
- `components/DeleteConfirmSheet.kt` / `DeleteConfirmLogic.kt` — 删除确认
- `components/StallBanner.kt` — 停滞提示

**`theme/`（4）**
- `Theme.kt` / `Color.kt` / `Spacing.kt` / `Type.kt` — token 体系（⇔ `ui/theme.py` 的 17+4 色键与 SP/FS/R 常量；**数值故意与桌面不同，属豁免 C61-C64**）

**`service/`（1）**
- `DownloadService.kt` — `dataSync` 前台服务（灭屏继续下载；**桌面无对应**，验收口径「灭屏 60s 内字节仍增长 + FGS 存活」）

### 3. 单测映射（35 个 `*Test.kt`）

| 测试类 | 被测目标 |
|---|---|
| `DesktopParitySelfCheckTest.kt` | **跨端夹具消费端**（10 个 `@Test`，读 `parity/parity.json` 的 14 组） |
| `PieceMapTest` / `PreviewPlanTest` / `PreviewGateTest` / `PieceViewTest` | `core/model/PieceMap`、`core/sched/PreviewPlan`、`engine/PreviewGate`、`engine/PieceView` |
| `StreamServerTest` / `PreviewControlTest` | `stream/StreamServer`、预览控制 |
| `TaskStoreTest` / `TaskOpsTest` / `ResumeStoreTest` / `RestorePlanTest` / `MetaCacheTest` / `CacheQuotaTest` / `CacheQuotaStartupGuardTest` / `EmptySourceDirCleanupTest` | `data/*` 各模块 |
| `SettingsStoreTest` | `data/SettingsStore`（14 键读写） |
| `EngineTuningTest` / `RateLimitTest` / `PortMappingTest` / `HandleAccessTest` / `ProxyMappingTest` / `ProxyProbeTest` / `TrackerPushTest` / `TrackerFallbackTest` / `StallWatchTest` / `TaskProgressTest` / `EngineActivityTest` | `engine/*` |
| `MagnetStatusLogicTest` / `MainScreenViewModelTest` / `GalleryLogicTest` / `GallerySwitchTest` / `TaskCardLogicTest` / `DeleteConfirmLogicTest` | `ui/*` 纯逻辑 |
| `MiniJsonTest` / `AppLogTest` | 工具类 |

**规模口径**：35 个 `*Test.kt`；`@Test` 方法数实测 **364**（文档中「324+」「33 类」是历史口径，引用前重数）。JVM 单测命令见 [18](18-build-test-release.md)。

### 4. 能力缺口登记（libtorrent4j 2.1.0-39 未绑定）

| 桌面能力 | 安卓状态 | 依据 |
|---|---|---|
| `load_state`（`.dht_state` 读回） | **未移植**（存得下读不回） | `android/NOTES-libtorrent4j.md`；ADR-0004 |
| `cache_size` | 未绑定 | 同上，配额改走目录统计 |
| `ti.trackers()` | 未绑定 | tracker 列表走自维护 |
| `cache_guard`（高风险目录拒绝/受管标记） | **无对应**（平台性豁免 C53） | 安卓用私有目录，无用户可选路径 |
| `connect_peer` 手动直连 | 无（差异 C17） | |
| `.torrent` 新添加口 | 无（差异 C16） | |

## 执行

```
定位一个安卓功能（三步）:
1) 按职责猜包：跨端纯函数 → core/；持久化/设置 → data/；碰 libtorrent → engine/
                HTTP 服务 → stream/；界面 → ui/；颜色字号 → theme/
2) 打开该包的索引行（上表），拿「桌面对应模块」反查桌面实现 → 对照语义
3) 查该文件是否被锁：
     - core/ 与 parity 相关 → 改前先改桌面 + 重新生成夹具（[17](17-parity-contract.md)）
     - 有 *Test.kt          → 改完跑 testDebugUnitTest
     - theme/ 数值         → 属豁免（C61-C64），改了不该触发夹具变更

跑单测（本机）:
  cd android && %LOCALAPPDATA%\Android\tools\gradle-9.1.0\bin\gradle.bat :app:testDebugUnitTest --no-daemon
  （CI Linux 才用 ./gradlew；本机用 wrapper 会 ClassNotFoundException: GradleWrapperMain）
```

## 验证方式

```bash
# 安卓 JVM 单测全量（期望 364 用例全绿）
cd android && "$LOCALAPPDATA/Android/tools/gradle-9.1.0/bin/gradle.bat" :app:testDebugUnitTest --no-daemon --stacktrace

# parity 夹具一致性（桌面 → 夹具 → 安卓消费端）
.venv/Scripts/python.exe android/tools/gen_parity_fixtures.py --check    # 期望 PARITY OK

# 包规模速查（确认索引没过时）
find android/app/src/main -name '*.kt' | wc -l        # 期望 59
find android/app/src/test -name '*Test.kt' | wc -l    # 期望 35

# 属性计数
grep -rc "@Test" android/app/src/test --include=*.kt | awk -F: '{s+=$2} END {print s}'
```

判据：单测全绿；`PARITY OK`；两个计数与本章一致（不一致说明安卓树变了，本章要回改）。

## 不适用条件

- **本章不替代 [16](16-android-port.md)**：16 讲移植策略与能力边界（为什么某些能力不做），本章讲文件定位。
- **不覆盖 `android/build/` 与 `android/tools/`**：构建产物与脚本，见 [18](18-build-test-release.md) 与 [21](21-runbooks.md)。
- **包内文件数会变**：加/删 `.kt` 必须同步本章索引（否则冷启动按旧表定位会扑空）。
- **`ui/` 下无根级 `.kt`**：Compose 界面全在子包（`ui/magnet`、`ui/main`、`ui/gallery`、`ui/settings`、`ui/components`）。

## 复用速查

- 「安卓侧 XXX 逻辑在哪」→ 按职责查 §2 索引，或 `find android -name '*.kt' | xargs grep -ln "关键词"`
- 「这个能力安卓能做吗」→ 先查 §4 能力缺口；再查 [16](16-android-port.md) 的移植判断表
- 「改了这个安卓文件会不会红」→ 三个判据：是否在 parity 组内 / 有没有对应 `*Test.kt` / 是否 `theme/` 数值（豁免）
- 「安卓设置有哪些键」→ [23](23-config-registry.md) §4
- 「安卓超时/门控常量多少」→ [19](19-perf-timeout-diagnosis.md) 的双端对照表

## 陷阱

- **不要在安卓侧「顺手对齐」桌面**：双轨是 ADR-0004 的既定决策，代码不共享，只有**行为契约**与**纯函数夹具**必须一致；UI 数值（深色板/令牌/圆角字号）是**明确豁免**。
- **`gen_parity_fixtures.py:9` 的消费端类名是旧名**（写 `ParityFixturesTest`），实际是 `DesktopParitySelfCheckTest.kt`；按旧名过滤 `--tests '*ParityFixturesTest'` 会 **0 用例静默通过**。
- **本机必须用 `gradle.bat` 不用 `./gradlew`**：MSYS 把 `/c/...` 传给 java.exe → `ClassNotFoundException: GradleWrapperMain`。
- **`--rerun-tasks` 被沙箱挡**：本机一律 `--no-build-cache`。
- **`keystore` / `keystore.properties` / `local.properties` 不入库**：`android/README.md` 与 `ENV.md` 有说明，别当泄漏处理，也别删。
- **`engine/` 里 7 个文件直连 SWIG**：改它们要同时看 `NOTES-libtorrent4j.md` 的绑定缺口，否则会在「桌面有 API、安卓没有」处撞墙。
