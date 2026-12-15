# 06 元数据缓存与解析编排

> 知识单元 ID: `magnet-viewer-06-metadata-cache` ｜ 层: knowledge ｜ 证据: `core/metacache.py:47-96,153-215,242-331,379-469`、`core/resolver.py:132-466`、`core/parser.py`

# 功能名
磁力链/种子的**解析编排**与**元数据缓存**：磁力链通过 DHT + BEP-9 `ut_metadata` 拿 info 段（几十 KB），
拿到后落 `<cache>/.meta/<ih>.torrent`，下次同一磁力链**免网络往返**直接注入；解析用 gen 换代防旧结果覆盖新任务。

# 生效条件
- 用户输入磁力链或 `.torrent` → `ResolverCore.resolve`（`core/resolver.py:132`）
- 磁力链必须有在线 Peer（0 做种拿不到元数据，默认 90s 超时）
- 元数据缓存命中需要 `<cache>/.meta/<ih>.torrent` 存在且可解码

# 子功能
1. **两入口解析**：`resolve(source)`（`core/resolver.py:132`）按来源分派——本地 `.torrent` 走后台线程 `core/parser.py`，先检查文件大小，最多读取 32 MiB + 1 字节，超出 32 MiB 拒绝解码；
   磁力链走 `add_torrent` + `upload_mode` + 等 `metadata_received_alert`。
2. **gen 换代防竞态**：`begin_resolve()`（`:148`）在 `:201` 执行 `reg.gen += 1`；旧解析完成后必须**自弃**（比对 gen）。
   三类旧任务处置：下载任务（含 META_FETCH 等待）→ 保留运行仅换焦点；已就绪 review 任务 → pause + `upload_mode` 降级；
   未就绪 review 任务 → 移除句柄并丢弃记录。
3. **元数据缓存三链路**：`core/metacache.py`
   - `META_SUBDIR = ".meta"`（`:47`）、`meta_dir` `:73`、`meta_path` `:78`、`safe_meta_path` `:88`（防穿越）
   - `read_meta` `:126` / `write_meta` `:138` / `invalidate_meta` `:102` / `has_meta` `:96`
   - `encode_meta` `:153` / `decode_meta` `:202`——**自研 bencode**，不用 `lt.bencode`
4. **唯一正确的注入写法**：`params_from_ti(ti, save_path, *, upload_mode=False, ...)`（`:295`）
   新建 `lt.add_torrent_params()`，**只设 `ti` + `save_path`**。
   ⚠ 混合 v1+v2 种子往 `parse_magnet_uri` 塞 `ti`、或带 `ti` 回灌 `url` 都必抛 `mismatching info-hash`。
5. **混合 v2 别名路由**：`alias_keys(ti)`（`:242`）返回多个键；混合种子 `info_hash()` 返回 **v2 截断 20 字节 ≠ v1**，
   查表必须多落别名（`_matches_key` `:273` 做匹配）。
6. **LRU 淘汰 + 损坏自愈**：`maybe_prune`（`:415`）/`prune_meta`（`:469`）按 `META_MAX_FILES` 清理；
   损坏的缓存文件**按未命中处理并静默重建**，绝不阻断解析；命中率统计 `stats` `:513`/`hit_rate` `:519`。
7. **落盘时机**：元数据到达后**任何任务类型都先落 `.meta`**（写失败无副作用）；下载任务还要 `request_resume` 让 fastresume 带 info 段。
8. **超时看门狗**：per-task 计时（`resolve_started`，默认 90s，记录级可覆盖），由 `core/session.py:743` `metadata_watchdog` 执行；
   暂停/停止/完成/失败态任务**不看门**。

