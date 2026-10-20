# 21 操作手册（Runbook）

> 知识单元 ID: `magnet-viewer-21-runbooks` ｜ 层: knowledge ｜ 证据: `start.bat`、`requirements.txt:2-12`、`requirements.lock:14-24`、`regression_run.py:40-78,113`、`build.bat`、`android/build_release.bat:5-6`、`android/tools/publish_apk.py:38-170`、`android/tools/release_check.py:48`、`core/config.py:150`、`core/proxycheck.py:1-24`、`core/session.py:165`、`core/stream_server.py:36,45,84,90,218-221`、`diag_port_mapping.py:1-13`、`ui_shot.py:6-20`、`plan/08_wait_timeout_diagnosis.md`、`plan/09_gate_root_fix_plan.md`

# 功能名

六个高频场景的**可直接粘贴**命令序列：首次跑起来 / 跑测试 / 打包桌面 / 打安卓包发版 / 诊断下载慢 /
诊断播放卡超时（另附安卓端到端靶场、UI 对照截图、配置抢救三个取证动作）。每个 runbook 给
「做什么 → 命令 → 成功长什么样 → 卡住时看哪」。原则是**先取证再动手**：下载慢与播放卡都强制先读
客户端配置再下结论——历史最大的时间浪费是「换种子 / 改代码」，而真实根因是代理、端口映射、超时链倒挂。

# 生效条件

- Windows x64，命令默认在仓库根目录 `C:\Users\Administrator\Desktop\magnet-viewer` 执行。
- Python 统一 `.venv/Scripts/python.exe`（3.13，本机 3.13.14）；直连 `python` 落到系统解释器 → 缺 libtorrent/PySide6，报错形似「模块不存在」。
- 安卓侧需 `JAVA_HOME=%LOCALAPPDATA%\Android\jdk-21\jdk-21.0.12.1+1`、`ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk`、`%LOCALAPPDATA%\Android\tools\gradle-9.1.0\bin\gradle.bat`。
- 发版需 `android/magnetviewer-release.jks` + `android/app/keystore.properties`（gitignored，不入库）且 tag 已推。
- 诊断需真实 BT 网络（沙箱内 BT/UDP 出站被屏蔽，`dht_nodes` 恒 0，此时「下载慢」不可诊断）。

# 子功能

## 1. 首次跑起来

`start.bat` 一条命令完成「建 venv → 装依赖 → 起 GUI」：`if not exist .venv (python -m venv .venv)`，装完写
标记 `.venv\.installed`（之后不再重装），失败 `pause` 后 `exit /b 1`。手动等价：`python -m venv .venv` →
`.venv\Scripts\pip install -r requirements.txt` → `.venv\Scripts\python main.py`。**发布/回归环境必须换
`requirements.lock`**（`libtorrent==2.1.1` / `PySide6==6.11.2`）：`requirements.txt` 是 `>=` 宽松约束，而
libtorrent 2.0 与 2.1 会话配置 API 不兼容（2.1 移除 `settings_pack`）。`PySide6_Addons` **不是可选**——
只装 Essentials 时视频能解析能下载，但双击预览打不开（QMediaPlayer 无多媒体后端插件）。

## 2. 跑测试

三级递进，先快后慢：`tests/contract_check.py`（秒级、不启会话，208 项）→ `regression_run.py`（27 套约
5 分钟）→ 单套排查 `regression_run.py smoke`（按名字**前缀**过滤，`:113`）→ `coverage_run.py full`（全量
27 套 + 覆盖率）。每套日志落 `reg_<suite>.log`；`regression_run.py:93` 强制 `PYTHONUTF8=1`，手工单跑
脚本时也要带上，否则 `−` 等字符 UnicodeEncodeError。改过 `core/` 纯函数后补
`python android/tools/gen_parity_fixtures.py`，否则 parity `--check` 会红。

## 3. 打包桌面（含改样式后的人工对照）

