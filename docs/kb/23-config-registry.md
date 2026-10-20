# 23 配置项注册表与双端对照（Config Registry）

> 知识单元 ID: `magnet-viewer-23-config-registry` ｜ 层: knowledge ｜ 证据: `core/config.py:19-75,94-170,214-239`、`ui/settings_dialog.py:512-535`、`ui/main_window.py:101-146`、`core/session.py:217-260,483-535`、`android/app/src/main/java/com/bitseed/magnetviewer/data/SettingsStore.kt:55-97,225-245`

## 功能名

**桌面 20 个配置键 + 安卓 14 个键**的完整注册表：每键的默认值、QSettings 类型、生效时机、是否加密、libtorrent 映射、热更新入口、安卓移植状态。
再加 `register_config_key` 动态注册机制与「加一个新设置项」的标准动作。

这一章存在的理由：**「改了设置不生效」是本项目最高频的排障类型**，而配置信息此前散在 [08](08-session-config.md)（会话装配）、[15](15-ui-settings-effects.md)（生效时机）、[22](22-glossary.md)（术语）三处，冷启动无法一页定位。

## 生效条件

- 排查「设置保存了但行为没变」
- 新增/删除/重命名一个配置项
- 判断某个配置项在安卓端有没有对应实现
- 确认某个默认值（尤其 `port_mapping=True` 这类被实测改过的）

## 子功能

### 1. 桌面 20 键总表（唯一真源 `core/config.py:19-57` `DEFAULTS`）

| # | 键 | 默认 | `_TYPES` | 加密 | 生效时机 | 写入侧 | libtorrent / 消费点 |
|---|---|---|---|---|---|---|---|
| 1 | `proxy_type` | `"none"` | str | | 保存即生效 | `_save:512` | `LT_PROXY_TYPES` 映射整型（`config.py:74`） |
| 2 | `proxy_host` | `""` | str | | 保存即生效 | `:513` | `proxy_hostname` |
| 3 | `proxy_port` | `1080` | int | | 保存即生效 | `:514` | `proxy_port` |
| 4 | `proxy_user` | `""` | str | | 保存即生效 | `:515` | `proxy_username`；有值自动升级 `*_pw` 类型（`:229-231`） |
| 5 | `proxy_pass` | `""` | str | **DPAPI** | 保存即生效 | `:516` | `proxy_password`（读时 `unprotect`，`:159-162`） |
| 6 | `proxy_peer` | `True` | bool | | 保存即生效 | `:517` | `proxy_peer_connections`（隐私关键项） |
| 7 | `metadata_timeout` | `90` | int | | 保存即生效 | `:518` | `SessionManager.apply_metadata_timeout`（秒） |
| 8 | `cache_dir` | `""` | str | | **重启** | `:522` | 空 = `%TEMP%/magnet_viewer_cache`（`main_window.py:103`） |
| 9 | `clear_cache_on_exit` | `False` | bool | | 退出时 | `:523` | `_shutdown_worker` 的 `exit_clear` 分支 |
| 10 | `default_concurrency` | `3` | int | | **重启** | `:524` | `active_downloads`（`build_session_settings`） |
| 11 | `download_dir` | `""` | str | | **重启** | `:525` | 空 = `<cache>/downloads`（`config.py:175-178`） |
| 12 | `seed_after_complete` | `False` | bool | | 新任务 | `:526` | 转正/加任务的 `seed` 参数 |
| 13 | `download_rate_limit` | `0` | int | | **保存即热更新** | `:527` | `apply_rate_limit(kbps)` → `×1024` 成 bytes/s（`session.py:511`） |
| 14 | `cache_limit_mb` | `2048` | int | | **下次切换预览文件** | `:528` | `enforce_preview_limit(limit_mb)`（`cache_quota.py:131`） |
| 15 | `preview_cache_mode` | `"convert"` | str | | **下次关闭预览** | `:529` | `stop_preview` 现读现判（`fetcher.py:628-636`） |
| 16 | `logging_enabled` | `True` | bool | | 保存即生效 | `:530` | `logutil.set_enabled` |
| 17 | `ui_theme` | `"light"` | str | | **保存即热切换** | `:535` | `apply_theme(app, mode)` |
| 18 | `port_mapping` | **`True`** | bool | | **保存即热更新** | `:519` | `apply_port_mapping` → `enable_upnp`/`enable_natpmp`（`session.py:532-533`） |
| 19 | `listen_interface` | `""` | str | | **重启**（会话启动固定） | `:520` | `_listen_host()` 绑出口网卡（`session.py:212`） |
| 20 | `extra_trackers` | `False` | bool | | **下次添加任务** | `:521` | 无 `tr=` 时追加 `FALLBACK_TRACKERS` |

**关键历史变动**：`port_mapping` 默认值 **`False` → `True`**（v1.1.1，`core/config.py:43-49` 注释留证）：实测关闭时同一冷门种子前 66s 仅 1–10KB/s、开启后 69s 起跳到 1.5MB/s——**入站可达是下载速率第一瓶颈**。这是「默认值被实测推翻」的典型，判「下载慢」时必须先确认它没被用户关掉。

