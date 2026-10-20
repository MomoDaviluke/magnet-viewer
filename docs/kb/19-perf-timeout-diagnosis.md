# 19 性能与超时诊断（超时链 / 千兆吞吐 / 大块种子）

> 知识单元 ID: `magnet-viewer-19-perf-timeout-diagnosis` ｜ 层: knowledge ｜ 证据: `core/stream_server.py:28-45,84,90,542-558`、`ui/stream_host.py:112,167,286`、`core/session.py:90-249`、`core/scheduler.py:21-36,62,81,373,404`、`core/pieceview.py:48,91,189`、`android/app/src/main/java/com/bitseed/magnetviewer/stream/StreamServer.kt:704,731,743`、`android/app/src/main/java/com/bitseed/magnetviewer/ui/magnet/MagnetScreen.kt:861-862`、`plan/07_large_piece_playback_plan.md`、`plan/08_wait_timeout_diagnosis.md`、`plan/09_gate_root_fix_plan.md`、`plan/10_gigabit_throughput_plan.md`、`plan/11_concurrency_risk_analysis.md`、`README.md:264-331`

# 功能名

「卡住 / 等待超时 / 缓冲不动 / 下载慢」四类症状的**分层归因与取证体系**。它不是一个可调开关，而是三件事的组合：
1. 一条必须严格单调的**超时链**（判据式，不满足即必然失败）；
2. 一套**不污染生产路径的探针**（真句柄、累计量差分、规模外推）；
3. 一组**已实测的常数**（本机栈上限、libtorrent 单块成本、门控轮下限），用来判断「这条数据可疑」而不是「这条数据慢」。

核心结论先行：**本机栈（磁盘 + 回环 + 校验 + 调度/UI 轮询）不是瓶颈**。回环稳态 97.7MB/s、顺序写 2360MB/s、SHA-1 单线程 2581MB/s，调度器 + UI 轮询相对裸引擎只差 4%（且那是 14 倍密轮询 50ms 对生产 700ms）。所以「下载慢」的归因必须落到 **peer 发现 / 会话参数 / 调度窗口 / 消费端超时** 四处，不要再怀疑本机。

# 生效条件

- **超时链**：任何「服务端等待 + 消费端读超时」并存的链路。桌面流服务（`http.server`）+ FFmpeg/Qt 播放器；安卓 StreamServer + ExoPlayer/Media3。
- **千兆吞吐参数**：`build_session_settings()` 建的会话（生产路径）。裸 `lt.session()` 读回全是默认值，不可用于验证。
- **大块种子调度**：piece 长度 ≥1MB 的种子（4MB 块的真机案例）。piece 长度 <1MB 时窗口按 60 块仍够用，字节预算分支不激活。
- **免位图连续前缀**：需要高频（≥20Hz）查询「头部连续可读前缀」的场景——流服务探测、开播门控、进度条着色。低频一次性查询仍可直接 `status().pieces`。
- **探针**：`./.venv/Scripts/python.exe`（managed Python 缺 libtorrent，会假失败）。

# 子功能

## 1. 超时链铁律（判据，不可协商）

必须满足 `停滞判定 < 渐进阈值观测窗口 < 服务端等待上限 < 消费端读超时`。任一环倒挂 = 必然失败，且失败形态是「播放器报错、服务端日志对不上」——极难排查。

实测取值：

| 环节 | 桌面 | 安卓 |
| --- | --- | --- |
| 停滞提前返回 | `STALL_POLLS=10` × `sleep(0.05)` ≈ **0.5s**（`core/stream_server.py:45`） | `STALL_POLLS=10` × `DEFAULT_POLL_MS=50` ≈ 0.5s（`StreamServer.kt:743`） |
| 渐进阈值 | `PROGRESSIVE_MIN=256KB`（`:36`） | `DEFAULT_PROGRESSIVE_MIN_BYTES=256KB` |
| 服务端等待上限 | `wait_timeout=20.0`（`:90`） | `DEFAULT_WAIT_TIMEOUT_MS=20_000L`（`StreamServer.kt:704`） |
| 请求头读超时 | `timeout=15.0`（`:84`） | `READ_TIMEOUT_MS=15_000`（`:731`） |
| 消费端读超时 | FFmpeg 默认（>20s） | `STREAM_READ_TIMEOUT_MS=25_000`、`STREAM_CONNECT_TIMEOUT_MS=5_000`（`MagnetScreen.kt:861-862`） |
| 开播门控 | `GATE_WAIT_TIMEOUT_MS=60_000`（`ui/stream_host.py:167`） | 同语义，走 `MagnetStatusLogic` |

