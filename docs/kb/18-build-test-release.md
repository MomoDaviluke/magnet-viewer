# 18 构建·测试·发布

> 知识单元 ID: `magnet-viewer-18-build-test-release` ｜ 层: knowledge ｜ 证据: `regression_run.py:40-78,87,93,113-120`、`tests/contract_check.py:84-95,149,334,478,591`、`coverage_run.py:26`、`.coveragerc`、`build.bat`、`start.bat`、`magnet-viewer.spec:65,92-97,123`、`tests/pack_check.py:22-48,74-108`、`.github/workflows/ci.yml:27-52`、`android.yml:38-92`、`release.yml:40-71`、`android/tools/release_check.py:48,155-214`、`android/tools/publish_apk.py:122-170`、`reg_contract_check.log`、`cov_ff_unify.log`

# 功能名

从「源码可跑」到「三资产可下载」的完整流水线：**27 套回归 → 208 项契约自检 → 覆盖率报告 →
桌面 onedir 打包与瘦身 → CI 三工作流 → 安卓 arm64 APK 构建与 Release 补挂**。它是一组
**判据 + 计数 + 退出码**，不是一次性脚本；任何一环的计数变化（套数、项数、体积、ABI）都是需要解释的信号。
核心事实先行：回归 27 套约 5 分钟、契约 208 项秒级、覆盖率实测 81%（CI 门禁 70%）、
桌面体积 147MB→103MB、Release 恒为三资产、APK 门禁 R0–R4 五关。

# 生效条件

- 桌面侧：仓库根目录有 `.venv/Scripts/python.exe`（Python 3.13，本机实测 3.13.14）；
  回归/覆盖率**必须**用这个解释器（managed Python 缺 libtorrent，会假失败）。
- 打包侧：Windows x64 + `pyinstaller==6.22.2`（`release.yml:43` 固定该版本），交叉打包不支持。
- CI 侧：`push main` 或 PR 触发 `ci.yml`；`push tag v*` 触发 `release.yml`；
  `android/**` 变更触发 `android.yml`。
