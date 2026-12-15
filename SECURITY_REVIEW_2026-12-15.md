# magnet-viewer 安全评审报告（2026-12-15）

> 评审对象：当前工作树（`main@e8e85fb` + 未提交改动），不是仅评审已提交历史。
> 范围：桌面后端 `core/*.py`、`main.py`、打包/依赖声明；桌面前端 `ui/*.py`、`ui/assets`；Android `android/app/src/main/**`、Manifest、`res/xml`、Gradle 配置与相关单测。
> 方法：三路独立只读审查（桌面后端 / 桌面前端 / Android）→ 主审逐条回源码复核 + 本地只读探针。Android 部分为静态源码审查，未构建、未真机/模拟器运行；未做外网抓包。

## 0. 结论摘要

**未发现已证实的 Critical / High 远程代码执行、任意文件读写或鉴权绕过漏洞。** 流服务的 token + Host 校验、路径穿越防护、Android 备份排除与组件导出配置整体做得比较扎实。

本轮确认 **2 条 Medium、4 条 Low**；另有若干无需单独计数的加固项和 1 条未验证线索：

| ID | 级别 | 平台 | 主题 | 状态 |
|---|---|---|---|---|
| SEC-01 | Medium | 桌面 + Android | 启用代理后 DHT/LSD 仍直连，且未设 `force_proxy`，可能泄露真实 IP | 配置已实测；未抓包 |
| SEC-02 | Medium | Android | 导出的 MainActivity 无确认自动导入外部磁力链/URI，可被本地应用触发存储与任务队列耗尽 | 源码链路确认；未真机 |
| SEC-03 | Low | 桌面 | 本地流服务在鉴权前每连接新建线程，无本机连接上限 | 探针实测 |
| SEC-04 | Low | 桌面 | 本地 `.torrent` 名称保留换行、ESC、Unicode bidi，造成 UI 视觉欺骗 | 探针实测 |
| SEC-05 | Low | 桌面 | `.torrent` 32MB 上限在整文件读入后才检查，大文件可致内存耗尽/界面卡死 | 源码确认 |
| SEC-06 | Low | 桌面 + Android | 默认追加 5 个公共 tracker（含 3 条明文 HTTP），额外暴露 infohash 与 IP | 隐私回归/待产品确认 |

原始分域报告与探针脚本保留在 `.workbuddy/logs/`（被 `.gitignore` 忽略）：
- `security-review-desktop-core-2026-12-15.md`
- `security-review-desktop-ui-2026-12-15.md`
- `security-review-android-2026-12-15.md`
- `lead_security_probe.py`、`probe_qlabel_rich.py`

---

## 1. 已确认发现

### SEC-01（Medium，隐私/IP 泄露）启用代理后真实 IP 仍可能暴露

**位置**
- 桌面：`core/session.py:255-267`（无条件 `enable_dht: True`、`enable_lsd: True`）；`core/config.py:215-240`（`lt_proxy_settings` 只写 proxy 字段，不写 `force_proxy`/`anonymous_mode`）
- 桌面 UI 承诺：`ui/settings_dialog.py:273`「Peer 连接也走代理（保护 IP 隐私，推荐勾选）」；`README.md:331`「配置 SOCKS5/HTTP 代理……以隐藏真实 IP」；`core/proxycheck.py:126-132` 告警文案也假定代理失效会同时切断 peer/tracker/DHT
- Android：`android/app/src/main/java/com/bitseed/magnetviewer/engine/BtEngine.kt:517-542`（`setEnableDht(true)` / `setEnableLsd(true)`）；同文件 `2719-2747` 热更新仅下发代理字段；`engine/ProxySwig.kt:15-29` 同样没有 `force_proxy`；`ui/settings/SettingsScreen.kt:238-239` 明示「保护本机真实 IP」