桌面另有两条**独立**的收尾超时，不要与上表混淆：`SHUTDOWN_HARD_TIMEOUT_MS=10000`（`ui/main_window.py:670`，关窗硬超时，实测收尾约 3.8s）；`DEMAND_RENEW_SECS=2.0`（`core/stream_server.py:37`，等待期间每 2s 幂等续期点播）。

**验证这条链的自动化看守**：安卓 `MagnetStatusLogicTest.streamTimeoutBudget_isMonotonic`（改任一端常量必须同步改另一端，否则该测试红）。桌面侧靠 `tests/wait_timeout_test.py` 的 D2-d（`STALL_POLLS` 注释与名义时长一致）。

## 2. 开播门控（gate）与「等不出来」的快速暴露

门控判据 = 「头部连续可读 ≥ max(1MB, 1 个 piece) **且** 整个 moov 尾窗就绪」。它允许无限等（上限 60s），因为慢链路上首块确实可能要十几秒。**真正让「等不出来」快速暴露的是停滞提前返回（~0.5s），不是砍等待上限**——这是 2026-09-18 把安卓 30s 收到 20s 时的明确取舍。

门控轮成本必须恒定（与块数无关）：方案 D = 一次性基线 + 之后只算新增块。实测门控轮 @20k 块 0.919ms→0.0988ms（9.3×）；@400k 块 27.109ms→0.1008ms（269×）；规模增幅 ×29.5→×1.02；绑定调用 5→5（严格相等）；位图物化 3 次→0 次。6.5M 块外推：447ms（占 GUI 63.9%）→ 0.133ms（0.019%）。

## 3. 大块种子（4MB 块）的调度窗口

旧实现的病根不是「没有 deadline」，而是**窗口按块数固定**：`LOOKAHEAD_PIECES=60` 在 4MB 块下等价 240MB 全 ASAP（300MB 文件 80%），头迟迟凑不出连续前缀。真机 4.1GB / 2.4MB/s / 缓冲恒 0.0% / 30s 不出画面，即此。

现行四件套（`core/scheduler.py`）：

| 项 | 值 | 作用 |
| --- | --- | --- |
| `LOOKAHEAD_BYTES` | 16MB（`:22`） | 字节预算窗口；`window_pieces()`（`:39`）= `max(4, min(60, ceil(16MB/piece_len)))` |
| `DEADLINE_STEP_MS` | 400（`:23`） | 递增 deadline：越靠前越早到期，避免整窗同优先级 |
| `TAIL_BYTES_MIN/MAX`、`TAIL_RATIO` | 2MB / 16MB / 0.0025（`:29-31`） | 尾窗按字节收敛（`tail_window_bytes()` `:62`），不再整 44MB 齐才开播 |
| `TAIL_ENTRY_BYTES`、`TAIL_FIRST_EXTS` | 2MB / `{.mp4,.mov,.m4v,.3gp,.3g2,.mj2}`（`:32,36`） | 入口块提前（`tail_entry_pieces()` `:81`），几何门控 36.0s→10.0s |

`LOOKAHEAD_PIECES=60` 仍在 `:21` 且被 `tests/contract_check.py` 冻结——**不要删**，它是小 piece 种子的兼容路径。

## 4. 千兆吞吐：会话参数分层覆盖

`build_session_settings()`（`core/session.py:217`）的覆盖顺序是**契约**，注释在 `:234-236`：先铺基线 → `update(PEER_DISCOVERY_SETTINGS)`（`:248`）→ `update(THROUGHPUT_SETTINGS)`（`:249`）→ `update(lt_proxy_settings(proxy))` → `alert_mask`。代理必须最后写入，否则会被吞吐/发现层覆盖。