`build.bat` 三段（`1/3` 手工清 `build\magnet-viewer` 与 `dist\MagnetViewer` → `2/3` PyInstaller → `3/3`
`tests\pack_check.py` 自检）。**不要加 `--clean`**：一次删 >50 缓存文件被安全删除守卫拦成 exit 1。
onefile 手动 `.venv\Scripts\python -m PyInstaller --noconfirm magnet-viewer-onefile.spec`（约 43–60MB，无
自检）。验 onefile 是否真入包：`pack_check.py` 只认 onedir，onefile 看 PYZ toc →
`.venv\Scripts\pyi-archive_viewer.exe dist\MagnetViewer.exe`。改过界面后跑 `ui_shot.py <目录> light|dark`
（`QT_QPA_PLATFORM=offscreen`、1200x800）出 `01-empty`/`02-files`/`03-preview`/`04-downloads`/`05-settings`
+ `05b-settings-zoom`（3× 放大，核对控件同宽同底同圆角），并跑 `tests/theme_check.py`。

## 4. 打安卓包 / 发版（含本地端到端靶场）

设计入口是 `android\build_release.bat <版本号> <tag>`，但该 bat 当前**路径写错**（`:5` `cd /d "%~dp0"`
到 `android\`，`:6` 又拼 `android\tools\publish_apk.py` → 实际找 `android\android\tools\publish_apk.py`，
实测 `can't open file`）。**当前可用写法是在仓库根目录直接调**：
`.venv\Scripts\python android\tools\publish_apk.py --version-name <v> --tag <tag>`。它四步：S1
`gradle.bat :app:assembleRelease --no-build-cache -PappVersionName=<v> -PappVersionCode=<n>`（versionCode
缺省 `git rev-list --count HEAD`）→ S2 `release_check.py`（R0–R4 硬门禁，无 `--allow-dev-cert`）→ S3 刷
`dist/MagnetViewer-<ver>-android-arm64.apk` 并打印 sha256 → S4 curl 上传（可重跑）。`--rerun-tasks` 被沙箱
挡，一律 `--no-build-cache`。发布三资产 = `MagnetViewer-v<ver>-win64.exe` +
`MagnetViewer-win64-portable.zip` + `MagnetViewer-v<ver>-android-arm64.apk`。
靶场（不依赖公网）：BEP-9 `x.pe=<ip>:<port>` 把宿主机做种端写进磁力链，模拟器里 `10.0.2.2` = 宿主机
`127.0.0.1`；`android/tools/testrig/` 下 `mkfixture.py` → `selftest.py`（必须先绿）→ `seed.py`（常驻
**16881**）→ adb `nc` 验连通 → App 里粘 `magnet.txt`。三套夹具：小夹具 `fixture.torrent`（16KB 分块 ×10、
163840 字节）、大夹具 `fixture_big.torrent`（`payload_big/big.mp4` 31567624 字节、**256KB** 分块 ×121，配
`--limit-kbps 300` 把传输拉到分钟级）、图片夹具 `fixture_img.torrent`（4456448 字节、64KB 分块 ×68，做种端
**专用端口 16920**，故三套可同时做种）。验收口径 **灭屏 60s 内字节仍增长** + FGS 存活；`seed.py` 的
`save_path` 必须是内容根目录的父目录（写错会一直 `downloading` 自下已有数据），端口一律写死不写 `:0`。

## 5. 诊断下载慢（按顺序，不许跳步；含配置抢救）

① **先读客户端代理配置**（最高命中率）：`winreg` 读 `HKCU\Software\Bitseed\MagnetViewer`（`core/config.py:150`
的 `QSettings("Bitseed","MagnetViewer")`；`reg.exe` 在本环境黑名单）。死 SOCKS5 + `proxy_peer=True` 会让
peer / tracker / **DHT bootstrap 域名解析** 三通道全灭（`core/proxycheck.py:1-24` 真实事故：无代理 60s
310MB，带 `1.2.3.4` 黑洞代理 60s **0KB**、DHT 节点 0，而 UI 弹的是误导性的「该资源可能已无做种」）。
② 看 `port_mapping`（默认 `True`）：关闭时前 66s 仅 1–10KB/s，开启后 69s 起跳到 1.5MB/s、peers 2→28。
③ DHT 冷启动给 **120–150s** 再下结论（`core/session.py:165` 6 个 bootstrap 节点）。④ 限速与大块交互可能
硬停滞 → 关限速复验。改坏配置后抢救：Qt6 类型规则 bool 存 `REG_SZ` "true"/"false"、int 存 `REG_DWORD`，
winreg 手写类型不对会静默落默认值；修慢速 5 键 = `proxy_type=none`、`proxy_host` 置空、`port_mapping=true`、
`extra_trackers=true`、`listen_interface=<本机网卡IP>`；proxy 与 listen_interface 需重启才生效。