**根因与攻击路径（分为配置已证与库语义推断两层）**
1. 用户为隐藏 IP 启用 SOCKS5 或 HTTP 代理。
2. **配置已证**：两端启动配置仍显式开启 DHT（UDP）与 LSD（本地组播），它们不经过 SOCKS5/HTTP TCP 代理；DHT 引导/查询与 LAN 发现流量仍走直连通道，会把本机地址暴露给 DHT 节点或同 LAN 主机。前提是 DHT 引导节点域名可解析/可达（若本机 UDP/DNS 出站被网络阻断，引导可能失败；这不影响“直连发现通道未关闭”的配置事实）。
3. **库语义推断（未抓包）**：libtorrent 的 `force_proxy` 默认是 `False`（实测见下）。按该设置语义，代理不可达或连接失败时 peer/tracker 可能回退直连，进一步暴露真实 IP；本报告未做外网 A/B 抓包，不把这一回退与上面的 DHT/LSD 直连混作同一已证路径。

**证据（主审实测）**
运行 `PYTHONDONTWRITEBYTECODE=1 .venv/Scripts/python.exe .workbuddy/logs/lead_security_probe.py`：
```text
build_session_settings: {'enable_dht': True, 'enable_lsd': True, 'enable_upnp': False,
  'enable_natpmp': False, 'proxy_peer_connections': True, 'proxy_tracker_connections': True,
  'force_proxy': None, 'anonymous_mode': None}
lt_proxy_settings: {'proxy_type': 3, 'proxy_hostname': '10.0.0.1', 'proxy_port': 1080,
  'proxy_peer_connections': True, 'proxy_tracker_connections': True,
  'proxy_username': 'u', 'proxy_password': 'p'}
libtorrent defaults: {'force_proxy': False, 'anonymous_mode': False,
  'proxy_hostnames': True, 'proxy_peer_connections': True, 'proxy_tracker_connections': True}
```
未做真实外网流量抓包；上述为配置缺失 + 库默认值实测。Android 侧未运行设备，但 `ProxySwig.kt` 与 `BtEngine.kt` 的热更新/启动路径同样没有任何 `force_proxy`/关闭 DHT/LSD 的写入。

**修复建议**
- 只要代理启用，就在启动配置与运行期热更新里追加 `force_proxy=True`、按产品取舍 `anonymous_mode=True`，并关闭 `enable_dht`、`enable_lsd`、`enable_upnp`、`enable_natpmp`；Android 在 `applyProxyNow`/会话启动重放代理时同样处理。
- 若产品必须保留 DHT/LSD 来提速，应在设置页明确写「代理只覆盖 peer/tracker，DHT/LSD 仍暴露真实 IP」，不能宣称“保护 IP”。
- 增加两端测试：代理开启时断言 `force_proxy=True` 且 DHT/LSD 关闭，代理关闭时再恢复。

---

### SEC-02（Medium，本地拒绝服务/不可信输入面）Android 导出的 MainActivity 无确认自动导入

**位置**
- `android/app/src/main/AndroidManifest.xml:30-69`：`MainActivity` 为 `exported="true"`；有 VIEW `content/file` + `*/*` `.torrent` 过滤与 SEND `text/plain`
- `MainActivity.kt:44-83`：冷启动 `onCreate`（非历史恢复）与 `onNewIntent` 都会 `dispatchIntent`；`scheme` 为 `content`/`file` 即 `postTorrent`，`SEND` 文本抽出 `magnet:` 即 `postMagnet`
- `ui/magnet/MagnetScreen.kt:189-195`：收到 `incoming.seq` 就直接调用 `handleIncomingLink`
- `ui/magnet/MagnetViewModel.kt:263-273`：`handleIncomingLink` 无确认直接 `resolve()` / `resolveTorrentUri()`；`resolveTorrentUri`（`334-390`）在进入时即 `startServiceForTask()` 并启动 IO 协程复制、导入
- `data/TorrentImportHelper.kt:23-62`：每次导入最多写 8MB，文件名 `import_$nowMs.torrent` 仅毫秒精度、无并发互斥；`65-90` 只清 24 小时前的旧文件
- `engine/BtEngine.kt:860-942`：导入后交给 libtorrent 原生 `TorrentInfo(File)` 并注册持久化任务

