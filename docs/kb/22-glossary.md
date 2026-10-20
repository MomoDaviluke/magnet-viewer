# 22 术语表（Glossary）

> 知识单元 ID: `magnet-viewer-22-glossary` ｜ 层: knowledge ｜ 证据: 各条「出处」列逐条指向仓库文件行号；跨章术语以 `docs/kb/00-index.md` 的分章为准

# 功能名

本仓库的**受控词表**。不解释 BT 协议常识，只固定「本项目在文档、代码、日志、测试里用这个词时特指什么」——同词异义时以本表为准。

# 生效条件

写代码注释、日志文案、KB 章节、commit message、review 意见时使用本表词汇；读历史文档（`plan/`、`.workbuddy/memory/`）遇到词义冲突时以本表 + 仓库代码为准。新增术语必须同时给出「出处」（文件:行号），否则不进表。

# 子功能

| 类 | 术语 | 含义 | 出处 |
| --- | --- | --- | --- |
| 标识 | `ih` / info_hash | 种子内容哈希，本项目**主键**。混合种子有两个（v1 btih + v2），查表必须用别名集合 | `core/registry.py:70 hash_key()`、`core/metacache.py:215 info_hash_of()` |
| 标识 | 磁力链 | `magnet:?xt=urn:btih:<40hex>&tr=...`，只有哈希无元数据，需 BEP-9 换取 info dict | `core/parser.py:176 parse_magnet_uri()` |
| 标识 | `.torrent` | 本地种子文件，自带 info dict，无需 BEP-9 | `core/parser.py:111 parse_torrent_file()` |
| 标识 | BEP-9 `ut_metadata` | 通过 peer 交换 info dict 的扩展协议，磁力链拿元数据的唯一途径 | `core/resolver.py` |
| 标识 | DHT | 分布式哈希表，无 tracker 时的 peer 发现通道。状态存 `.dht_state`，**绝不回灌 settings** | `core/session.py:174 PEER_DISCOVERY_SETTINGS` |
| 标识 | BEP-52 v1/v2/混合 | 种子规范版本。v2 用 SHA-256；libtorrent 2.x `create_torrent()` 默认产混合（`meta version=2`） | `core/parser.py:81 V2_INFO_KEYS`、`:84 torrent_info_hash()` |
| 标识 | 纯 v2 种子 | 只有 v2 信息的种子，**本项目不支持**，明确报错而非崩溃 | `core/parser.py:104 is_pure_v2()` |
| 分块 | piece / 分块 | BT 最小校验与传输单位，长度可变（实测 1~4MB），是「按块数」还是「按字节」调参的分水岭 | `core/scheduler.py:22 LOOKAHEAD_BYTES` |
| 分块 | `PieceMap` | 分块位图的抽象表示，按任务/路径派发 | `core/models.py` 的 `*_of` 系列 |
| 分块 | 连续前缀（contiguous） | 从文件头起**连续**已就绪的字节数。播放器只能消费连续前缀，不是「总量」 | `core/scheduler.py:373 contiguous_progress()` |
| 分块 | 尾窗（moov tail window） | MP4/MOV 的 moov atom 在文件尾部，需单独优先拉的那一段 | `core/scheduler.py:62 tail_window_bytes()` |
| 分块 | 入口块（tail entry） | 尾窗中最靠前的若干块，给更早的 deadline 让门控提前放行 | `core/scheduler.py:81 tail_entry_pieces()`、`:32 TAIL_ENTRY_BYTES=2MB` |
| 分块 | 开播门控（gate） | 「何时可交给播放器」的判定：头连续 ≥ max(1MB, 1 块) 且尾窗就绪 | `ui/stream_host.py:167 GATE_WAIT_TIMEOUT_MS=60_000` |
| 分块 | 点播（demand） | 按需向调度器申请某字节区间，而非被动等下载 | `core/preview.py:215 demand_for_path()` |
| 分块 | `LOOKAHEAD_PIECES` | 前瞻窗口**块数**上限（60）。小 piece 兼容路径，契约冻结不可删 | `core/scheduler.py:21` |
| 分块 | `LOOKAHEAD_BYTES` | 前瞻窗口**字节**预算（16MB）。4MB 大块下由它接管，`window_pieces()` 取两者较小 | `core/scheduler.py:22`、`:39` |
| 分块 | deadline 阶梯 | 递增的请求到期时间（步长 400ms），越靠前的块越早到期，避免整窗同优先级 | `core/scheduler.py:23 DEADLINE_STEP_MS=400` |
| 任务 | `upload_mode` | 只上传不下载的标志位，预览任务借此「只下需要的块」 | `core/taskops.py:317 unset_flags(upload_mode)` |
| 任务 | `auto_managed` | 由 libtorrent 队列自动起停。手动控制起停时必须先撤掉 | `core/taskops.py:318`、`:381` |
| 任务 | 转正（promote） | review 任务→正式下载。**顺序强制**：先解 `upload_mode`，再置 `auto_managed`，最后 `resume`，否则 `prioritize_files` 被丢弃 | `core/taskops.py:303-318` |
| 任务 | review 任务 | 只解析清单/预览、不真正下载的任务状态 | `core/taskops.py:5,89` |
| 任务 | fastresume | libtorrent 续传数据（已校验块位图），周期脏写，间隔 ≥1min | `core/persist.py:220`、`core/session.py:39 RESUME_SWEEP_INTERVAL=60.0` |
| 任务 | `normalized_resume` | 把 resume 数据里 tuple 形态的 info 段规整成嵌套 dict 的兼容层 | `core/resume.py:41` |
| 磁盘 | `.tasks.json` | 任务列表，原子写。并发不安全曾导致启动任务列表为空 | `core/taskstore.py:220 atomic_write_bytes()` |
| 磁盘 | `.meta/` | 元数据缓存（info dict）。**必须校验内容 info_hash**，否则会用到错文件 | `core/metacache.py` |
| 磁盘 | `.dht_state` | DHT 路由表持久化。只存 DHT，不回灌 settings | `core/session.py` |
| 磁盘 | `.preview/<ih>/` | 预览落盘目录（任务隔离布局） | `core/models.py:118 disk_root()` |
| 磁盘 | `downloads/<ih>/` | 正式下载落盘目录（任务隔离布局） | 同上 |
| 配置 | `preview_cache_mode` | 关闭预览时的行为：`convert`=自动转正继续缓存（迅雷式）；`hold`=暂停冻结（基线） | `core/config.py:35-36` |
| 配置 | `proxy_peer` | peer 连接是否也走代理（隐私关键项）。`true` + 死代理 = peer/tracker/DHT 三通道全灭 | `core/config.py:26` |
| 配置 | `port_mapping` | UPnP/NAT-PMP 端口映射。**懒触发**：必须先加任务再等 | `core/session.py`、`diag_port_mapping.py` |
| 配置 | `listen_interface` | 监听网卡 IP。多网卡设错会「有 peer 无速度」；安卓**有意不移植** | `core/config.py` |
| 配置 | `announce_to_all` | `announce_to_all_trackers`/`_tiers`。关着时 peer 数≈÷2 | `core/session.py` THROUGHPUT_SETTINGS |
| 配置 | `THROUGHPUT_SETTINGS` | 吞吐参数层。**不能含字符串值键**（`int()` 逐键比对会炸） | `core/session.py:90` |
| 配置 | `PEER_DISCOVERY_SETTINGS` | 发现参数层，`dht_bootstrap_nodes` 6 节点在此 | `core/session.py:174` |
| 配置 | `build_session_settings()` | 唯一可信的「设置是否生效」验证入口。裸 `lt.session()` 读回全默认值 = 假结论 | `core/session.py:217` |
| 流服务 | `X-Why` | 503/416 的自证响应头，取值 `no-data`/`unavailable`/`overloaded`/`range` | `core/stream_server.py:212-219,234` |
| 流服务 | `X-Ready-Bytes` | 响应头，就绪前缀字节数（未知为 0），让「为什么没就绪」可自证 | `core/stream_server.py:221-222` |
| 流服务 | 503 + `Retry-After` | 数据未就绪或并发超限时的应答：让客户端稍后重试，**不吐零数据** | `core/stream_server.py:210-218` |
| 流服务 | 渐进服务 | `bytes=X-` 无上界请求的处理：就绪 ≥256KB 即回 206，不等整个区间 | `core/stream_server.py:36 PROGRESSIVE_MIN` |
| 流服务 | 停滞提前返回 | 就绪前缀连续 10 轮不增长（≈0.5s）即交出，不等满 20s 超时 | `core/stream_server.py:45 STALL_POLLS=10` |
| 流服务 | 超时链 | `停滞 < 渐进观测 < 服务端等待 < 消费端读超时`，倒挂即必然失败 | `android/app/src/main/java/com/bitseed/magnetviewer/ui/magnet/MagnetScreen.kt:861-862` |
| 流服务 | `SHUTDOWN_HARD_TIMEOUT_MS` | 关窗硬超时 10s，到点强制关。正常收尾实测约 3.8s | `ui/main_window.py:670` |
| 诊断 | parity 夹具 | 桌面/安卓共享的行为对照数据，防两端漂移 | `android/app/src/test/resources/parity/parity.json`（2033 行/14 组/156 条） |
| 诊断 | `diag_*` 探针 | 根目录脚本：`diag_throughput`/`diag_wait_timeout`/`diag_concurrency`/`diag_port_mapping`/`probe_gate_redesign` | 仓库根目录 |
| 纪律 | 单锁归属 | 一份数据只由一把锁保护。`reg.torrents` 归 `TaskRegistry.lock`，别处不得直接改 | `core/registry.py:113,120`、`docs/adr/0001-锁纪律与单锁归属.md` |
| 纪律 | `*_locked` 纪律 | 后缀 `_locked` 的方法要求**调用方已持锁**，自己不再加锁（`Lock` 不可重入） | `core/registry.py:260`、`core/pieceview.py:189` |
| 纪律 | 锁序 | `reg.lock` → `scheduler._lock` → `PieceView._lock`，逆序即死锁 | `docs/ARCHITECTURE.md` §三 |
| 纪律 | 锁内零 libtorrent | `with lock` 段内只做纯字典操作与快照，句柄/session 调用一律出锁 | `core/fetcher.py:639-640`、`core/preview.py:17-19` |
| 纪律 | facade | 模块对外的窄接口，UI 只能经它取能力，不能越层 import | `core/fetcher.py`、`docs/adr/0002-fetcher-facade.md` |
| 纪律 | ADR | 架构决策记录 `docs/adr/0001~0007`。改架构先改 ADR | `docs/adr/` |
| 纪律 | Wave | 重构批次（Wave 0/1/2/3）：Wave 2 facade 化/协作者拆分，Wave 3 Protocol/配置注册/主题表/metacache 锁修 | `docs/ARCHITECTURE.md` 定稿说明 |
| 纪律 | `mv_*` 临时目录 | 测试临时目录前缀。泄漏由 `sweep_stale_temp_dirs` 兜底（>24h 才删） | `test_support.py:206` |
| 纪律 | `CLEANUP_KEEP` | 清理缓存的保留名单：`downloads`/`.tasks.json`/`.resume`/`.meta`/`.dht_state`/受管标记 | `core/cache_guard.py:28` |
| 纪律 | `ck.check` | 测试断言函数，**大量中文文案**。排查断言面必须搜中文 | `tests/` |
| 纪律 | 契约自检 | `contract_check.py`，208 项。改签名会拦，需同步基线表 | `tests/contract_check.py` |