四项真瓶颈及修法：B1 单连接 BDP 不足（缓冲 64KB÷50ms=1.25MB/s/连接，跑满千兆需 90 条）→ `recv_socket_buffer_size` 0→2MB（`:142`）、`send_socket_buffer_size` 0→1MB（`:143`）、`max_out_request_queue` 1000→1500（`:105`，在途 15.6→23.4MB），单连接上限 ×32 到 40MB/s，跑满千兆只需 2.8 条；B2 DHT bootstrap 单点 → `dht_bootstrap_nodes` 1→6（`PEER_DISCOVERY_SETTINGS`，`:174`）；B3 tracker 只问一个 → `announce_to_all_trackers/tiers` False→True；B4 爬坡过长 → `min_reconnect_time` 60→20s（`:148`）、`peer_connect_timeout` 15→8s（`:149`）、`request_queue_time` 3→10s（`:147`）。

**硬约束**：`THROUGHPUT_SETTINGS` 里不能出现字符串值键（如 `dht_bootstrap_nodes`），`tests/wait_timeout_test.py` 用 `int()` 逐键比对会直接炸。发现类键只能进 `PEER_DISCOVERY_SETTINGS`。

## 5. 免位图的增量连续前缀

`status().pieces` 物化成本 **18.75ns/块**（10 万块 ≈1.38ms、40 万块 ≈7.89ms），一轮 UI 刷新调用 4 次即 31.5ms——这是 `plan/08` 的 RC-1。现行做法（`core/pieceview.py`）：`MAX_ADVANCE=4096`（`:48`）、`PieceView._lock`（`:91`）、`_rebuild_baseline_locked`（`:189`）——一次性基线 + 锚点增量，失效用「totalDone 下降电平」与「进入 checking 边沿」两手。

五个曾经的位图使用点现已全部改造：`scheduler._have_snapshot`（700ms GUI）、`preview.status`（700ms GUI）、`preview.piece_map_for_path`（20Hz × ≤16 HTTP）、`fetcher.buffered_segments_of_preview`（700ms GUI，上一轮漏掉的那个）、`main_window StreamCallbacks.pieces_map`（逐块已惰性）。

成本常数（用于判断探针数据是否可信）：位图物化 18.75ns/块、逐项索引 21ns/块、`have_piece` 5.5µs/次（与块数无关）、`status(0)` 恒定 0.006~0.012ms。

## 6. 探针方法（三条铁律）

1. **速率必须用累计已完成字节差分**，不能采信 `download_payload_rate`（短窗口积分，尾段虚高几个数量级）。首版探针把 8e9 B/s 写成 7.7e6 MB/s，与「256MB/2.8s=91MB/s」自相矛盾才被发现。
2. **必须用真句柄量 `status()`**：假句柄测得 0.009ms，真句柄 0.20ms，差 20 倍。做种会话必须被变量接住，只写 `_seed_session(...)` 不接返回值会被立即 GC（症状：两端都 0%、跑满超时、无任何报错）。
3. **性能断言取 3 次中位数**（抖动可达 20 倍）；阈值分**绝对**（随机器，20 核 NVMe vs CI runner）与**相对**（实验组 ≥ 控制组 ×0.5）。亚毫秒计时可差 2~3 倍，时间判据只作旁证，真正的判据是「位图物化 0 次」「绑定调用跨规模 ≤2×」。

# 执行

```bash
# 全量回归（27 套，≈5min；必须用 .venv 里的解释器）
./.venv/Scripts/python.exe regression_run.py

# 四支专项探针（可只跑其中一段）
./.venv/Scripts/python.exe diag_wait_timeout.py          # D1~D4：轮询成本/门控/元数据/锁
./.venv/Scripts/python.exe diag_throughput.py            # T1~T6：设置/磁盘/校验/吞吐/单连接/在途
./.venv/Scripts/python.exe diag_throughput.py T4 --size 256   # 只测回环吞吐，256MB
./.venv/Scripts/python.exe diag_concurrency.py           # 并发/锁序/TOCTOU
./.venv/Scripts/python.exe diag_port_mapping.py          # 端口映射（懒触发，先加任务再等）
./.venv/Scripts/python.exe probe_gate_redesign.py        # 门控方案 A/B 对照
```