**攻击路径与前提**
- 无特殊权限的本地应用（需处于前台/具备拉起 Activity 的条件；Android 10+ 后台启动限制会降低静默触发概率）可显式 `startActivity(ACTION_VIEW, content://<attacker>/x)` 或发送 `ACTION_SEND` 文本，显式定向不受 intent-filter 的 `pathPattern`/MIME 限制。
- 每次刷新 `incoming.seq` 都会新起复制/导入协程；攻击者可持续提供合法的小种子或磁力链，使 24 小时内不断累积 `.torrents/import_*.torrent` 与 `.tasks.json` 任务记录，同时占用 libtorrent 解析/会话资源、反复拉起前台服务。
- 同一毫秒的并发导入会写到同一个 `import_<ms>.torrent`，可能把互相撕写的文件交给原生解析器（并发正确性问题，非单独定级项）。

**影响**
应用私有存储、任务清单与解析队列被本地其他应用消耗/污染；重启后任务仍在。不会跨应用读取数据，也不是远程任意代码执行；libtorrent 原生解析属于扩大了的不可信输入面。

**证据**
源码链路如上；现有 `OverhaulFeaturesTest.kt:98-143` 中针对导入的用例只覆盖单次大小上限/空文件/清理（`:129-139` 为 RestorePlan 断言，与导入无关），不覆盖并发或外部 Intent 触发。未在设备/模拟器上动态复现。

**修复建议**
- 外部 `content/file` URI 与 SEND 磁力链先预填到输入框并弹出确认，用户点「解析」后才入队；外部 URI 拒绝非 seed MIME/后缀并尽量校验内容。
- `copyBounded` 改用唯一临时文件名（UUID/`createTempFile`）+ 完成后原子改名，增加导入并发/队列上限与速率限制；导入任务结束或失败后及时删除临时副本，或设置配额。

---

### SEC-03（Low，本地拒绝服务）桌面流服务在鉴权前每连接创建线程

**位置**
- `core/stream_server.py:65-84, 568-576`：`ThreadingHTTPServer` 对每个 accept 直接起线程，`timeout=15.0`；`daemon_threads=True` 不限制数量
- `core/stream_server.py:107-122, 311-329`：token/Host 校验和 `wait_limiter` 都在 handler 线程内部，尚未鉴权就已被占用一个线程

**攻击路径与影响**
同机低权限进程可向 `127.0.0.1:<随机流端口>` 打开大量不发请求/慢速发送的连接（端口可用系统接口枚举）。每个尚未超时的连接（含完全不发数据的空闲连接）都占用一个线程；15s 是空闲读超时，慢速续字节可延长占用（客户端主动断开才会提前释放）。线程/内存持续上升，导致流播放 503、预览卡顿，极端情况 `can't start new thread`。无数据泄露，仅本机可用性影响。

**证据（主审实测）**
```text
threads before=2 after_40_idle_unauth_conns=42 delta=40
```
探针使用 40 个未鉴权空闲 TCP 连接，未把线程数推到耗尽；测试后已关闭连接并 `shutdown()` 清理临时目录。

**修复建议**
- 在 `process_request()` 启动线程前用全局有界 semaphore 非阻塞准入，超限直接关闭/返回 503，并在 handler `finally` 归还；把连接总寿命也设上上限。
- 补测试：N+1 个未发请求的连接中第 N+1 个被拒绝，同时带正确 token 的请求仍可服务。

---

### SEC-04（Low，UI 视觉欺骗）本地 `.torrent` 名称保留换行、ESC、Unicode bidi 控制符

