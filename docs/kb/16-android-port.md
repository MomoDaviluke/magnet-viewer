# 16 安卓端移植

> 知识单元 ID: magnet-viewer-16-android-port ｜ 层: knowledge ｜ 证据: `docs/ARCHITECTURE.md:283-304`、`android/app/src/main/java/com/bitseed/magnetviewer/engine/BtEngine.kt:216`、`android/README.md:1-114`、`.workbuddy/memory/MEMORY.md:31-35`

# 功能名
安卓端是把桌面「磁力链解析 + 边下边播 + 下载管理」重写为 Kotlin + Jetpack Compose 的原生 App：
**桌面是行为参照，安卓是移植端**，两端不做代码共享，靠行为契约 + 跨语言对拍夹具保一致（见 [17](17-parity-contract.md)）。
规模实测：`android/app/src/main/java/com/bitseed/magnetviewer/` 下 **59 个 `.kt`**
（engine 17、ui 14、data 11、core 7、theme 4、stream 2、service 1、根目录 3）。

# 生效条件
- 工具链：`JAVA_HOME=$LOCALAPPDATA/Android/jdk-21/jdk-21.0.12.1+1`（**两层目录**，见 `android/README.md:41`），
  `ANDROID_HOME=$LOCALAPPDATA/Android/Sdk`；构建用
  `$LOCALAPPDATA/Android/tools/gradle-9.1.0/bin/gradle.bat`（**不在仓库内**；仓库内只有
  `android/gradle/wrapper/` 的 9.1.0 声明与 `gradlew`/`gradlew.bat`）。
  本机**不要**用 `./gradlew`：bash 版 wrapper 把 MSYS 路径喂给 Windows `java.exe`，报
  `ClassNotFoundException: GradleWrapperMain`；CI（Linux）才用 wrapper。
- SDK：`compileSdk = 36`、`minSdk = 28`、`targetSdk = 36`（`android/app/build.gradle.kts:47,50,51`）。
- release 构建：需 `android/app/keystore.properties`（`build.gradle.kts:14` 读取）；文件缺失时
  `signingConfigs` 整段不注册（`:63-64`），release 退化成未签名包而**不让构建红** —— 对 CI 正确、对交付是陷阱。
- 能力前提：libtorrent4j 2.1.0-39 的绑定面（见「不适用条件」）；缺一项就不能照桌面方式移植。

# 子功能
- 外部链接由 IncomingLinkBus 保留一个待确认项，MagnetScreen 确认后才调用 resolveConfirmedLink。种子导入限制为 8 MiB，临时文件原子改名。FileProvider 只分享 magnet/cache 下的 downloads、.preview 文件。
- 代理配置先于任务恢复。libtorrent4j 2.1.0-39 未暴露 force_proxy。sessionProxy 与 ProxySwig 显式配置节点、Tracker 和主机名代理、匿名模式，关闭入站 TCP/uTP、DHT、LSD 和端口映射。探活失败保留代理并告警。
- **五层单向依赖**：`ui/`（Compose 屏 + ViewModel）→ `engine/`（BtEngine 会话/注册表/调度）→
  `stream/`（StreamServer）→ `data/`（存储/配额/设置/日志）→ `core/`（模型/状态/HTTP/调度计划纯逻辑）。
  纯逻辑层不碰 libtorrent4j，故 JVM 可测（`docs/ARCHITECTURE.md:283-287`）。
- **双端对应表**：`engine/BtEngine.kt` ↔ 桌面 `core/session.py`+`fetcher.py`+`registry.py` 三合一；
  `engine/PreviewScheduler.kt` ↔ `core/scheduler.py`；`engine/PieceView.kt` ↔ `core/pieceview.py`；
  `stream/StreamServer.kt` ↔ `core/stream_server.py`；`data/TaskOps.kt` ↔ `core/taskops.py`；
  `data/TaskStore.kt`/`ResumeStore.kt`/`MetaCache.kt` ↔ `core/taskstore.py`/`resume.py`/`metacache.py`；
  `data/CacheQuota.kt` ↔ `core/cache_quota.py`；`data/SettingsStore.kt` ↔ `core/config.py`（DataStore 替代 QSettings）；
  `data/AppLog.kt` ↔ `core/logutil.py`；`core/states/TaskStates.kt` ↔ `core/states.py`；
  `core/CacheMode.kt` ↔ `core/cache_mode.py`；`theme/*` ↔ `ui/theme.py`；`service/DownloadService.kt` 安卓特有
  （`docs/ARCHITECTURE.md:289-304`）。
- **多任务注册表**：`taskMap: LinkedHashMap<String, EngineTask>`（`engine/BtEngine.kt:274`）+ `taskLock`
  （`:273`）+ `taskAliases`（`:277`，混合种子 v2 截断哈希路由）；`EngineTask` 的 `handle`/`result`/`metaStartedMs`
  三个 `@Volatile`（`:187-191`）；`taskSeq: AtomicInteger`（`:289`）防 `tempTaskKey()` 与注册路径并发撞号。
