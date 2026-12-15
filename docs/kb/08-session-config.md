# 08 会话、网络与配置（Session / Config）

> 知识单元 ID: `magnet-viewer-08-session-config` ｜ 层: knowledge ｜ 证据: `core/session.py:217-260,321-380,441-470,483-545`、`core/config.py:19-57,94-170`、`core/proxycheck.py`、`core/inbound.py`、`core/cache_guard.py:22-86`

# 功能名

libtorrent 会话生命周期 + 网络参数装配（代理/加密/入站/连接限制）+ `QSettings` 配置读写。
这是「下载为什么连不上」的**第一诊断面**：多数「下载慢/无 peer」根因都在本层参数，而非调度器。

> **2026-10-20 校正**：本章旧版存在三类错误，已全部回源码修正 —— ①把类名写成不存在的 `ConfigStore`（真名 `AppConfig`，`core/config.py:146`）；
> ②把 `cache_quota_bytes`/`cache_keep_preview` 当成真实配置键（**不存在**，真实键见下表）；
> ③引用了不存在的测试脚本 `tests/proxy_ab_test.py`、`tests/config_test.py`。旧文所述「默认目录 `<Downloads>/magnet-viewer`」亦错，真值见 `ui/main_window.py:103-104`。

# 生效条件

- 程序启动构造 `SessionCore`（`core/session.py:321`），由 `SessionManager`（`core/fetcher.py:77`）持有一份
- 用户改设置（代理/限速/端口映射）→ `AppConfig.set` 写 `QSettings` → `apply_*` 热重载
- 任何「有 peer 没速度」「做种报错」「入站不连通」类问题

# 子功能

## 1. 会话装配（`build_session_settings`，`core/session.py:217`）

签名：`build_session_settings(listen_port, active_downloads, proxy=None, port_mapping=False, listen_interface="") -> dict`。
libtorrent **2.1.x 用 dict 配置**（`settings_pack` 已移除），顺序有意义：
基线（listen/connections_limit 300/alert_queue_size 5000/active_downloads）
→ `PEER_DISCOVERY_SETTINGS` → `THROUGHPUT_SETTINGS` → **最后** `session_proxy_settings(proxy, port_mapping)`（代理能覆盖 `proxy_*` 键，必须最后写）。

## 2. 端口回退（`SessionCore.start`，`core/session.py:333-363`）

固定端口构造失败（`OSError`/`RuntimeError`，最常见是 6881 被占）→ **回退随机端口**（`listen_interfaces = 无显式网卡时 0.0.0.0:0，否则使用绑定地址的随机端口`）重试一次；
第二次仍失败**不再降级**，记日志后抛 `RuntimeError` 带两级原因。**这是唯一的两级回退，没有第三条路。**

## 3. 代理参数（`lt_proxy_settings`，`core/config.py` 尾部）

类型映射 `LT_PROXY_TYPES = {"none":0,"socks4":1,"socks5":2,"socks5_pw":3,"http":4,"http_pw":5}`（`core/config.py:74`）。
有用户名时自动升级为 `*_pw` 变体（`:229-231`）。子开关：`proxy_peer_connections`（= `proxy_peer`，隐私关键）、
`proxy_tracker_connections=True`（恒定开启）。密码经 DPAPI 解出后传入。
启动和热切换统一在 session_proxy_settings 叠加隐私策略。有效代理启用 force_proxy、anonymous_mode，关闭 DHT、LSD、UPnP、NAT-PMP。此时修改端口映射只记住偏好，关闭代理时恢复发现和映射偏好。

## 4. 热更新入口（`SessionCore`，只有三个）

| 方法 | 行 | 热更内容 |
|---|---|---|
| `apply_proxy(proxy)` | `:483` | 整套代理设置（`ses.apply_settings(session_proxy_settings(...))`） |
| `apply_rate_limit(kbps)` | `:501` | `download_rate_limit`（**× 1024 → bytes/s**，0=不限） |
| `apply_port_mapping(enabled)` | `:517` | `enable_upnp` + `enable_natpmp` |

**没有 `apply_settings()` 这种全量重载方法**（旧版本章曾写，属臆造）。加密策略/`connections_limit`/`listen_interfaces`
在 `build_session_settings` 里一次性构造，**改动需重建会话**。

## 5. 入站自检与代理自检

- `core/inbound.py` —— 探测本机端口可达性（NAT/UPnP 映射状态），结果经 `ui/inbound_host.py` 的 `_InboundBridge` 回 UI。
  2026-09-18 诊断结论：本机路由器 UPnP 不可用 → 客户端开关**必要但不充分**，需引导用户手动端口转发。
- `core/proxycheck.py` —— 实际发起一次经代理的探测连接，区分「代理配置错」与「目标站不可达」。
  结论注入 `SessionCore._proxy_reason`，`超时文案`会点明代理根因。

## 6. DHT 路由表快照