**位置**
- `core/models.py:94-115`：`safe_rel_path` 只去除首尾空白与 NUL、`.`/`..`，替换 `< > " | ? *` 和冒号，**未处理** `\n`、`\r`、ESC（U+001B）及 U+202A–U+202E/U+2066–U+2069 等 bidi 控制符
- `core/parser.py:111-171`：本地 `.torrent` 解析走纯 Python `safe_rel_path`，结果进入 `ParseResult.name` / `TorrentFile.name`
- 显示边界：`ui/main_window.py:526-532` → `ui/status_panel.py:14,64-65`（状态栏 `QLabel`，已实测换行会增高显示）、`ui/preview_pane.py:56-57`（预览标题 `QLabel`，同型）；`ui/file_tree.py:62-76`（文件树，`ui/file_tree.py:23` 启用了 `setUniformRowHeights(True)`，换行行可能被裁剪或撑高统一行高，需真实控件确认）

**攻击路径与影响**
用户打开/拖入/粘贴路径特制 `.torrent` 后，文件名里的 `\n` 可在状态栏、预览标题等 `QLabel` 中插入伪造的额外视觉行（如「保存目录：…」「解析完成：…」）；U+202E 可伪装扩展名显示。文件树受统一行高约束，换行是否完整显示取决于首行/行高，本轮未对实际 `FileTreeWidget` 做控件级探针，不计入已实测影响。不会执行代码、不会打开文件，也不改变媒体类型判定；仅视觉社会工程，故为 Low。磁力链/libtorrent 路径的 `ti.name()` 经实测已清洗这些字符，本项只影响桌面本地 `.torrent` 解析入口。

**证据（主审实测）**
```text
safe_rel_path('ok\nFAKE STATUS')      -> 'ok\nFAKE STATUS'
safe_rel_path('evil\u202e4pm.mp4')    -> 'evil\u202e4pm.mp4'
safe_rel_path('x\x1b[31mred')         -> 'x\x1b[31mred'
ParseResult.name= 'ok\n...C_/Windows'
file.name= 'evil\u202e4pm.mp4'
plain hint= 228 12 newline hint= 180 26
```

**修复建议**
- 在解析/显示边界去除 Unicode `Cc` 类控制字符与 `Cf` 类格式/双向控制符（保留正常中文与 emoji），或将不可见字符转义显示。
- 动态文件名进入 `QLabel` 时显式 `setTextFormat(Qt.PlainText)`（`status_panel.state`、`preview_pane.title`、`downloads_pane.details`、`preview_player.title/buffer_label`、`gallery.info_label`）。

---

### SEC-05（Low，本地内存 DoS）`.torrent` 大小上限在整文件读入后才检查

**位置**
- `core/parser.py:111-118`：`with open(path, "rb") as fp: raw = fp.read()`，随后才 `if len(raw) > MAX_TORRENT_SIZE (32MB)` 抛错
- `core/resolver.py:133-145, 217-227`：预览/文件清单解析在后台线程调用 `parse_torrent_file`；只捕获 `(OSError, ValueError, KeyError, TypeError)`，不捕获 `MemoryError`
- 入口：文件选择 `ui/main_window.py:378-385` → `_resolve`，拖放 `ui/main_window.py:208-228`，输入框 `ui/main_window.py:387-392` → `_resolve`，最后走上面的后台线程解析
- 另一条路径：添加下载任务经 `ui/task_controller.py:78-83` → `core/taskops.py:113-114`，在 GUI 线程同步调用 `parse_torrent_file`；`except Exception` 会接住 `MemoryError` 并弹错，但整文件读取期间 UI 会被同步卡住

**攻击路径与影响**
诱导用户选择一个被命名为 `.torrent` 的超大文件（如数 GB）：预览/文件清单路径在后台线程 `fp.read()` 时一次性申请整个文件大小的内存，32MB 限制此时尚未执行，可能触发大量换页/OOM；若抛 `MemoryError`，后台线程会因不在捕获元组内而异常退出，界面可能停留在「解析中」。添加下载任务路径同样先整文件读入且同步跑在 UI 线程，会造成明显卡顿，随后由 `except Exception` 捕获并报错。属于本地社会工程 DoS；文件必须由用户主动选取/拖入/粘贴。