- **会话与热更新**：`class BtEngine(private val listener: Listener) : EngineControl`（`engine/BtEngine.kt:216`）；
  `ensureStarted()` 挂 `@Synchronized`（`:483-484`，审计 2026-09-29 修正注解错位）；热更新入口
  `applyProxy`（`:2562`）、`applyPortMapping`（`:2608`）、`applyExtraTrackers`（`:2646`）、
  `setPreviewCacheMode`（`:2738`）、`applyRateLimit`（`:2671`）、`applyMetadataTimeout`（`:2722`）。
- **前台服务**：`class DownloadService : Service()`（`service/DownloadService.kt:40`），
  `android:foregroundServiceType="dataSync"`（`android/app/src/main/AndroidManifest.xml:43`），灭屏继续下载；
  只在 `transferActive` 时持 `PARTIAL_WAKE_LOCK`（`DownloadService.kt:33` 纪律、`:263` `newWakeLock`）；
  必须实现 `onTimeout`（`:132,140`）—— Android 15+ `dataSync` 6h/24h 累计上限到达即优雅暂停并自退（`:35-36,146`）。
- **发布链**：版本参数化 `-PappVersionName`/`-PappVersionCode`（`android/app/build.gradle.kts:52-56`，
  缺省 versionName `"1.0"`、versionCode `1`）；`android/tools/publish_apk.py` 四步 =
  gradle 正式签名构建 → `release_check.py` 硬门禁 → 刷 `dist/` → `curl` 上传 Release；
  `android/build_release.bat <版本号> <tag>` 封装为一条命令。

# 执行
```
gradle.bat :app:testDebugUnitTest
gradle.bat :app:assembleRelease -PappVersionName=.. -PappVersionCode=..
  → android/tools/publish_apk.py
       S1 构建（正式签名取自 app/keystore.properties；versionCode 缺省 = git rev-list --count HEAD）
       S2 门禁 release_check.py（不带 --allow-dev-cert，任一 FAIL 即中止）
           R0 APK 存在 / R1 签名者恰好 1 个且非开发凭据（MagnetViewer Dev）
           R2 zipalign -c -P 16 16KB 页对齐 / R3 lib/ 只含 arm64-v8a / R4 sha256+字节数
       S3 刷 dist/MagnetViewer-<ver>-android-arm64.apk（打印 sha256）
       S4 curl POST 上传（同名资产先删后传，可重跑）
```
运行时主链（与桌面同形）：`addMagnet`（`engine/BtEngine.kt:710`）→ `parseMagnetUri` →
`setSavePath(<cache>/.preview/<ih>)` → 无 `tr=` 时 `setTrackers(trackersFor(lastExtraTrackers))` →
`setFlags(UPLOAD_MODE | DEFAULT_DONT_DOWNLOAD)`（`:764`，只拿元数据、不下载本体）→
元数据缓存命中则 `alignParamsToTorrentInfo`（`:895` `setTorrentInfo` + `:897` `setInfoHashes` **同设**）→
注入失败摘缓存退基线重试 → `onMetadataReceived`（`:1060-1061`，`@Synchronized`）→
info 段经 `ti.swig().get_info_section()` 逐字节 `at(i)` 提取（`:912`）→ 落盘投递到锁外串行执行器
`metaCacheWriter`（`:296`）→ 预览调度 → `StreamServer`（仅 127.0.0.1 + `?t=` token）。

确切常量：`METADATA_TIMEOUT_SECONDS = 90`（`android/app/src/main/java/com/bitseed/magnetviewer/core/states/TaskStates.kt:77`）；
`DEFAULT_WAIT_TIMEOUT_MS = 20_000`、`DEFAULT_POLL_MS = 50`、`DEFAULT_DEMAND_RENEW_MS = 2_000`、
`DEFAULT_PROGRESSIVE_MIN_BYTES = 256KB`、`DEFAULT_QUEUE_CAPACITY = 16`、`READ_TIMEOUT_MS = 15_000`、
`WRITE_IDLE_TIMEOUT_MS = 60_000`、`STALL_POLLS = 10`（`stream/StreamServer.kt:704-744`）；
播放器读超时 `STREAM_READ_TIMEOUT_MS = 25_000`（`android/app/src/main/java/com/bitseed/magnetviewer/ui/magnet/MagnetScreen.kt:862`，**必须 > 服务端 20s**）；
开播门控 `PREVIEW_GATE_TIMEOUT_MS = 60_000` + `PREVIEW_GATE_CONTIG_BYTES = 1MB`（`engine/PreviewGate.kt:19,22`）；
`RESUME_SWEEP_INTERVAL_MS = 60_000`（`engine/BtEngine.kt:3035`）；退出 drain 预算 3000ms（`:593`）。