### 2. 非配置表的硬编码常量（易被误当配置项）

| 常量 | 值 | 位置 | 说明 |
|---|---|---|---|
| `RECENT_LIMIT` | 15 | `core/config.py:13` | 输入框历史条数（QSettings 里存 JSON，不单独成键） |
| `listen_port` 默认 | 6881 | `core/fetcher.py:80`（`SessionManager.__init__`） | **不在 DEFAULTS**，构造参数默认值 |
| `CACHE_MARKER` | `.magnet_viewer_cache` | `core/cache_guard.py:22` | 受管标记文件名，`contract_check` 冻结 |
| `META_SUBDIR` | `.meta` | `core/metacache.py` | 元数据缓存子目录 |
| `DHT_STATE_FILE` | `.dht_state` | `core/session.py` | 桌面专有 |

### 3. 动态注册机制 `register_config_key`（`core/config.py:94`，ADR-0006）

```python
register_config_key(key: str, default, validator=None) -> None
```

- `default` 写入 `DEFAULTS`；能推断 bool/int/str 时同步登记 `_TYPES`（**bool 必须先判**，因 `bool` 是 `int` 子类）
- `validator` 只在**读取侧**（`AppConfig.get`）生效：非法值回落 default + `log_warning`，**绝不抛异常打断 UI**
- **重复注册同键：拒绝，首注册者胜** + 留痕——防止 `DEFAULTS` 取值依赖模块 import 顺序
- 参数误用（空键名 / validator 不可调用）→ `ValueError`/`TypeError` 在注册点立刻炸
- ⚠ **只在读取侧校验**：写入侧不设卡，设置面板可以把「编辑框里尚未定型的中间值」照常落盘

### 4. 安卓 14 键对照（`SettingsStore.kt:58-97` `SettingsKeys.ALL`）

安卓 `SettingsKeys` 的 `ALL` 实测 **14 个**（`:79-95`），桌面 20 个。**同名 14 个**（Key 名逐字一致）：

`proxy_type` / `proxy_host` / `proxy_port` / `proxy_user` / `proxy_pass` / `proxy_peer` / `download_rate_limit` / `metadata_timeout` / `cache_limit_mb` / `preview_cache_mode` / `ui_theme` / `logging_enabled` / `port_mapping` / `extra_trackers`

**桌面有、安卓无（6 个，平台性差异）**：

| 键 | 安卓为何没有 |
|---|---|
| `cache_dir` | 安卓用应用私有目录，用户不能选；无「缓存目录」概念 |
| `download_dir` | 同上（`DownloadService` 固定落盘根） |
| `clear_cache_on_exit` | 安卓无「退出」语义（`LowMemory` 由系统回收），本机登记为未接线 |
| `default_concurrency` | 安卓不暴露并发数（固定值） |
| `seed_after_complete` | 安卓 `BtEngine` 未接线做种开关 |
| `listen_interface` | 安卓绑 `0.0.0.0`，无多网卡出口选择（`local.properties` 时代已定） |

安卓另有桌面无的键：`SettingsKeys` 之外还有 DataStore 内部键（首次运行标记、`versionCode` 等），**不属于公开配置面**，改前先读 `SettingsStore.kt:225-245` 的加载映射。

### 5. 新增一个设置项 SOP（四步，缺一步就是「保存了不生效」）

```
1) 控件：ui/settings_dialog.py 对应 _group_*（界面/网络/缓存/下载），行标题走 _add_row
2) 落盘：_save() 里加一条 self.cfg.set("<key>", value)（现有 20 条在 :512-535，顺延）
3) 接线：判断它属哪档生效时机
     - 保存即生效 → MainWindow._open_settings 的 exec()==Accepted 分支里调对应 apply_*
     - 需重启     → 构造期读（如 main_window.py:121-135）并在文案里标注「重启生效」
     - 下次切换预览 / 下次关预览 → 传零参回调（如 cache_mode_get）
4) 校验：跑 contracts
     .venv/Scripts/python.exe tests/contract_check.py    # 键不影响契约，但要确认没破坏 [6] 段
     .venv/Scripts/python.exe tests/gui_feature_test.py  # 对话框特征回归（依赖 QSettings 可写）
```

若密码类：必须在 `AppConfig.set/get` 挂 `secretbox.protect/unprotect`（参照 `proxy_pass`，`core/config.py:159-168`）。
若需要读取侧校验：用 `register_config_key(key, default, validator=...)` 而不是在 `get` 里写 if。

## 执行