**证据**
源码顺序明确：读取前没有 `os.path.getsize` 或其他有界读；`MemoryError` 不在捕获列表。

**修复建议**
- 先 `os.stat(path).st_size > MAX_TORRENT_SIZE` 拒绝，或 `fp.read(MAX_TORRENT_SIZE + 1)` 只读上限+1 字节；UI/相关测试补一条超大稀疏 `.torrent` 不分配整文件内存的回归。

---

### SEC-06（Low，隐私回归/待产品确认）默认追加公共 tracker，且含 3 条明文 HTTP

**位置**
- 桌面：`core/config.py:53`（`extra_trackers` 默认 `True`，未提交改动从 `False` 翻转）；`core/states.py:50-56`（`FALLBACK_TRACKERS` 含 3 条 `http://`、2 条 `https://`）；`core/resolver.py:281-284` 现在无论磁力链是否自带 `tr=` 都合并公共列表
- Android：`data/SettingsStore.kt:189`、`engine/BtEngine.kt:330`（默认 `true`）；`core/states/TaskStates.kt:53-60` 同样含 3 条明文 HTTP；`ui/settings/SettingsScreen.kt:179-183` 却把开关称为「启用 HTTPS 公共加速服务器」

**影响**
新装/升级后，磁力解析/磁力任务（桌面 + Android）以及 Android 本地种子任务默认把任务 infohash 与本机 IP 通告给 5 个额外公共 tracker；桌面本地 `.torrent` 添加任务走 `_add_torrent_file_task`（`core/taskops.py:224-234`）不额外合并公共列表，但仍可能使用种子自带 tracker。原已有 5 条 UDP bootstrap tracker 本身也是未加密 UDP，**并非首次出现明文 infohash 通告**；本次增量是 +5 个接收方（其中 3 个走明文 HTTP、2 个 HTTPS），同一 Wi-Fi/运营商/中间盒的被动监听者可从 HTTP 请求直接读到 infohash，tracker 运营方也能关联用户 IP 与资源。Android `network_security_config` 只约束 Java 网络栈，libtorrent 原生 socket 不受其 cleartext 限制。属于隐私设计回归，不是本地越权/代码执行。

**证据**
`git diff` 确认 `extraTrackers` / `extra_trackers` 原为 `false`，现为 `true`；`TaskStates.kt:50-51` 与 `core/states.py:48-49` 的注释仍写「默认关闭」，已与代码不一致。未做抓包，影响基于 tracker 列表与默认配置确定。

**修复建议**
- 建议恢复默认关闭；若确要默认开启，若目标是抗链路被动监听应只保留 HTTPS（UDP 同样暴露 infohash），至少删除 `http://` 明文项；并把 Android 设置页标题/说明改为真实的「HTTP/HTTPS 公共 tracker，会向运营商发送 infohash」。
- 同步更新过时注释与测试。

---

## 2. 加固项（未发现当前可利用链，不计数为漏洞）