# 执行

先按「术语」列 grep 本表，命中后按「出处」跳代码；表里没有的词说明还没被固化——**补表必须同时补出处**，不要只加一行解释。

```bash
grep -n "术语名" docs/kb/22-glossary.md     # 查本表
grep -rn "术语名" core/ ui/ tests/          # 查实际用法
```

# 验证方式

- **出处可跳转**：任取 5 条抽查行号是否仍指向该符号（代码移动会失效，失效即修表）。
- **跨章一致**：`docs/kb/` 各章用法必须与本表一致；新增章节引入新词必须回填。
- **冲突以仓库为准**：历史文档与本表冲突时以本表 + 当前代码为准，并在相关章节「陷阱」注明。

# 不适用条件

- **不是 BT 协议教程**：只固定「本项目怎么用这个词」，协议语义查 BEP 原文。
- **不覆盖安卓专有术语**（`PieceView.kt` 锚点/失效电平、`TrackerPush` 等）与运维命令（见 21 操作手册）。
- **行号会随代码移动失效**：不保证永久准确，只保证写时准确 + 提供核对方法。

## 复用速查

| 我要找 | 去哪 |
| --- | --- |
| 哈希/种子标识怎么算 | 「标识」类 |
| 为什么按块数调参在 4MB 块下失效 | 「分块」类的 `LOOKAHEAD_PIECES` / `LOOKAHEAD_BYTES` |
| 预览为什么只下部分块 | 「任务」类的 `upload_mode` / review / 转正 |
| 设置为什么不生效 | 「配置」类的 `build_session_settings()` |
| 503 里 `X-Why` 各值什么意思 | 「流服务」类 |
| 为什么 `_locked` 方法不能自己加锁 | 「纪律」类的 `*_locked` + 锁序 |