- 安卓侧：`JAVA_HOME=%LOCALAPPDATA%\Android\jdk-21\jdk-21.0.12.1+1`、`ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk`、
  `gradle.bat`（`gradle-9.1.0\bin\`）；**不用 `./gradlew`**（MSYS 路径 `/c/...` 传给 java.exe →
  `ClassNotFoundException: GradleWrapperMain`，wrapper 只留给 CI Linux）。
- 发版侧：`android/magnetviewer-release.jks` + `android/app/keystore.properties` 就位（均 gitignored，
  **不入库**；缺失时 `build.gradle.kts` 静默退化为未签名包，由门禁 R1 拦截）；目标 tag 已推送。

# 子功能

## 1. 27 套回归（`regression_run.py`）

`SUITES`（`:40-78`）恰好 **27 项**：contract_check / theme_check / persist_test / session_test /
registry_test / taskops_test / resolver_test / preview_test / playback_window_test / smoke_test /
local_magnet_test / local_torrent_test / single_file_test / hybrid_v2_test / gui_feature_test /
moov_stream_test / qt_stream_open_test / download_mgr_test / cache_mode_e2e_test / close_lag_test /
perf_cache_test / wait_timeout_test / pieceview_test / throughput_test / concurrency_test /
inbound_test / proxycheck_test。

- `:113` 按**名字前缀**过滤：`filt = [s for s in SUITES if not sys.argv[1:] or s.startswith(sys.argv[1])]`；
  未匹配打印「未匹配到测试」并 `return 1`（`:115`）。`:87 run_one()` 逐套 `subprocess` 拉起新解释器，
  日志落 `reg_<suite>.log`；`:93` 强制 `PYTHONUTF8=1` / `PYTHONIOENCODING=utf-8`（否则 `−` 等字符触发
  UnicodeEncodeError 秒杀整套）。退出码 0=PASS / 1=FAIL / 2=SKIP；**全 SKIP 按失败处理**
  （`len(skipped)==len(results)` → `return 1`，REVIEW-2026-09 P0-3 修正：旧逻辑全 SKIP 也打印「回归全绿」）。
  末尾 `=== 回归全绿（契约未破）===`。全量约 5 分钟；最慢 `download_mgr_test` 约 118–127s；
  `qt_stream_open_test` 本机实跑 PASS 41.9s。

## 2. 契约自检 208 项（`tests/contract_check.py`）

`:84 main()` 分 7 段：`[1]` SessionManager 公开方法签名 23 项 → `[2]` 3 个属性 →
`[3]` 9 项实例兼容属性 → `[4]` 多模块签名 → `[5]` 4 个 Protocol 满足性 →
`[6]` `register_config_key`/validator（临时键测后即删）→ `[7]` `ui.theme` 注册表。
关键防线：`:149` R-4「`ui/main_window.py` 无私有成员直写」、`:334` TaskRecord 字段集 13 项、
`:478` `cache_guard.CACHE_MARKER == ".magnet_viewer_cache"`；失败时 `:591` 提示同步 `contract_snapshot.md`。
秒级、**不启会话**，改 `PreviewScheduler` / `SessionManager` 签名必被拦。

## 3. 覆盖率（`coverage_run.py` + `.coveragerc`）
`:26 FAST` 8 套（contract/persist/session/registry/taskops/resolver/preview/smoke，秒级）；
`coverage_run.py full` 复用 `from regression_run import SUITES` 跑满 27 套。各进程写
`.coverage.<host>.<pid>` 分片后 combine（`.coveragerc`：`source=core,ui`、`parallel=true`、
`branch=true`、`omit=main.py`）。**本地只报告不设门禁**，`--fail-under=70` 只在 CI。
实测（`cov_ff_unify.log`，27 文件）`TOTAL 6593 stmts / 1101 miss / 81%`；分模块 registry 98% /
session 94% / preview 93% / persist 91% / models 90% / resolver 89% / fetcher 78%。

## 4. 桌面打包与瘦身（`build.bat` + `magnet-viewer.spec` + `tests/pack_check.py`）

`build.bat` 三段：`1/3` 手工 `rmdir /s /q` 掉 `build\magnet-viewer` 与 `dist\MagnetViewer` → `2/3`
`-m PyInstaller --noconfirm magnet-viewer.spec` → `3/3` `tests\pack_check.py`（`exit /b %errorlevel%`）。
**不用 `--clean`**：它一次删 >50 缓存文件被安全删除守卫拦成 exit 1，手工删目录等价。
`magnet-viewer.spec:65` excludes 砍 tkinter/pytest/IPython + QtQml/QtQuick/QtPdf 全家；`:92-97` 瘦身黑名单 5 项：
`DROP_BIN_EXACT={"opengl32sw.dll"}`、`DROP_BIN_PREFIX=("Qt6Qml","Qt6Quick","QtQml","QtQuick","Qt6Pdf","QtPdf")`、
`DROP_DATA_PREFIX=("PySide6/translations/","PySide6/qml/")`；`:123 MUST_KEEP` 8 个 DLL 构建期兜底（误删即 `SystemExit`）。
体积 **147MB → 103MB**（本机实测 102.9MB）。`tests/pack_check.py:26 REQUIRED` 10 项、`:41 SLIMMED` 4 项告警、
`:48 WARN_SIZE_MB=130`（瘦身失效哨兵，超阈只 WARN 不 FAIL）。onedir + windowed，**不压 UPX**（杀软误报头号诱因）。
onefile 走 `magnet-viewer-onefile.spec`（约 44–60MB，本机 `dist/MagnetViewer.exe` 43MB）。

## 5. CI 三工作流（`.github/workflows/`）

- `ci.yml`（Regression，windows-latest，30min）：`:27` `pip install -r requirements.lock imageio-ffmpeg coverage==7.16.0`
  → `:29-30` `python regression_run.py` → `:32-40` `python coverage_run.py full` + `python -m coverage report --fail-under=70`
  → `:42-52` 上传 `reg_*.log`（`if: always()` + `continue-on-error: true`，上传失败只警告）。
  全局 env `PYTHONUTF8=1`/`PYTHONIOENCODING=utf-8`（runner locale 是 cp1252，不设则中文 print 直接崩）。
- `android.yml`（ubuntu，45min）：temurin 21 → `:48-49` `yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses`
  （`setup-android@v3` 在 2026-10 runner 必红两次实证：镜像新增 Android XR 许可证触发交互复核）
  → `:59-63` `./gradlew :app:testDebugUnitTest` + `assembleDebug`（**CI 里用 wrapper**）→ 传 debug APK；
  另有 parity job：`pip install -r requirements.txt` → `python android/tools/gen_parity_fixtures.py --check`。
- `release.yml`（windows，60min，`push tags v*`）：`:45-46` onefile 构建 → `:48-51` onedir 打 zip →
  `:53-56` 重命名 `MagnetViewer-${tag}-win64.exe` → `:58-` softprops/action-gh-release 挂两件；
  `workflow_dispatch` 只上传 artifact 不建 Release。

## 6. 安卓构建与发版链

设计入口是 `android/build_release.bat <version-name> <tag>`（本应转发 `..\.venv\Scripts\python.exe
android\tools\publish_apk.py`），但现版 `:5` 先 `cd /d "%~dp0"` 进 `android\`、`:6` 仍拼 `android\tools\publish_apk.py`，
实际找 `android\android\tools\publish_apk.py` → 实测 `can't open file`；**现行可用入口是在仓库根目录直调** `publish_apk.py`。
`publish_apk.py` 四步（`:140-170`）：S1 `gradle.bat :app:assembleRelease --no-build-cache
-PappVersionName=<v> -PappVersionCode=<n>`（versionCode 缺省 `git rev-list --count HEAD`）→
S2 `release_check.py`（**无 `--allow-dev-cert`**，红了打印「禁止发布」直接中止）→ S3 拷到
`dist/MagnetViewer-<ver>-android-arm64.apk` 并打印 sha256 → S4 `git credential fill` 取 token、
查 `releases/tags/<tag>`（非 200 提示「先推 tag」）、**curl + `Content-Type: application/octet-stream`**
上传（urllib 实测 415×3），同名资产先删后传故可重跑。
`release_check.py` 五关：R0 存在 / R1 签名（`apksigner verify` **恰好 1 个签名者**、DN 不得含
`DEV_CERT_MARKERS=("MagnetViewer Dev",)`，`:48`）/ R2 16KB 页对齐（`zipalign -c -P 16`，2027-02-01 起
Play 对 targetSdk 35+ 强制）/ R3 ABI 只许 `arm64-v8a` / R4 sha256+字节数对账。
JVM 单测文档记 33 类 / 324+ 用例（现仓 35 个 `*Test.kt`、364 个 `@Test`）。
版本事实：v1.0.0 被 09-10 占用 → 顺延 **v1.1.0（552b705）→ v1.1.1（52e9038，当前 HEAD）**。