1. **Android FileProvider 根目录过宽**：`android/app/src/main/res/xml/file_paths.xml:4` 把整个 `filesDir/magnet/` 暴露给 FileProvider，而 `TaskStore.kt:18,54` 的 `.tasks.json`（磁力链/保存路径）、`HistoryStore.kt:18` 的 `.recent_history.json`、`.resume/`、`.meta/`、`.torrents/` 都在其下。当前 `exported=false` 且唯一授权点是 `FileExport.shareLocalFile`（只分享经过 `fileDiskStatus` 与 `safeRelPath` 的已完成文件），未找到直接越权授权链；建议把路径收窄到 `magnet/cache/downloads/` 或专用分享目录，并加 canonical 包含性断言。
2. **Android 外部播放器获得会话级 Bearer token**：`data/FileExport.kt:123-141` 把带 `?t=<token>` 的流 URL 经隐式 chooser 交给外部播放器；`PreviewController.kt:282-286`、`BtEngine.kt:2465` 显示 token 对整个 `saveDir`（当前任务目录）有效直到预览停止（`StreamServer.kt:256-258, 706-754`）。需要用户主动选择恶意/被控播放器，且读者已是用户授权的外部应用；建议提供单文件 + 短 TTL 的外链 token。
3. **Qt 动态文本默认 AutoText**：探针确认 `QLabel.setText("<b>…</b>")` 会按富文本渲染，`file://` 本地图片会被加载（`local_img hint=200x100`）；HTTP 图片 1 秒内 `hits=[]`，`<a href>` 未自动打开。当前两条归档路径都会把 `< >` 替换为 `_`（`core/models.py:111`；libtorrent 也清洗），未找到把标签送进 QLabel 的可达入口，因此不报富文本 XSS；仍建议动态标签统一 `Qt.PlainText` 作为纵深防御。
4. **Android 代理密码明文落 DataStore**：`SettingsStore.kt:260,312` 将 `proxy_pass` 原样写入应用私有 `filesDir/settings.preferences_pb`；备份已排除，非 root 不可读，属系统安全存储加固项（Keystore 封装/加密），不单独定级。
5. **依赖 CVE 未审计**：当前版本（`requirements.txt` 的 PySide6_Essentials/Addons>=6.11、libtorrent>=2.0.10；`android/gradle/libs.versions.toml` 的 libtorrent4j 2.1.0-39、Media3 1.11.1、AndroidX/Compose 等）未与 CVE 数据库逐项比对，建议发版前在隔离环境跑依赖扫描。

### 未验证线索（不计入发现）

- **libtorrent symlink 种子条目**：`core/parser.py:111-171` / `core/resolver.py:43-88` 不检查 symlink 属性，`core/stream_server.py:51-62` 的 `normpath/commonpath` 与 `core/persist.py:47-58` 不解析 reparse point；本机 libtorrent 暴露 `flag_symlink`/`symlink()` API。若 Windows 版 libtorrent 真能落盘指向根外的符号链接，可能绕过词法路径守卫。由于本次评审只读且未动态构造/落盘恶意种子验证，Windows 权限与 libtorrent 实际行为未证实，标为未验证，不纳入上述计数。建议后续用隔离临时目录动态验证；若成立，在读取前用 `realpath`/句柄最终路径校验并拒绝 symlink 条目。

---

## 3. 已核查、未发现可利用漏洞的边界