`diag_throughput.py` 的判据面（用于读输出，不是抄阈值）：T1-a 必需键缺口 / T1-b 人为限速 / T1-c bootstrap 节点 <3；T2-a 顺序写 ≥125MB/s、T2-b 16KiB 随机写 ≥60MB/s；T3-a SHA-1 单线程 ≥250MB/s；T4-a 回环峰值 ≥60MB/s、T4-b 相对劣化 ≤30%、T4-c 首字节 ≤2s；T5-a 单连接 ≥10MB/s@50ms；T6-a 在途 ≥BDP、T6-b 冷却 ≤30s、T6-c 排队上限 ≥10s。

`diag_wait_timeout.py` 的判据面：D1-a 单轮 `status()` 次数 >1 异常、D1-b `find_record_for_path` >200µs、D1-c `status()`+位图物化 >2ms、D1-d 16 并发占核 >10%；D2-b `gate_snapshot` 内 `status()` 恰 1 次、传外部 have 时 0 次；D2-c 共享快照路径 `have_piece` 必须 0；D3-a `.meta` 内容 info_hash 错配必须识别、D3-b 30 次元数据写扫描 ≤2 次、D3-c 混合种子用真 v1 btih 必须命中；D4-a 注册表锁持有 >5ms、D4-b 吞吐参数「存在但未生效」必须为空。

规模外推的造数方法：`lt.create_torrent.set_hash()` 造 2 万 / 10 万 / 40 万块虚拟种子，**零磁盘 IO**，才能把「与块数成正比」的成本暴露出来。

# 验证方式

- **超时链**：`MagnetStatusLogicTest.streamTimeoutBudget_isMonotonic`（安卓）+ `tests/wait_timeout_test.py`（桌面 D2-d）。改任一端常量必须两端同改。
- **门控轮恒定成本**：`tests/pieceview_test.py` §D 要求「绑定调用跨规模严格相等」，这是强判据；`plan/09` 把时间判据从立项时的 0.05ms 校正为 0.60ms（实测下限 ≈0.11ms，不可省常量项：`status(0)` 6.4µs + `file_progress()` 5.9µs + `gate_snapshot()` 40.6µs + `tick()` 26.4µs + 失效自检 ≈25µs）。
- **吞吐参数生效**：`diag_throughput.py` T1 + `tests/throughput_test.py`；`D4-b` 的语义是「键存在但读回值等于默认值」即未生效——这正是裸 `lt.session()` 验证的假结论形态。
- **端到端播放**：`tests/qt_stream_open_test.py`（实跑 PASS，约 42s，不是 SKIP；若变 SKIP 说明 Qt 环境没起来，是假绿）。
- **契约基线**：`tests/contract_check.py` 208/208。改 `PreviewScheduler` 签名会拦，需同步基线表 + `docs/contract_snapshot.md`。
- **性能数值回归**：3 次取中位数，且同时看绝对与相对两条线。

# 不适用条件

- **本机栈不是瓶颈这一结论有边界**：它建立在「NVMe + 回环 + 20 核」实测上。CI runner、机械盘、USB 盘、虚拟机 overlay 都不适用，必须重测 T2/T3。
- **超时链只对「服务端可等待」的链路成立**。静态文件服务、直连 `file://`、以及已 `206` 全量命中的请求不适用。
- **字节预算窗口不适用于 piece <1MB 的种子**（此时 60 块窗口本就在 16MB 预算内，两套算法等价）。
- **`diag_port_mapping.py` 不能用于判定 UPnP/NAT-PMP 不可用**：端口映射懒触发（必须先加任务再等），NAT-PMP 走单播 UDP 5351（实测 WinError 10054 不可达），SSDP 无响应也不能直接判 UPnP 不可用（多网卡 4 个 IPv4 + vgate0/Hyper-V/TAP 会选错出口）。本机 3 次实验中仅 150s 那次拿到 `portmap_alert port=6881`。
- **DHT 短窗口 0 peer 不能当结论**：冷启动方差极大，至少给 120~150s。
- **客户端下载限速场景不适用本套归因**：见下节陷阱。

## 复用速查