# 执行

```bat
:: 桌面全量回归（约 5 分钟）/ 单套（名字前缀过滤）
.venv\Scripts\python.exe regression_run.py
.venv\Scripts\python.exe regression_run.py smoke

:: 契约自检（秒级，不启会话）
.venv\Scripts\python.exe tests\contract_check.py

:: 覆盖率（快速集 / 全量 27 套）+ 本地试跑 CI 门禁
.venv\Scripts\python.exe coverage_run.py
.venv\Scripts\python.exe coverage_run.py full
.venv\Scripts\python.exe -m coverage report --fail-under=70

:: 桌面打包（清旧产物 → PyInstaller → 自检）
build.bat

:: onefile（手动，无自检，pack_check 只认 onedir）
.venv\Scripts\python.exe -m PyInstaller --noconfirm magnet-viewer-onefile.spec

:: 安卓发版（tag 必须先推；build_release.bat 现版有路径 bug，见陷阱）
.venv\Scripts\python.exe android\tools\publish_apk.py --version-name 1.1.1 --tag v1.1.1
```

# 验证方式

| 环节 | 成功判据 |
| --- | --- |
| 回归 | 退出码 0；末尾 `=== 回归全绿（契约未破）===`；27 行汇总全 `PASS` |
| 单套 | `=== 回归运行（1/27 套）===` + 该套 `PASS`；日志 `reg_<suite>.log` 末行为套件自证（如 `reg_qt_stream_open_test.log` 的「=== QMediaPlayer 开播验证全部通过 ===」） |
| 契约 | 退出码 0；`=== 契约自检：OK 208 / FAIL 0 ===`（FAIL>0 时 `return 1`） |
| 覆盖率 | `coverage_run.py full` 打印 `TOTAL … 81%`；`report --fail-under=70` 退出码 0 |
| 打包 | `build.bat` 三段全绿；`pack_check.py` 打印 `[0] 产物 … 总大小 102.9 MB` + `[PASS] 必需组件 10 项齐全；瘦身项 4/4 已剔除`；退出码 0（2=还没打包，不算通过） |
| 产物 | `dist\MagnetViewer\MagnetViewer.exe` 存在且整目录可拷走；`dist\MagnetViewer.exe` sha256 = `f8ba90913e3fda248950ada0ebccdce9e012d5bb88bcd7f6e4b1f6223de9e711`（v1.1.1） |
| APK/发版 | `release_check.py` 退出码 0（1=有 FAIL / 2=缺 apksigner/zipalign 显式 SKIP）且 R4 的 sha256 与 dist 一致；Release 三资产齐：`MagnetViewer-v<ver>-win64.exe` + `MagnetViewer-win64-portable.zip` + `MagnetViewer-v<ver>-android-arm64.apk` |