| 核查点 | 结论与证据 |
|---|---|
| 流服务鉴权 | 两端均为随机 token（桌面 `secrets.token_urlsafe(16)`；Android `SecureRandom` 16 字节 → 32 hex），常量时间比较；Host 白名单只允许 `127.0.0.1/localhost/::1`，缺/错 token、错 Host 均 403（`core/stream_server.py:107-122,553`；`StreamServer.kt:706-711,820-855`；`StreamServerTest.kt:444-458`）。 |
| 路径穿越/根范围 | 桌面用 `commonpath` + `isfile`；Android 对未净化与 `safeRelPath` 结果分别 `canonicalFile` 并 `withinAnyRoot`，`..`、`%2F`、根外 symlink 被拒（`stream_server.py:357-366`；`StreamServer.kt:717-758,829-835`；`StreamServerTest.kt:463-476`）。 |
| Range 与并发 | 起点 ≥ 逻辑大小回 416；结束位置被限制在 `logical-1`；无 Range 只发可用前缀；Android Keep-Alive 每条请求重新鉴权，服务/等待线程池有界（`stream_server.py:376-438`；`StreamServer.kt:311-385,530-573`）。 |
| 命令执行/外链打开 | 仓库无 `subprocess/Popen/os.system/shell=True/eval/exec/pickle` 等 sink；桌面唯一 `QDesktopServices.openUrl` 只打开经过校验的本地任务目录（`ui/task_controller.py:144-150`）；Qt 对 HTTP 富文本图片未发起请求。 |
| Android 组件与备份 | 仅 MainActivity `exported=true`（见 SEC-02），FileProvider `exported=false` + `grantUriPermissions`、DownloadService `exported=false`；PendingIntent 全部 `FLAG_IMMUTABLE`；`backup_rules.xml`/`data_extraction_rules.xml` 对 file/database/sharedpref 全排除；`network_security_config.xml` 仅回环允许明文。 |
| 凭据/日志 | 桌面代理密码写入前 DPAPI 保护（`core/secretbox.py`），读取解密；日志未发现 token/proxy_pass/完整磁力链打印；签名配置 `android/app/keystore.properties` 被 `android/.gitignore` 忽略，未跟踪；已跟踪文件粗扫未发现真实私钥/口令。 |
| Qt 富文本/HTML | `ui/` 无 `setHtml/setMarkdown/setOpenExternalLinks/QTextBrowser`；`core/models.py:104-112` 替换 `< > " | ? *`；libtorrent 2.1.x 对 `ti.name()` 实测同样清洗。Qt 探针：`<img src="http://127.0.0.1:...">` 与 `<a href>` 均未触发外连。 |

## 4. 验证记录与边界

- 主审探针：`.workbuddy/logs/lead_security_probe.py` → 输出代理配置/库默认值、控制字符保留、40 个未鉴权连接线程数 `2 → 42`。
- Qt 探针：`.workbuddy/logs/probe_qlabel_rich.py` → 富文本 AutoText 生效、`file://` 本地图片加载 `hint=200x100`、HTTP 图片与链接 `hits=[]`。
- 解析探针：内存构造 bencode `.torrent` → `ParseResult.name` 保留 `\n`，`file.name` 保留 U+202E；off-screen QLabel `plain hint=228x12`、`newline hint=180x26`。
- 未执行：Android 构建/单测/真机；真实公网代理抓包；全量回归测试；依赖 CVE 数据库比对。本文不把未动态验证项写成已确认漏洞。

## 5. 修复闭环记录（2026-12-16）

本节对应本地 main 上 e8e85fb 及其后本次整理的工作树。上文保留初审时的观察。下表中 A 代表 `android/app/src/main/java/com/bitseed/magnetviewer/`，T 代表 `android/app/src/test/java/com/bitseed/magnetviewer/`。