`DHT_STATE_FILE = ".dht_state"`（`core/session.py`），`DHT_STATE_FLAGS = save_dht_state` ——
**只持久化 DHT 路由表，绝不回灌 settings**（`core/session.py:41-45` 注释写明：回灌旧 settings 会盖掉本次限速/代理/吞吐参数，
历史教训是「代理切回直连后 tracker 仍走旧代理」）。方法 `_load_dht_state`（`:441`）、`_save_dht_state`（`:464`）。
**桌面专有**：libtorrent4j 2.1.0-39 未绑定 `load_state`，安卓存得下读不回，故未移植。

## 7. 配置存储（`core/config.py`）

类名 **`AppConfig`**（`:146`，不是 `ConfigStore`），`QSettings("Bitseed", "MagnetViewer")` → Windows 注册表
`HKEY_CURRENT_USER\Software\Bitseed\MagnetViewer`。

**真实配置键全表（20 个，`DEFAULTS`，`core/config.py:19-57`）**：

| 键 | 默认 | 类型 | 含义 / 生效时机 |
|---|---|---|---|
| `proxy_type` | `"none"` | str | none/socks5/http |
| `proxy_host` | `""` | str | |
| `proxy_port` | `1080` | int | |
| `proxy_user` / `proxy_pass` | `""` | str | `proxy_pass` 经 DPAPI 加密落盘 |
| `proxy_peer` | `True` | bool | peer 连接也走代理（隐私关键） |
| `metadata_timeout` | `90` | int | 磁力元数据超时（秒），保存即生效 |
| `cache_dir` | `""` | str | 空 = 系统临时目录/`magnet_viewer_cache`；**重启生效** |
| `clear_cache_on_exit` | `False` | bool | 退出时清理预览缓存 |
| `default_concurrency` | `3` | int | 默认并发下载数；**重启生效** |
| `download_dir` | `""` | str | 空 = 缓存目录/downloads；**重启生效** |
| `seed_after_complete` | `False` | bool | 完成后继续做种 |
| `download_rate_limit` | `0` | int | KB/s，0=不限；**保存即热更新** |
| `cache_limit_mb` | `2048` | int | 预览缓存上限 MB，0=不限；**下次切换预览文件时生效** |
| `preview_cache_mode` | `"convert"` | str | convert/hold（`core/cache_mode.py:8-10`）；**下次关闭预览时生效** |
| `logging_enabled` | `True` | bool | 保存即生效 |
| `ui_theme` | `"light"` | str | light/dark/system，保存即热切换 |
| `port_mapping` | `True` | bool | UPnP/NAT-PMP；**2026-10-13 性能实测后默认改为开启**，保存即热生效 |
| `listen_interface` | `""` | str | 出口网卡 IP，空=IPv4、IPv6 双栈；**会话启动时固定，重启生效** |
| `extra_trackers` | `True` | bool | 追加 HTTP/HTTPS 兜底 tracker；**下次添加任务时生效** |

> ⚠ 本章旧版列出的 `cache_mode` / `cache_quota_bytes` / `cache_keep_preview` **都不是配置键**。
> 缓存上限的真名是 `cache_limit_mb`，缓存模式的真名是 `preview_cache_mode`。

## 8. 配置键注册机制（`register_config_key`，`core/config.py:94`）

领域模块可在启动时声明自己的键：`register_config_key(key, default, validator=None)`。
- 能推断 bool/int/str 时同步登记 `_TYPES`（QSettings 读取类型；**bool 必须先判**，因 bool 是 int 子类，`:83-91`）
- `validator` 只在**读取侧**生效：非法值 `get` 时回落 default + `log_warning`，**绝不抛异常打断 UI**（`:126-143`）
- **重复注册同键：拒绝，首注册者胜**并留痕（防 import 顺序决定默认值）
- 空键名/validator 不可调用 → 直接 `ValueError`/`TypeError`（编程错误必须在注册点炸）

# 执行

```
启动:
  cfg = AppConfig()                                   core/config.py:146
  cache_dir = cfg.get("cache_dir") or <tempdir>/magnet_viewer_cache   ui/main_window.py:101-104
  ensure_cache_dir(cache_dir)                         core/cache_guard.py:62（拒绝盘根/用户目录）
  ses = SessionCore(SessionDeps(...))                 core/session.py:321
    start():                                          :333
      settings = build_session_settings(listen_port, active_downloads, proxy,
                                        port_mapping, listen_interface)   :217
      lt.session(settings)  ── 失败 → 回退 :0 重试一次 ── 仍失败 → RuntimeError  :339-363
      _load_dht_state(ses)                            :441
      tasks = tasks_loader(); 逐条 restore_task（损坏不阻断）  :364-375
      running = True → alert 循环线程启动              （含 metadata_received / finished / save_resume_data 分发）

改设置（热更新三条路）:
  apply_proxy(proxy)            :483   → ses.apply_settings(session_proxy_settings(proxy, port_mapping))
  apply_rate_limit(kbps)        :501   → ses.apply_settings({"download_rate_limit": kbps*1024})
  apply_port_mapping(enabled)   :517   → ses.apply_settings({"enable_upnp":…, "enable_natpmp":…})
  （其余键：改缓存目录/并发/下载目录/监听网卡 → 重启；cache_limit_mb → 下次切预览；preview_cache_mode → 下次关预览）

退出:
  _save_dht_state(d.ses_get())    :544
  shutdown 四步见 [07](07-persistence-resume.md)（2s join + drain ≤3s + 析构 + 停流服务）
```