# 执行
```
resolve(source):
  begin_resolve()                    # gen += 1，旧当前任务按类型处置
  来源是 .torrent → 后台线程 bdecode → 命中既有下载任务则只切焦点
  来源是磁力链:
    解析 URI 取 ih；命中既有下载任务 → 只切焦点
    save_path = .preview/<ih>; flags |= upload_mode
    无 tr= 时注入 BOOTSTRAP_TRACKERS（5 条 udp）；extra_trackers 开启再追加 FALLBACK_TRACKERS（5 条 http/https）
    .meta 命中 → params_from_ti(ti) 直接注入（免 DHT 往返）→ 走「元数据到达」快路径
    否则 add_torrent 等 metadata_received_alert

on_metadata_received(rec):            # core/resolver.py:384
  幂等：rec.result 已存在则跳过
  清单构造：单文件不套前缀；真多文件剥根段；路径净化（safe_rel_path 在分段判定前剔除 Unicode Cc、Cf 字符）；total_size 排除 .pad
  元数据先落 .meta
  下载任务 → 保持 PAUSED 或 DOWNLOADING；更新清单；request_resume；激活下载
  review 任务 → READY（桌面）
  是当前焦点 → 发射 on_metadata
```
关键函数：`resolve` `:132`、`begin_resolve` `:148`、`connect_peer` `:316`、`on_download_finished` `:355`、
`on_metadata_received` `:384`；缓存侧 `info_hash_of` `:215`、`load_torrent_info` `:331`、`save_torrent_info` `:379`。

# 验证方式
```bash
# 缓存专项：编解码往返/防穿越/损坏自愈/LRU/命中率/冷热解析实测/重启恢复含 info
.venv/Scripts/python.exe tests/perf_cache_test.py
# 解析编排专项（假会话）：换代四分支/gen 自弃/两入口/超时链/完成链
.venv/Scripts/python.exe tests/resolver_test.py
# 端到端：本机做种 + 磁力链解析（无需外网）
.venv/Scripts/python.exe tests/local_magnet_test.py
# 混合 v2 × 两入口矩阵
.venv/Scripts/python.exe tests/hybrid_v2_test.py
```
判据（实测）：冷解析 **0.31s → 热解析 0.005s**（同一磁力链二次解析零网络往返）；`perf_cache_test` 69 项通过。

# 不适用条件
- **纯 v2 种子**（仅 `file tree`）不支持 → `parser.is_pure_v2()` 给明确报错，替代原先的 `KeyError: b'length'`。
- **缓存只许加速不许致败**：安卓加种注入失败 → 摘缓存退基线重试；桌面同理，任何缓存异常按未命中处理。
- `.meta` 只缓存 **info 段与 tracker 列表**，不缓存用户数据；非法键按未命中处理，**绝不拼路径**（防穿越）。
- `download_rate_limit` 同样作用于元数据获取：做合规实验别预限速；收到 `metadata_received_alert` 立即 pause+remove（64KB/s 护栏兜底）。

## 复用速查
- 解析慢/重复拉元数据：查 `.meta/<ih>.torrent` 是否命中 → `metacache.hit_rate()`
- 混合 v2 报 `mismatching info-hash`：改成 `params_from_ti` 唯一写法
- 旧解析污染新任务：查 `begin_resolve` 的 gen 自弃
- 契约伪代码：`docs/contract_spec.md:18-83`（磁力解析状态机全节）

## 陷阱
- **往 `parse_magnet_uri` 塞 `ti` 必崩**（混合种子），这是 libtorrent 2.1.x 硬事实，不是用法问题。
- **`save_info_dict` 的 info 段是有符号 int 元组** → 自研 bencode 不认 tuple → resume 静默失败。
  修复点：`core/resume.py` 的 `normalized_resume`；**`persist.request_resume` 与 `session.shutdown` 两处都要 `save_info_dict`**。
- **`lt.bencode` 不能用于缓存编码**：它把 bytes 当裸字符串，与 bencode 规范不符 → 一律 `core/parser.py` 自研实现。
- **90s 超时文案「无做种」是措辞陷阱**：它其实是「peer 发现全断」的兜底文案；DHT 冷启动方差极大，短窗口 0 peer 不能当结论（给 120-150s）。
- **`.meta` 与 `.dht_state` 在 `CLEANUP_KEEP` 保留名单里**（可重建但极贵）——清理缓存时绝不能被删。