# 不适用条件

- `tests/live_test.py`（公网 DHT 实连）：沙箱仅放行 HTTP(S) 代理，BT/UDP 出站被屏蔽，`dht_nodes` 恒 0 —— 必须在正常
  BT 网络下跑，本流水线**不包含**它。
- 安卓 `--rerun-tasks`：被沙箱挡，本机一律改 `--no-build-cache`（CI 上仍可 `--rerun-tasks`）。
- 覆盖率数字不能跨机器比较（`branch=true` + `relative_files` 会随 Python/插件版本漂），只与本机上一次或
  `CONTRIBUTING.md:92` 的 81% 基线比；桌面产物也只能 Windows x64 验证。
- `pack_check.py` 只认 onedir：对 onefile 的 `dist/MagnetViewer.exe` 跑它会因缺 `_internal/` 而 FAIL，验 onefile 用
  `pyi-archive_viewer dist\MagnetViewer.exe` 看 PYZ toc。

## 复用速查

- 只想知道「现在能不能发」：`regression_run.py` → `contract_check.py` → `pack_check.py` 三条命令全 0 即可。
- CI 红了先分辨**真红**还是**抖动**：抖动第一处置是重跑失败 job
  （`POST /repos/{owner}/{repo}/actions/runs/{id}/rerun-failed-jobs`），别急着改代码；历史两次实红都是环境问题
  （`setup-android@v3` 许可证交互、artifact 上传 408）。
- 打包后体积突然回到 147MB → 看 `pack_check.py` 的 `[WARN] 瘦身项仍在`，是 spec 过滤失效；改过 `core/` 纯函数则重跑
  `python android/tools/gen_parity_fixtures.py`，否则 parity `--check` 会红。

## 陷阱

- **`--clean` 与 `--rerun-tasks` 都会假失败**：前者一次删 >50 缓存文件被安全删除守卫拦成 exit 1，
  后者删/重写 Gradle 缓存目录被沙箱拒；分别换 `build.bat` 的手工 `rmdir` 与 `--no-build-cache`。
- **全 SKIP 不是绿灯**：旧版回归把「27 套全 SKIP」也打印成「回归全绿」；现版已按失败处理，
  看到「全部 N 套被跳过」= 环境或导入段崩了，别当成通过。
- **契约自检依赖本机 QSettings 可写**：`[6]` 段用临时键 `wave3test_*` 验 validator。若进程对
  `HKCU\Software\Bitseed\MagnetViewer` 无写权限（`QSettings.status()==AccessError`），`set` 静默失败、读回恒为 default →
  稳定 2 项 FAIL（`validator 放行合法值（42 原样读回）`、`无 validator 的键：读值零行为变化`）；这是**环境**不是回归。
- **CI 日志上传失败不代表代码红**（`continue-on-error: true`；2026-09-09 Regression #6 曾因 GitHub 408 把全绿 job 拖红）。
- **CI 里用 `./gradlew`、本机用 `gradle.bat`**：反过来必错——MSYS 会把 `/c/...` 传给 java.exe 导致 `GradleWrapperMain`
  找不到；本机给原生 Windows 工具传路径必须 `C:/...` 或 `C:\...`（曾把 SDK 装到 `C:\c\Users\...`）。
- **keystore 永不入库**：`android/magnetviewer-release.jks` 与 `keystore.properties` 均 gitignored，仓库里唯一匹配
  keystore 的文件是占位模板 `keystore.properties.example`，别当密钥泄漏也别删。
- **`WARN_SIZE_MB=130` 只是哨兵不是门禁**：超 130MB 只 WARN 不 FAIL，判 FAIL 的是 `REQUIRED` 缺项。
- **`android\build_release.bat` 现版跑不通**：`:5` `cd /d "%~dp0"` 已进 `android\`，`:6` 仍拼 `android\tools\publish_apk.py`
  → 实测找 `android\android\tools\publish_apk.py` 报 `can't open file`；改在仓库根目录直调 `publish_apk.py`。
- **上传大文件别用 urllib**：`publish_apk.py` 里 urllib 实测连续 415（不支持 `application/octet-stream`），改 `curl -X POST
  -H "Content-Type: application/octet-stream" --data-binary @file` 才稳定。