## 陷阱

1. **「缓冲」有两个意思**：①播放器可消费的连续前缀（用户看到的进度条）；②libtorrent 磁盘写缓存。不指明会把「缓冲 0.0%」误读成「没下载」。
2. **「缓存」也有两个意思**：①预览缓存目录 `.preview/`；②缓存配额里的目录占用。且缓存百分比显示的是「已下载字节」（`core/cache_quota.py:49 downloaded_bytes`），配额判定按目录占用——**两套口径不互换**。
3. **`info_hash` 在混合种子上 ≠ v1 btih**：`info_hash()` 返回 v2 截断 20 字节。说「info_hash」必须指明是哪一种，查表一律用 `alias_keys()`。
4. **「等待超时」是两个不同的数**：门控 60s（`GATE_WAIT_TIMEOUT_MS`）vs 流服务单次请求 20s（`wait_timeout`）。混用会得出「门控还在等、流服务已回 416」的假矛盾。
5. **`LOOKAHEAD_PIECES=60` 不能被"优化掉"**：契约冻结的兼容路径（`tests/contract_check.py` 看守），删了会让小 piece 种子行为退化。
6. **`THROUGHPUT_SETTINGS` 不是"所有会话参数"**：字符串值键必须放 `PEER_DISCOVERY_SETTINGS`，混放会让 `wait_timeout_test` 的 `int()` 逐键比对直接炸。
7. **「转正」有严格顺序**：`unset upload_mode` → `set auto_managed` → `resume`。顺序错则 `prioritize_files` 被静默丢弃（无报错），表现为「转正后还是只下预览那些块」。
