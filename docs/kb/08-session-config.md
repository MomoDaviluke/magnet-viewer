# 08 会话、网络与配置（Session / Config）

> 知识单元 ID: `magnet-viewer-08-session-config` ｜ 层: knowledge ｜ 证据: `core/session.py:1-60,150-260,330-430,540-660,700-800,816-880`、`core/config.py`、`core/proxycheck.py`、`core/inbound.py`

# 功能名
libtorrent 会话生命周期 + 网络参数装配（代理/加密/入站/连接限制）+ `QSettings` 配置读写。
这是「下载为什么连不上」的**第一诊断面**：多数「下载慢/无 peer」根因都在本层参数，而非调度器。

# 生效条件
- 程序启动构造 `SessionCore`（`core/session.py`）
- 用户改设置（代理/端口/限速/缓存/清理）→ `ConfigStore` 写 `QSettings` → 会话热重载
- 任何「有 peer 没速度」「做种报错」「入站不连通」类问题

# 子功能
1. **会话装配**：`lt.session(...)` + alert 掩码订阅 + `listen_interfaces`（默认 `0.0.0.0:<port>, [::]:<port>`）+ 加密策略 + 连接上限 + 代理。
   构造顺序有硬依赖：**先设 proxy，再 set_settings**（代理参数在 settings pack 里）。
2. **代理参数**：`lt_proxy_settings(cfg)`（被 `core/session.py:31` import）产出 `lt.proxy_settings`；
   类型映射 `SOCKS5 / SOCKS5_PW / HTTP / HTTP_PW`；`proxy_hostname`/`proxy_port`/`proxy_username`/`proxy_password`（DPAPI 解出）。
   支持 `proxy_peer_connections` / `proxy_hostnames` / `proxy_tracker_connections` 三个子开关。
3. **入站自检**：`core/inbound.py` —— 探测本机端口可达性（NAT/UPnP 映射状态），结果经 `_InboundBridge` 回 UI。
   做种失败的诊断入口（外部能否连回本机）。
4. **代理自检**：`core/proxycheck.py` —— 实际发起一次经代理的探测连接，区分「代理配置错」与「目标站不可达」。
5. **连接限制与限速**：`connections_limit` / `active_downloads` / `active_seeds` / `active_limit` /
   `download_rate_limit` / `upload_rate_limit`（单位 bytes/s，0=不限）。
   ⚠ **`download_rate_limit` 同时作用于元数据获取**（见 [06](06-metadata-cache.md)），合规实验别预限速。
6. **DHT/路由表快照**：`save_dht_state` 写 `.dht_state`、启动 `load_dht_state` 读回（**桌面专有**；安卓 libtorrent4j 2.1.0-39 未绑定 `load_state`）。
7. **配置存储**：`core/config.py` `ConfigStore` 基于 `QSettings`（组织名/应用名），键值默认值集中在一处；
   `DEFAULTS` 与读取函数是唯一真源，UI 不直接拼键名。
8. **缓存目录/配额配置**：`cache_dir`、`cache_mode`（convert/hold）、`cache_quota_bytes`、`cache_keep_preview`；
   默认目录 `<Downloads>/magnet-viewer`，用户可改（守卫见 [10](10-cache-governance.md)）。

# 执行
```
启动:
  cfg = ConfigStore()
  ses = SessionCore(cfg)
    1) 代理：cfg 有 proxy → lt.proxy_settings（DPAPI 解密密码）
    2) session 参数：listen_interfaces / 加密 / 连接上限 / 限速
    3) DHT：load_dht_state('.dht_state')（缺失则冷启动，首轮 peer 发现慢属正常）
    4) alert 循环线程启动（掩码订阅，含 metadata_received / torrent_finished / save_resume_data）
    5) 周期 resume_sweep（节流写 fastresume）

改设置:
  ConfigStore.set(key, value) → QSettings 落盘 → SessionCore.apply_settings() 热重载
  代理类改动需重建会话或重设 proxy（顺序：proxy 先于 settings pack）

退出:
  SessionCore.shutdown():
    1) 停 alert 循环
    2) save_dht_state('.dht_state')
    3) 各任务 save_resume_data → drain（≤3s，幂等）
    4) session 析构（2s join）
```
关键方法：`SessionCore.__init__`、`start`、`apply_settings`、`metadata_watchdog`（`:743`）、`resume_sweep`（`:816`）、`shutdown`。

# 验证方式
```bash
# 会话专项（shutdown 四步/有界 join/drain 恰一次/看门狗不看暂停完成态）
.venv/Scripts/python.exe tests/session_test.py
# 代理 A/B 对照（配置错 vs 目标不可达）
.venv/Scripts/python.exe tests/proxy_ab_test.py
# 入站能力自检
.venv/Scripts/python.exe tests/inbound_test.py
# 配置读写与默认值
.venv/Scripts/python.exe tests/config_test.py
```
判据：`session_test` 断言 shutdown 四步顺序与 drain 恰好一次；`proxy_ab_test` 能在 A/B 两组下区分归因。

# 不适用条件
- **`listen_interfaces` 绑定失败不应崩程序**：端口占用要降级提示并继续（预览仍可下载），不要 raise。
- **`apply_settings` 不是全量重建**：只有代理/加密/监听类改动需要重建会话；限速/连接数可热更。
- **`.dht_state` 缺失是正常冷启动**：不要把它当错误；首轮 peer 发现慢（数十秒）是 DHT 固有方差。
- 安卓端不移植 DHT 快照与部分桌面专有参数（见 [22](22-android-porting.md)）。

## 复用速查
- 「有 peer 没速度」：先查限速 + 代理 + 加密策略，再看调度器
- 「做种报错」：跑 `inbound_test` 看端口可达性，再查防火墙/NAT
- 「代理开了反而全断」：跑 `proxy_ab_test` 做 A/B 归因
- 配置键名：只从 `core/config.py` 读，UI 不硬编码字符串
- 契约：`docs/contract_spec.md` 会话与设置节；双端对应 `data/Settings.kt`

## 陷阱
- **代理设置顺序**：`set_settings` 的 pack 里含代理参数；先 set_settings 再设 proxy 会被覆盖。
- **`download_rate_limit` 会拖垮元数据阶段**：磁力链解析在限速下可能超时，误判为「无做种」。
- **`metadata_watchdog` 只看未完成态**：暂停/停止/完成/失败任务不触发 90s 超时，否则会误杀用户主动暂停的任务。
- **代理密码走 DPAPI**：`secretbox.decrypt` 失败返回空串（不抛），表现为「代理认证失败」而非崩溃——排查时先确认密文是否可解。
- 别把 `QSettings` 当高频写入介质：每次 `set` 都可能落注册表/ini，批量改配置要合并写。