## 6. 诊断播放卡 / 超时

① 先确认**超时链不倒挂**：停滞判定 `STALL_POLLS=10 × 0.05s ≈ 0.5s`（`core/stream_server.py:45`）< 渐进阈值
`PROGRESSIVE_MIN=256KB`（`:36`）< 服务端等待上限 `wait_timeout=20.0`（`:90`）< 请求头读取超时
`timeout=15.0`（`:84`）。② 再看流服务响应头归因：`X-Why`（`:219`）与 `X-Ready-Bytes`（`:221`）是 S8 诊断头，
播放器按 HTTP 规范忽略，专门给人看。③ 最后查 `plan/08_wait_timeout_diagnosis.md`（8 条根因 RC-1~RC-8 +
58 项护栏）与 `plan/09_gate_root_fix_plan.md`。

# 执行

```bat
:: ---- 1. 首次跑起来 ----
start.bat
python -m venv .venv
.venv\Scripts\pip install -r requirements.txt
.venv\Scripts\python main.py
.venv\Scripts\pip install -r requirements.lock          :: 发布/回归环境（锁版本）

:: ---- 2. 跑测试 ----
.venv\Scripts\python.exe tests\contract_check.py
.venv\Scripts\python.exe regression_run.py
.venv\Scripts\python.exe regression_run.py smoke
.venv\Scripts\python.exe coverage_run.py full

:: ---- 3. 打包桌面 + UI 对照 ----
build.bat
.venv\Scripts\python -m PyInstaller --noconfirm magnet-viewer-onefile.spec
.venv\Scripts\pyi-archive_viewer.exe dist\MagnetViewer.exe
.venv\Scripts\python.exe ui_shot.py .hermes/shots-light light

:: ---- 4. 打安卓包 / 发版 / 靶场（在仓库根目录；build_release.bat 路径有 bug）----
.venv\Scripts\python android\tools\publish_apk.py --version-name 1.1.1 --tag v1.1.1
.venv\Scripts\python android\tools\release_check.py --self-test
.venv\Scripts\python android/tools/testrig/mkfixture.py
.venv\Scripts\python android/tools/testrig/selftest.py
.venv\Scripts\python android/tools/testrig/seed.py
.venv\Scripts\python android/tools/testrig/seed.py --torrent fixture_big.torrent --payload payload_big --limit-kbps 300
%ANDROID_HOME%\platform-tools\adb.exe shell "nc -w 4 10.0.2.2 16881 </dev/null; echo nc exit=$?"

:: ---- 5/6. 诊断 ----
.venv\Scripts\python.exe -c "import winreg;k=winreg.OpenKey(winreg.HKEY_CURRENT_USER,r'Software\Bitseed\MagnetViewer');n=winreg.QueryInfoKey(k)[1];print('\n'.join('%s = %r'%(winreg.EnumValue(k,i)[0],winreg.EnumValue(k,i)[1]) for i in range(n)))"
.venv\Scripts\python.exe diag_port_mapping.py 20
.venv\Scripts\python.exe diag_throughput.py
.venv\Scripts\python.exe diag_wait_timeout.py
.venv\Scripts\python.exe diag_concurrency.py
```

# 验证方式

| Runbook | 成功判据 |
| --- | --- |
| 首次跑起来 | GUI 主窗口出现；`.venv\.installed` 生成；`.venv\Scripts\python -c "import libtorrent, PySide6"` 无异常 |
| 跑测试 | 契约 `=== 契约自检：OK 208 / FAIL 0 ===` 且退出码 0；回归 `=== 回归全绿（契约未破）===` 且退出码 0；覆盖率 `TOTAL … 81%` |
| 打包桌面 | `=== 3/3 verify output ===` + `[PASS] 必需组件 10 项齐全；瘦身项 4/4 已剔除`，退出码 0；目录约 102.9MB |
| 安卓发版 | `release_check.py` 退出码 0（R1 恰好 1 个签名者、R2 `Verification successful`、R3 只 `arm64-v8a`、R4 sha256 对账）；Release 同名 APK 的 sha256 与 `dist/` 一致 |
| 下载慢 | 代理 `type=none` 或真握手可达；`port_mapping=True`；120–150s 内 `dht_nodes>0` 且出现 peer |
| 播放卡 | `X-Why` 不再出现 `timeout`；`X-Ready-Bytes` 随下载单调增长；`diag_wait_timeout.py` 退出码 0 |
| 安卓靶场 | `selftest.py` 打印「结论：seam 可用 ✓」；`seed.py` 打印 `state=seeding`；adb `nc exit=0`；灭屏 60s 字节仍增长且 FGS 存活 |
| UI 截图 | 五张 PNG（01/02/03/04/05 + 05b）全部生成；`theme_check.py` 打印 `=== 主题门禁：OK ===` |
| 配置抢救 | winreg 键值类型正确（bool=REG_SZ、int=REG_DWORD）；改后 120–150s 内 `dht_nodes>0` |