| 项目 | 实现文件与处理 | 新增或更新的验证及结果 |
|---|---|---|
| SEC-01 | `core/config.py`、`core/session.py`，以及 `A/engine/ProxyConfig.kt`、`A/engine/ProxySwig.kt`、`A/engine/ProxyProbe.kt`、`A/engine/BtEngine.kt`、`A/ui/magnet/MagnetViewModel.kt`、`A/ui/settings/SettingsScreen.kt`。启动、随机端口回退、热切换共用策略。启用有效代理时开启匿名模式，禁用 DHT、LSD、UPnP、NAT-PMP，关闭后恢复发现与映射偏好。Android 先加载设置再恢复任务，探活失败保留代理。 | `tests/session_test.py` 117 项通过，覆盖启动、切换、映射覆盖。桌面 libtorrent 2.1.1 原生回读 HTTP/SOCKS5 × 两种映射偏好 × 开关开共 12 次通过。`T/engine/ProxyMappingTest.kt`、`T/engine/ProxyProbeTest.kt` 覆盖会话策略及不可达时保留代理。 |
| SEC-02 | `A/MainActivity.kt`、`A/ui/magnet/MagnetScreen.kt`、`A/ui/magnet/MagnetViewModel.kt`、`A/data/TorrentImportHelper.kt`。只保留一个待确认项，净化摘要，确认后才解析。限制正在进行的导入，UUID 临时文件同目录原子改名，失败或取消时清理未接收副本。 | `T/core/OverhaulFeaturesTest.kt` 验证取消、重复确认、待确认项不被替换、同毫秒四路写入内容及文件名隔离、超限、空文件、读取中断清理，均通过。 |
| SEC-03 | `core/stream_server.py` 在线程启动前非阻塞准入，默认 32 条连接，满额返回 503 并关闭，线程结束或启动异常归还名额。 | `tests/smoke_test.py` 实测 32 条空闲连接后第 33 条收到 503，释放后带令牌的 Range 和全量请求返回 206、200。 |
| SEC-04 | `core/models.py`、`A/core/model/TorrentFile.kt` 过滤 Unicode Cc/Cf。`ui/status_panel.py`、`ui/preview_pane.py`、`ui/downloads_pane.py`、`ui/preview_player.py`、`ui/gallery.py` 六处标签显式使用纯文本。 | `tests/smoke_test.py` 覆盖换行、ESC、双向控制符及中文和 emoji 保留。`android/tools/gen_parity_fixtures.py` 与 `android/app/src/test/resources/parity/parity.json` 新增两条路径用例，含补充平面格式符，跨端对拍通过。 |
| SEC-05 | `core/parser.py` 先 stat 再限读 32 MiB + 1 字节。 | `tests/smoke_test.py` 用超限文件和打开断言验证先拒绝，并检查 read 的实际参数。另模拟 stat 低报大小，实测仍抛出包含 32 MB 的 ValueError。 |
| SEC-06 | `core/states.py`、`A/core/states/TaskStates.kt`、`A/ui/settings/SettingsScreen.kt`。保留默认开启，修正 HTTP/HTTPS 类型及哈希披露提示。 | 核对双方默认值及文案，沿用 `T/data/SettingsStoreTest.kt`、`T/core/DesktopParitySelfCheckTest.kt` 和 `T/core/OverhaulFeaturesTest.kt` 的默认值及合并用例，未新增文案自动化。公共 Tracker 仍会接收哈希，其中 3 条为 HTTP。 |
| FileProvider | `android/app/src/main/res/xml/file_paths.xml`、`A/data/FileExport.kt` 仅接受缓存下 downloads 和 .preview 中的规范路径。 | `T/core/OverhaulFeaturesTest.kt` 验证允许目录、同前缀兄弟目录、越界路径、任务及导入文件。`aapt2 dump xmltree` 确认 Debug APK 仅包含上述两个根。 |

### 门禁与验证边界

- 基线首次契约检查 206 通过、2 失败，当前用户注册表不可写。改用真实的临时 QSettings INI 后，契约 208、主题 16、持久化 99、会话 113、代理 55 全过。Android 本机 Gradle 9.1.0 基线构建成功，单测任务命中 UP-TO-DATE。首轮全量回归仅 GUI 配置相关断言失败。最终由 `test_support.py` 为 `tests/contract_check.py`、`tests/gui_feature_test.py` 和 `tests/close_lag_test.py` 隔离配置，GUI 275 项通过。
- 最终桌面契约 208/208，主题 16/16，`regression_run.py` 27/27，无跳过。夹具 15 组 165 条，生成后 `--check` 通过。
- Windows 本机 `gradle.bat -p android :app:testDebugUnitTest :app:assembleDebug` 成功。36 个测试类、378 项、失败 0、错误 0、跳过 0，产物为 `android/app/build/outputs/apk/debug/app-debug.apk`。
- 桌面写入原生 force_proxy。Android 经 javap 核对，libtorrent4j 2.1.0-39 未暴露此枚举，两个 ABI 的原生库也未找到该键名。Android 的 forceProxy 为应用层策略，显式要求节点、Tracker、主机名走代理，禁用入站 TCP/uTP 及上述发现和映射。不据此推断与桌面原生选项完全等价。未做公网抓包、Android 真机或模拟器交互测试。