# 验证方式
```bash
export JAVA_HOME="$LOCALAPPDATA/Android/jdk-21/jdk-21.0.12.1+1"
export ANDROID_HOME="$LOCALAPPDATA/Android/Sdk"
G="$LOCALAPPDATA/Android/tools/gradle-9.1.0/bin/gradle.bat"
(cd android && "$G" :app:testDebugUnitTest --no-build-cache)  # 期望 364 用例全绿
(cd android && "$G" :app:assembleDebug)                       # arm64-v8a + x86_64
python android/tools/release_check.py --self-test           # 内置自检，不需 SDK/APK
python android/tools/release_check.py                       # 门禁，退出码 0/1/2
.venv/Scripts/python.exe android/tools/gen_parity_fixtures.py --check   # 夹具与桌面 core/ 一致
```
判据：单测 0 失败；`release_check` 退出码 0（**2 = 缺 `apksigner`/`zipalign`，跳过 ≠ 通过**）；
夹具 `--check` 打印 `PARITY OK` 且退出 0（**必须用仓库 `.venv` 的 Python**：脚本 import `core.config` →
PySide6，系统 python 直接 `ModuleNotFoundError: No module named 'PySide6'`）；`assembleRelease` 产物 `lib/` 仅 `arm64-v8a`。
**别加 `--rerun-tasks`**：本机沙箱会挡，加 `--no-build-cache` 绕过（不是编译错误）。

# 不适用条件
- **libtorrent4j 2.1.0-39 未绑定的能力**（`.workbuddy/memory/MEMORY.md:34`，javap 复核）：无 `load_state` →
  不做 `.dht_state` 持久化（P-4）；无 `cache_size`（桌面设 4096≈64MB，缺席已登记在 `engine/EngineTuning.kt` 头注）；
  `ti.trackers()` 未绑 → 安卓写出的 `.meta` **不带 tracker**。句柄侧 `trackers()`/`addTracker`/`replaceTrackers`
  已绑（`engine/TrackerPush.kt:15` javap 清单为证）。
- **有意不移植**：`listen_interface`（安卓单一活动网络，收益/复杂度不成比例）；`ProxyProbe.kt` 早已存在
  （探活失败直接回退直连，比桌面更彻底），**别重复移植**；桌面 `core/cache_guard.py` 的缓存目录守卫
  （安卓缓存固定私有、不可配，登记为平台性豁免 C53）。
- **存储位置例外**：用应用内部存储而非 `getExternalFilesDir` —— 外部专属目录在 Android 16 模拟器上触发
  MediaProvider 自身 SIGABRT 并连带杀掉本应用（`android/README.md` 落盘布局节）。
- **release 混淆**：R8 开启 + 仅 `arm64-v8a`，类名 grep 不可靠；验证走 `mapping.txt` 行号帧 + dex 字符串常量。

## 复用速查
- 判断「某桌面能力能不能移植」→ 先查 libtorrent4j 绑定面（`engine/TrackerPush.kt:15` 是 javap 清单样板），再查
  `.workbuddy/memory/MEMORY.md:31-35` 的不可做/已补清单。
- 加一个跨端纯函数 → 放 `core/`（不 import libtorrent4j），并进 parity 夹具（见 [17](17-parity-contract.md)）。
- 找安卓某能力落点 → 本章「子功能」的双端对应表；找句柄纪律 → `engine/PreviewHandleOps.kt`（`guarded` 包装）。
- 发版流程与门禁判据 → 本章「执行」S1–S4 + `android/README.md` 发布前门禁节。
- 构建环境踩坑 → 本章「陷阱」前三条。

## 陷阱
- **`build_release.bat` 脚本路径可疑**（实测核验）：`cd /d "%~dp0"` 先进入 `android/`，随后调
  `android\tools\publish_apk.py`，实际解析成 `android/android/tools/publish_apk.py` —— 该目录**不存在**，
  一条命令发版会直接找不到脚本。发版前先确认入口（从仓库根跑 `python android/tools/publish_apk.py`）。
- **`android/README.md` 的「JVM 单测 297 个」已过时**：实测 `android/app/src/test` 下 35 个测试类、**364** 个
  `@Test`（与 `docs/contract_spec.md` A5c 记录的 364 用例一致）。引用计数前先实测。
- **`--rerun-tasks` 被沙箱挡**不是编译错误：换 `--no-build-cache`；误判会白查半天依赖。
- **`ti.trackers()` 未绑 ≠ tracker 全不可用**：句柄侧已绑；但 `.meta` 缓存不带 tracker，跨端读缓存时别指望有。
- **注入必须 `setTorrentInfo` + `setInfoHashes` 同设**：只设一个 → `mismatching info-hash`；且缓存只许加速，
  注入失败必须摘缓存退基线重试，绝不能让「本来能解析」变成失败。
- **绝不用 `replaceTrackers`**：整体替换会抹掉磁力链自带的 `tr=`；只做加法（`addTracker` + 按 URL 去重），
  副作用是关开关不会移除已追加条目 —— 文案必须如实说明（`engine/TrackerPush.kt:19-24`）。