```
启动读配置（ui/main_window.py:101-146）:
  cache_dir      ← cfg.get("cache_dir") or <tempdir>/magnet_viewer_cache
  download_dir   ← cfg.get("download_dir")   （构造期固定 → 重启生效）
  concurrency    ← cfg.get("default_concurrency")
  cache_mode_get ← lambda（现读现判 → 下次关预览生效）
  port_mapping_get / listen_interface_get / extra_trackers_get ← lambda / 值
  session.start(proxy=cfg.proxy(), metadata_timeout=cfg.get("metadata_timeout"))
  apply_rate_limit(cfg.get("download_rate_limit"))
  logutil.set_enabled(cfg.get("logging_enabled")); setup()

设置面板保存（ui/settings_dialog.py:512-535）:
  连写 20 条 cfg.set(...) → 各 cfg.set 内部 setValue + sync()
  mode = theme.currentData() or "light" → cfg.set("ui_theme", mode) → apply_theme(...) → accept()

保存后热更新（main_window._open_settings 的 Accepted 分支）:
  apply_proxy / apply_metadata_timeout / apply_rate_limit / apply_port_mapping / logutil.set_enabled
```

## 验证方式

```bash
# 配置层实测：注册机制六条语义 + 类型顺序（[6] 段依赖 QSettings 可写）
.venv/Scripts/python.exe tests/contract_check.py
# 设置对话框特征回归（20 条接线 + 主题/缓存模式初值）
.venv/Scripts/python.exe tests/gui_feature_test.py
# 注册表落盘实查（Windows）
reg query "HKCU\Software\Bitseed\MagnetViewer"
# 密码不得明文
reg query "HKCU\Software\Bitseed\MagnetViewer" /s | findstr /i "<测试口令>"

# 单键快速自测（不启 GUI）
.venv/Scripts/python.exe -c "from core.config import AppConfig; c=AppConfig(); c.set('probe','x'); print(c.get('probe'), c.q.status())"
```

判据：
- `reg query` 列出 20 个键；bool 存 `REG_SZ` 的 `"true"/"false"`、int 存 `REG_DWORD`
- 密码 `findstr` **零命中**（有命中 = DPAPI 未生效）
- `c.q.status() == Status.NoError`（`AccessError` = 无写权限，属环境）

> ⚠ **本 harness 的 python 进程写 HKCU 会被拒（`Status.AccessError`）**：此时 `contract_check` 的 `[6]` 段稳定 2 项 FAIL、
> `gui_feature_test`/`close_lag_test` 会因 `cfg.set` 静默失败而大面积 FAIL。**这是环境不是代码回归**——判据先看 `q.status()`。
> 有注册表写权限的会话（或 CI Linux 的 ini 后端）应回到 208/0。

## 不适用条件

- **`cfg.set` 不做校验**：范围/合法性校验都在 UI 控件层（`QSpinBox.range`、`_save` 的主机非空检查）。直接调 `cfg.set` 可写入越界值。
- **`cfg.set` 不检查 `QSettings.status()`**：写失败是**静默**的（`core/config.py:165-170` 只 `setValue`+`sync()`，无返回值无异常）。
- **「保存即生效」只覆盖五类**：代理/元数据超时/限速/日志/主题（+ 端口映射热更新）。并发数、缓存目录、下载目录、监听网卡改了要重启。
- **`cache_limit_mb` 与 `preview_cache_mode` 有延迟**：分别在下次切换预览文件 / 下次关闭预览时读，当前正在跑的预览不受新值约束。
- **安卓 14 键 ≠ 桌面 20 键**：不要假设「桌面加了键安卓就有」，两边各自维护。

## 复用速查

- 「改了设置不生效」→ ①查该键在哪一档生效时机（上表）②查 `cfg.set` 是否真落盘（`q.status()`）③查 UI 是否真的接了这个键（grep `cfg.get("<key>")`）
- 「新增一个设置项」→ 本章 §5 四步 SOP
- 「这个键安卓有没有」→ §4 对照表
- 「某个默认值为什么是这个」→ 查 `core/config.py` 该键行内注释（多数带实测依据）
- 生效时机文案：`ui/settings_dialog.py:158-162`（四档原文口径）

## 陷阱

- **bool 必须先判再判 int**（`core/config.py:83-91`）：`bool` 是 `int` 子类，先判 int 会把 `True` 读成 `1`。
- **Qt6 的 bool 落注册表是 `REG_SZ`**：`"true"/"false"` 字符串，用 `reg query` 别按 `REG_DWORD` 找。
- **`proxy_pass` 读出的是解密后明文**：`get` 里做了 `unprotect`（`:162`），日志/UI 里打印它是泄密。
- **keys 是「逐字冻结」的历史契约**：`DEFAULTS` 注释（`:15-18`）明写「新增键请走 `register_config_key()`，本表只留历史契约」——不要在 `DEFAULTS` 里随手加。
- **`port_mapping` 默认 `True` 是实测裁决**：有隐私诉求的用户会主动关；诊断「下载慢」时先确认它没被关（这是第一瓶颈）。
- **`listen_interface` 留空 = 0.0.0.0**：多网卡/VPN 环境不显式绑定会让 libtorrent 从虚拟网卡绕行出境（实测有 `vgate0`/Hyper-V/TAP 网卡）。
- **`download_rate_limit` 配置单位 KB/s、libtorrent 单位 bytes/s**：`apply_rate_limit` 内 `×1024`；手写 `apply_settings` 漏乘 = 1000 倍误差。
- **`extra_trackers` 只在**无 `tr=`**的磁力链上注入**：带 `tr=` 的磁力链不追加，别以为开了就一定多 tracker。