| 症状 | 先查什么 | 判据 / 命令 |
| --- | --- | --- |
| 开播一直转圈、缓冲恒 0.0% | 调度窗口是否按块数（`LOOKAHEAD_PIECES`）而非字节 | `grep -n "LOOKAHEAD_BYTES\|window_pieces" core/scheduler.py` |
| 播放器报错但服务端日志干净 | 超时链是否倒挂（读超时 ≤ 等待上限） | 对照本表 6 行常量 |
| 越下越慢、最后完全不动 | **先在设置里关客户端下载限速** | 见「陷阱」第 3 条 |
| 拖动进度条后卡死 | `bytes=X-` 无上界请求是否走了渐进服务 | `PROGRESSIVE_MIN=256KB`、`STALL_POLLS=10` |
| 界面卡顿、帧率掉 | 是否有人在 700ms/20Hz 路径上物化位图 | `diag_wait_timeout.py` D1-c/D1-e |
| 设置改了但没效果 | 是否用裸 `lt.session()` 验证的（假结论） | 必须走 `build_session_settings()` |
| 千兆跑不满 | 四项瓶颈逐条排除 | `diag_throughput.py` T1 T5 T6 |
| 元数据一直拿不到 | 代理配置（第一嫌疑）、DHT 冷启动 | `core/proxycheck.py`、给足 120~150s |
| 任务列表启动后空了 | `.tasks.json` 并发写静默失败 | `diag_concurrency.py` R-1 |
| 临时目录堆满 | `mv_*` 泄漏 | `test_support.py:206` `sweep_stale_temp_dirs` |

## 陷阱

1. **「无做种」是兜底文案，不是结论**。超时文案原文「获取元数据超时（>90 秒）：该资源可能已无做种/无在线 Peer」在 peer 发现全断时也会出现。第一嫌疑永远是客户端代理配置：死 SOCKS5（如 `1.2.3.4`）+ `proxy_peer=true` 会让 peer / tracker / DHT 解析三通道全灭，实测 A 组无代理 310,585KB / 8,987KB/s，B 组 0。
2. **`download_rate_limit` 同样作用于元数据通道**。压到 1KB/s 时约 20KB 的 info dict 60 秒传不完，会被误判成 metadata 通道故障。合规实验别预限速，收到 `metadata_received_alert` 立即 pause + remove（64KB/s 护栏兜底）。
3. **已知未修**：客户端下载限速 + 4MB 大块可能硬停滞。8MB/s 下 300MB 种子到约 25MB 后双方静默、无任何告警；关限速后 4 秒下完（26~44MB/s）。属 libtorrent 限速器与本地大块通道的交互，不在应用层可控范围。**遇到「越下越慢最后不动」先去设置里关限速**，别去改调度参数（`probe_alerts_diag.py` 可复现）。
4. **「无 deadline 对照」证明病根不在 deadline**。去掉 deadline 后同样散乱、同样在 25MB 附近停滞——所以修法是字节预算 + 入口块提前，不是把 deadline 调更激进。
5. **注释里的时长可能是失真值**。`STALL_POLLS` 旧注释写「约 1.5s」，实际 0.50s；那个 ~100ms 额外开销本身就是缺陷（每轮一次 registry 锁 + O(任务×文件) 路径反查 + 一次 `status()` 物化）。`plan/08` RC-8 就是「注释与代码不一致」。改轮询必须同时改注释，D2-d 会拦。
6. **缓存显示口径改过，别混用**：缓存百分比显示的是「已下载字节」（`core/cache_quota.downloaded_bytes(file_progress)` 汇总），配额判定仍按目录占用。两套口径不互换——拿显示值去对配额会得出「已超配额却还能下」的假矛盾。
7. **门控 60s 与等待 20s 是两个不同的超时**。前者是「开播前无限等」（`GATE_WAIT_TIMEOUT_MS`），后者是「单次 HTTP 区间请求最多挂 20s」（`wait_timeout`）。把两者当同一个数调，会出现「门控还在等、流服务已经回 416」的错位。
8. **历史结论要与仓库核对**：`plan/09` 立项时的 `D5_LIMIT_ROUND_MS=0.05ms` 是未测量估计，实测下限 ≈0.11ms，已校正为 0.60ms。引用旧计划里的数字前先看是否已被实测推翻——冲突时以仓库与实测为准。