# 不适用条件

- 「首次跑起来」不适用于发布/CI：那里必须 `requirements.lock`，不能用宽松约束。
- 下载慢诊断在沙箱内**无效**（仅放行 HTTP(S) 代理，`dht_nodes` 恒 0）；需真实 BT 网络或 `tests/live_test.py`。
- `diag_throughput.py` / `diag_port_mapping.py` / 靶场脚本需真 libtorrent 会话，managed Python 下假失败。
- `build.bat` 与 `ui_shot.py` 只在 Windows x64 成立；Linux/macOS 既不能打包也不能跑 GUI 套件。
- 安卓发版不适用于「tag 未推送」：`publish_apk.py` 查到 `releases/tags/<tag>` 非 200 直接中止并提示先推 tag。

## 复用速查

- 忘了下一步做什么：`docs/kb/18-build-test-release.md` 是判据与计数，本章只给命令。
- 播放卡先看 `docs/kb/19-perf-timeout-diagnosis.md`（超时链完整表），再看 `plan/08`、`plan/09`。
- 下载慢先看 `core/proxycheck.py` 模块 docstring（真实事故复盘，比任何排查清单都直接）。
- 一切「改了却没生效」先怀疑解释器/缓存：`.venv/Scripts/python.exe` + `--no-build-cache` + 手工 `rmdir`。

## 陷阱

- **`python` 不是 `.venv\Scripts\python.exe`**：直连会落到系统解释器，缺 libtorrent/PySide6，报
  `ModuleNotFoundError` 让人误以为没装依赖；所有命令写全路径。
- **`start.bat` 装完依赖后不再重装**：靠 `.venv\.installed` 标记跳过 pip；改了 `requirements.txt` 要
  `del .venv\.installed` 或直接 `pip install -r requirements.txt`，否则改动静默不生效。
- **`build_release.bat` 当前跑不通**：`cd /d "%~dp0"` 后仍拼 `android\tools\...`，实测报
  `can't open file '...\android\android\tools\publish_apk.py'`；在仓库根目录直调 `publish_apk.py` 替代。
- **代理是「静默生效」的**：`proxy_host` 填错不报错，只表现为 0 速度 + 90s 后弹「获取元数据超时：该资源
  可能已无做种/无在线 Peer」——文案把人引向换种子，先查代理再换资源。
- **DHT 冷启动别急着判死**：前 2 分钟 `dht_nodes` 从 0 爬到几十属正常，120–150s 内不下结论。
- **`port_mapping` 默认 True**：有人为「减少变量」关掉，结果入站不可达、做种报错；实测入站可达才是
  第一瓶颈（关闭时前 66s 仅 1–10KB/s）。
- **`--rerun-tasks` / `--clean` 在本机必假失败**（沙箱删缓存被拒）；安卓换 `--no-build-cache`，桌面用
  `build.bat` 的手工 `rmdir`。
- **`gradle.bat` 与 `./gradlew` 不能互换**：本机 `./gradlew` 把 MSYS 路径 `/c/...` 传给 java.exe →
  `ClassNotFoundException: GradleWrapperMain`；只有 CI Linux 用 `./gradlew`。
- **靶场做种端 `listen_interfaces` 不要用 `:0`**（libtorrent 按网卡各绑随机端口，对端拨错报 10061）；
  `torrent_info.info_hash()` 不是 v1 哈希（混合种子返回 v2 截断），磁力链 `btih` 要用 `info_hashes().v1`。
- **keystore 不入库**：`android/magnetviewer-release.jks` 与 `keystore.properties` 均 gitignored，仓库内唯一
  匹配文件是占位模板 `keystore.properties.example`；正式签名丢了只能换包名重发。