# 验证方式

```bash
# 会话专项（shutdown 四步/有界 join/drain 恰一次/看门狗不看暂停完成态/端口回退）
.venv/Scripts/python.exe tests/session_test.py
# 入站能力自检（内网 IP 枚举 / SSDP 探测 / 手动转发文案；不依赖真实网络结果）
.venv/Scripts/python.exe tests/inbound_test.py
# 代理可用性自检（SOCKS5 真握手判定 / 会话接线 / 看门狗文案追加代理根因）
.venv/Scripts/python.exe tests/proxycheck_test.py
# 吞吐参数自洽（build_session_settings 逐键断言 + 回环端到端不劣化）
.venv/Scripts/python.exe tests/throughput_test.py
# 配置层实测（注册机制/validator/类型顺序）
.venv/Scripts/python.exe tests/contract_check.py      # [6] register_config_key / [7] theme 注册表
```

判据：全部退出码 0。`session_test` 断言 shutdown 四步顺序与 drain 恰一次；
`contract_check` 的 `[6]` 段验 `register_config_key` 的六条语义（含「首注册者胜」与空键名抛错）。

> ⚠ **`contract_check` 的 `[6]` 段依赖 QSettings 可写**：无注册表写权限的会话里会稳定 2 项 FAIL
> （`validator 放行合法值（42 原样读回）`、`无 validator 的键：读值零行为变化`），`QSettings.status()` 为 `AccessError`。
> 这是**环境**不是代码回归——判据是先看 `cfg.q.status()`。

# 不适用条件

- **`listen_interface` 绑定失败不应崩程序**：`start()` 里端口失败有随机端口回退；但绑定到**不存在的网卡 IP** 属参数错误，
  会走同一回退路径（第二次仍失败才抛）。
- **只有三个 `apply_*` 热更新入口**：不要以为改了 `DEFAULTS` 就自动生效，也不要臆造全量 `apply_settings()`。
- **`.dht_state` 缺失是正常冷启动**：不要当错误；首轮 peer 发现慢（数十秒）是 DHT 固有方差。
- **安卓不移植 DHT 快照与部分桌面专有参数**（见 [16](16-android-port.md)）。
- **`download_rate_limit` 会同时拖垮元数据阶段**（磁力链解析在限速下可能超时，误判为「无做种」）。

## 复用速查

- 「有 peer 没速度」：先查限速 + 代理 + 端口映射，再看调度器（[04](04-playback-scheduling.md)）
- 「做种报错」：跑 `inbound_test` 看端口可达性，再查防火墙/NAT
- 「代理开了反而全断」：跑 `proxycheck_test` 做 A/B 归因；看 `SessionCore._proxy_reason`
- 「下载慢」：第一嫌疑是 `port_mapping` 被关（v1.1.1 实测关闭时前 66s 仅 1–10KB/s，开启后跳到 1.5MB/s）
- 配置键名：只从 `core/config.py` 的 `DEFAULTS` 读，UI 不硬编码字符串
- 契约：`docs/contract_spec.md` 会话与设置节；双端对应 `data/Settings.kt`

## 陷阱

- **代理设置顺序**：`build_session_settings` 里代理**最后** update（`core/session.py:250`）——它能覆盖 `proxy_*` 键；
  若把代理挪到前面写，会被后续基线条目盖掉。
- **`download_rate_limit` 单位是 bytes/s**，配置里的键是 **KB/s**：`apply_rate_limit` 内 `×1024`（`:511`）。手写 `apply_settings` 时漏乘 = 1000 倍误差。
- **`metadata_watchdog` 只看未完成态**（`core/session.py:743`）：暂停/停止/完成/失败任务不触发超时，否则会误杀用户主动暂停的任务。
- **代理密码走 DPAPI**：`secretbox` 解密失败返回空串（不抛），表现为「代理认证失败」而非崩溃——排查先确认密文可解。
- **`DHT_STATE_FLAGS` 只能是 `save_dht_state`**：一旦加上 settings 位，下次启动会回灌旧配置，症状是「改了设置重启又变回去」。
- **别把 `QSettings` 当高频写入介质**：每次 `set` 都 `sync()` 落注册表（`core/config.py:165-170`），批量改配置要合并写。
- **`cfg.set` 静默失败**：只做 `setValue`+`sync()`，无返回值无异常；`AccessError` 时表现为「改了设置没反应」。确认落盘要 `reg query` 或断言 `status()`。
