# 20 坑位档案（历史坑位与验证铁律）

> 知识单元 ID: `magnet-viewer-20-pitfalls` ｜ 层: knowledge ｜ 证据: `core/metacache.py:242,295`、`core/resume.py:41`、`core/session.py:561-568`、`core/taskstore.py:175-240,304-311`、`core/registry.py:113-120,260`、`core/pieceview.py:189`、`core/cache_guard.py:28`、`test_support.py:206`、`README.md:264-331`、`.workbuddy/memory/MEMORY.md`

# 功能名

**坑位档案（pitfall archive）**：把已经付过代价的历史坑固化成「现象 → 根因 → 修法 → 为什么测试没覆盖」四段式，使同类问题第二次出现时能被 grep 命中而不是重新踩一遍。

它不是「注意事项清单」，而是**证据档案**：每条都指向一个具体文件行号或一条实测数值。判定标准是「下次遇到这个现象，能不能只靠这条记录就定位到根因」。

# 生效条件

- **libtorrent 相关坑**：`libtorrent 2.1.x`（当前 `2.1.1`）+ Python 绑定 `lt`。换大版本必须重跑本档案第 1 类。
- **字节/字符串坑**：任何「判断产物是否包含新代码」的场景——APK 验收、dex 考古、R8 混淆产物。
- **断言坑**：`tests/ck.check` 风格的批量断言、子代理审计报告、`grep` 取证。
- **锁坑**：多线程 Python（`threading.Lock`）+ libtorrent C++ 线程混合。
- **清理坑**：Windows + `cmd`/`bash` 混合、`tempfile.mkdtemp(prefix="mv_")`、`build/` 缓存。
- **历史 P0 十例**：桌面端（Python + PySide6 + libtorrent）。

# 子功能

## 1. libtorrent 2.1.x 硬事实（六条，全部实测）

**① 混合 v1+v2 种子不能往 `parse_magnet_uri` 塞 `ti`，也不能带 `ti` 回灌 `url`** —— 必抛 `mismatching info-hash`。唯一写法：全新 `lt.add_torrent_params()` 只设 `ti` + `save_path`，即 `core/metacache.py:295 params_from_ti(ti, save_path, *, upload_mode=False, trackers=None)`。
**为什么测试没覆盖**：单元测试里两种写法都能"跑通"（异常在 libtorrent 内部抛，被宽泛 `except` 吞成 warning），只有真混合种子才炸。

**② `save_info_dict` 的 info 段是有符号 int 元组** —— 自研 bencode 不认 `tuple` → resume 静默失败（下次启动重新校验全部块）。修法 `core/resume.py:41 normalized_resume(data)`：info 段 tuple→bytes→bdecode 回嵌套 dict。埋点两处：`core/persist.py:220-232`、`core/session.py:561-568`（shutdown 与 alert 两条路径都要，漏一处就是「关窗后丢失、崩溃后不丢失」的诡异现象）。
**为什么测试没覆盖**：resume 失败是**静默**的——不抛异常、不写日志，只表现为「下次启动重新校验」。

**③ 会话状态只存 DHT，绝不回灌 settings** —— `.dht_state` 只用于恢复 DHT 路由表。验证「设置是否生效」**必须**用 `build_session_settings()` 建会话；裸 `lt.session()` 读回的全是默认值 = 假结论。拼错的键被**静默丢弃**（无异常无警告）。
**为什么测试没覆盖**：`diag_throughput.py` 的 T1 就是为此而设，但它是探针不是单测——常规回归跑不到。

**④ 混合种子 `info_hash()` 返回 v2 截断 20 字节 ≠ v1** —— 拿它去查 v1 表必然 miss。查表统一用 `core/metacache.py:242 alias_keys(ti)`（返回 v1/v2/别名三键）。实测：`info_hash()` = `5caea46a…9b82`，正是 `info_hashes().v2` 前 40 hex，而 v1 = `8cc92095…93fc`。
**为什么测试没覆盖**：纯 v1 种子（占绝大多数）走同一条代码路径且结果正确，混合种子样本稀缺。

**⑤ `status().pieces` 物化 ≈18.75ns/块** —— 假句柄测得 0.01ms 是**假数据**。真句柄 40 万块 ≈7.89ms，一轮 UI 刷新调 4 次即 31.5ms。
**为什么测试没覆盖**：测试替身（fake handle）返回的是预置常量，天然零成本。

**⑥ `ti.trackers()` 返回迭代器，`len()` 抛 TypeError** —— 要计数必须 `len(list(ti.trackers()))`。
**为什么测试没覆盖**：异常在类型检查层面不报，只有运行时真调用才炸。

## 2. 字节 / 字符串陷阱

**APK 字节数可与上一版完全相同。** 实测 `21,704,836` 在多版之间相同，仅 sha256 不同；`21,728,460` 也出现过两版相同。**判「新代码是否入包」必须解 dex 查字符串，或读 R8 的 `mapping.txt`**，绝不能用文件大小。
**为什么测试没覆盖**：这不是被测行为，是验收方法本身的缺陷。

**R8 开启后类名 grep 失效。** Kotlin 顶层函数编译为 `*Kt` 类且常被内联，类名在 dex 里根本不存在。可靠做法：`mapping.txt` 的行号帧 + 字符串常量；`string` 资源名在 `resources.arsc` 不在 dex。

**拿字符串出现次数当「旧代码已删」的证据不可靠。** dex 里同一字符串可能来自其它库或资源表，删了源码字符串仍在。

**源码考古的正确手段**（按可靠性排序）：`R8 mapping.txt` > `build/test-results/testDebugUnitTest/*.xml` > `build/outputs/apk/release/output-metadata.json` + dex 字符串 > `.android_release.log`。

## 3. 断言与验证铁律（六条）

① **排查断言面必须同时搜中文文案**——`ck.check` 里大量断言是中文，只 grep 英文关键词会漏掉一半。
② **白盒断言必须用引擎真实字段**（如 `_tail_pieces`），不能用测试自己造的同名属性。
③ **判据依赖时间戳/外部状态时，必须穷举「谁会写它」**——漏一个写者就是 flaky。
④ **列「缺失」之前先 grep 关键词**——"没有实现"这类结论最容易错。
⑤ **改行为之前先跑既有测试**，建立绿色基线；否则分不清是改坏的还是本来就坏。
⑥ **`Edit` 之后必须立刻回读**——历史出现过两次静默丢写（编辑成功但内容没落盘）。

**批量 `git add` 之后必须 `git status` 确认零残留**：曾漏 add `ci.yml`，本地绿、CI 红。

**`grep` 截断会吞后续匹配**：`multiline` + `head_limit` 组合下，S-10 的第三处（`logutil`）因此漏报。取证时用 `grep -c` 先数总量，再决定是否加 `head_limit`。

**子代理审计报告必须逐条实证再采信**：2026-09-29 的四子代理并行审计中，有 1 条 P1 被证伪剔除——「`checkMetadataTimeout` 暂停恢复永不超时」，实际 `resumeTask:1872` 对无元数据任务正确重置了 `metaStartedMs`。

## 4. 锁与并发坑

**`threading.Lock` 不可重入** —— 持锁调用「自持同一把锁的公开方法」= 死锁。症状极具迷惑性：**测试超时、无任何输出**（不是异常，是挂住）。纪律：`core/pieceview.py:189 _rebuild_baseline_locked` 的 docstring 明写「`*_locked` 方法绝不调用自持锁的公开方法」。

**`reg.torrents` 的改动必须走 `*_locked` 族** —— `_dir_index` 依赖 `struct_version`（`core/registry.py:132 _struct_version`、`:193 struct_version`、`:203 _bump_struct_locked`）。绕过 `*_locked` 直接改字典 = 索引不失效 = 路径反查返回旧记录。

**锁序固定**：`reg.lock` → `scheduler._lock` → `PieceView._lock`。逆序即死锁。

**锁内零 libtorrent**：`with reg.lock` 段内只做纯字典操作与快照，句柄/session 绑定调用一律出锁（`core/fetcher.py:639-640` 注释「锁内零 libtorrent：只取快照」、`core/preview.py:17-19` 锁纪律；锁外句柄调用见 `core/preview.py:187`）。正确范式是「锁内取快照 → 出锁做重活 → 重新入锁复核（TOCTOU）」。

**落盘不能读活字典引用**：`save_tasks` 的入料 `tasks_get()` 是 `lambda: self._tasks` **活引用**（`core/fetcher.py`）→ 遍历期间被其它线程改就是 `RuntimeError: dictionary changed size during iteration`。正确写法见 **`core/persist.py:199-204`**：`with d.lock: snap = {k: dict(v) for k, v in d.tasks_get().items()}` 快照后再 `save_tasks(d.cache_dir, snap)`。

**原子写不是并发安全的**：`core/taskstore.py:175-182` 的 `_tmp_path(path)` 生成**唯一临时名**——修复前临时名固定为 `f"{path}.tmp"`，多写者共用 → Windows 主导形态是 `PermissionError [WinError 32]「另一个程序正在使用此文件」`。实测 5 写者 × 30 轮 × 5 重复：旧实现 147-149 次异常 / 150 次写入，5/5 轮不合格；新实现 0 次（修复说明见 `:220-240`）。后果链条（修复前）：`core/persist.py` 的 `except Exception` 把它吞成 `log_warning` → 几乎全部并发落盘静默失败 → `load_tasks`（`core/taskstore.py:304`）对损坏/缺失返回空表（`:307-311`）→ 用户下次启动任务列表为空。

## 5. 清理与临时目录

**`mv_*` 临时目录泄漏**：约 20 个测试套件裸用 `tempfile.mkdtemp(prefix="mv_")`，FAIL/SKIP 的提前退出路径来不及清 → 实测一次全量回归净增十余个，曾累积 **100 个 ≈238MB**。
修法：`test_support.py:206 sweep_stale_temp_dirs(prefix="mv_", max_age_hours=24) -> int`——只删「目录名以 `mv_` 开头 **且** mtime 早于 24h」的目录，单项失败忽略；已在两个运行器入口接线。**不要改成「全删」**，24h 门槛是防止误删正在运行的套件。

**`cmd` 内联 `for` + `rd` 会被安全删除守卫拦**，假报「找不到文件」。写 `.bat` 文件执行才可靠。

**清 build 缓存用 `cmd rmdir`**；构建目录以 spec 文件名命名（`build/magnet-viewer`、`build/magnet-viewer-onefile`），**不是** `build/MagnetViewer`。

**`CLEANUP_KEEP` 是保留名单**（`core/cache_guard.py:28`）：`downloads`、`.tasks.json`、`.resume`、`.meta`、`.dht_state`、受管标记 `CACHE_MARKER`（`.magnet_viewer_cache`，`:22`）。清理缓存必须走 `clear_cache_contents()`，任何「自己拼 rmtree」的清理都是第 ⑦ 号 P0 的复发路径。

## 6. 历史 P0 十例（`README.md:264-282`）

| # | 现象 | 根因 | 修法 |
| --- | --- | --- | --- |
| ① | `moov atom not found`，播放器直接失败 | moov 在尾部，播放器发后缀 Range 时数据未下载，旧流服务回 416 → FFmpeg 判致命 | 点播 + 等待（`demand_cb`→`request_range`，挂起最长 20s，超时才 416/503） |
| ② | 文件树看不到文件 | `expandToDepth(0)` 只展开第 0 层 | 文件数 ≤3000 时 `expandAll()`，超大种子展开到第 2 层防卡顿 |
| ③ | 本地 `.torrent` 预览退化为静态文件服务 | `parse_torrent_file()` 从不设 `ParseResult.cache_dir`（磁力链路径由 `_result_from_torrent_info` 注入，本地种子路径漏了）→ 磁盘路径映射键退化为相对路径，而流服务回调传绝对路径 → `_pieces_map()`/`_demand_range()` 全查不到 → 喂稀疏零数据 | 解析侧注入 `cache_dir` + 主窗口改以自身 `cache_dir` 建表（双重保险） |
| ④ | 单文件种子预览完全不可用 | libtorrent 单文件存 `save_path/name`、多文件存 `save_path/root/inner`，而 parser/fetcher 统一构造 `name/name` → 多套一层 → `url_for(f.path)` 返回 404（文件却能正常下载，现象具迷惑性） | 单文件不套前缀 |
| ⑤ | BEP-52 v2/混合 `info_hash` 算错 | libtorrent 2.x `create_torrent()` 默认产 v1+v2 混合（`meta version=2`），旧代码固定 SHA-1 | `core/parser.py:84 torrent_info_hash()` 按 `meta version` 分支（v2 取 SHA-256 前 20 字节，与 `lt info_hash()` 一致）+ `:104 is_pure_v2()` 明确报错替代 `KeyError: b'length'` |
| ⑥ | 流服务目录穿越（两处） | ①恶意种子 `path: ["..","..","Windows","win.ini"]` 或绝对路径；②`fp.startswith(root)` 把同前缀兄弟目录误判（实测 `/../cacheT_evil/secret.mp4` 返回 True 并放行） | ①`core/models.py:94 safe_rel_path()`（逐级丢弃 `./../`空段、剥盘符与根前缀、分隔符与 Windows 非法字符替换下划线），parser 与 fetcher 两条链路都接入；②改 `os.path.commonpath()`+`normcase` 的 `_is_within()`（`core/stream_server.py:51`） |
| ⑦ | 「清理缓存」误删用户下载数据 | 设置对话框先经保留名单清预览缓存，又用 `_rmtree_quiet` **无名单**清空整个缓存目录（`downloads/`、`.tasks.json`、`.resume/` 全删） | 统一收敛到 `core.cache_guard.clear_cache_contents()`（保留名单见第 5 类） |
| ⑧ | 画廊图片在任务隔离布局下永不显示 | 目录隔离后落盘 `cache_dir/.preview/<ih>/` 或 `downloads/<ih>/`，`ui/gallery.py` 仍按 `cache_dir` 平铺拼路径 → 永远显示「下载中…」 | 新增 `core/models.py:118 disk_root(cache_dir, save_subdir="")`（相对时拼接、绝对时原样），画廊/主窗口磁盘键/流服务路径统一经它算 |
| ⑨ | 设置项「默认下载目录/默认并发下载数」保存后不生效 | `SessionManager` 构造只传 `cache_dir` | 主窗口按配置传 `download_dir`/`active_downloads`，流服务支持多根（`bases`） |
| ⑩ | 拖动进度条后卡死 | ①流服务对 `bytes=X-` 无上界请求要等整个区间就绪；②调度器跳转后残留 deadline；③播放器双重 seek；④进度条逐块 `have_piece` | ①渐进服务（就绪前缀 ≥256KB 或 1.5s 无增长即回 206）；②跳转立即预约目标窗口 60 块 + 单次点播加上限 + 滚动窗口以播放位置为锚 + 700ms 定时器 + 跳转前清 deadline；③拖动/点击统一防抖、跳转生效前不回写滑块、出错重试回到出错位置、拖动中预取（2~3s→0.5~1.5s）；④`status().pieces` 一次批量取位图分段着色 |

**这十例的共同教训**：③④ 都是「5 套测试都覆盖不到」——因为测试要么走磁力链、要么绕过主窗口直连流服务。**测试覆盖的是代码路径，不是用户路径**。新增功能必须问一句「用户实际怎么进来，测试是不是同一条路」。

# 执行

```bash
# 1) 改任何行为之前：先建立绿色基线
./.venv/Scripts/python.exe regression_run.py            # 27 套 ≈5min，必须 .venv 解释器

# 2) libtorrent 坑复验（真句柄、真混合种子）
./.venv/Scripts/python.exe tests/hybrid_v2_test.py
./.venv/Scripts/python.exe diag_throughput.py T1        # 设置是否真生效
./.venv/Scripts/python.exe diag_concurrency.py          # R-1 原子写并发

# 3) 清理泄漏复验
./.venv/Scripts/python.exe -c "from test_support import sweep_stale_temp_dirs as s; print(s())"

# 4) APK 验收（不看字节数）
unzip -p app-release.apk classes*.dex | strings | grep -F "<新功能字符串>"
grep -F "IncrementalAvailability" build/outputs/mapping/release/mapping.txt
```

# 验证方式

- **契约自检**：`tests/contract_check.py` 208/208。改 `PreviewScheduler` 签名会拦，需同步基线表 + `docs/contract_snapshot.md`。
- **跨端夹具**：`gen_parity_fixtures.py --check` 输出 `PARITY OK`（`android/app/src/test/resources/parity/parity.json`，14 组 / 156 条 / 2033 行）。
- **真句柄度量**：`tests/pieceview_test.py` §D 要求「绑定调用跨规模严格相等」——这是唯一能抓出「位图又被物化」的强判据。
- **回归套数只增不减**：历史 21→22（+`wait_timeout_test`，实跑 **`OK 74 项`**）→23（+`pieceview_test` **53 项**）→27。新增坑位应新增测试，而不是只写进本档案。
- **CI 抖动第一处置 = 重跑失败 job**：已观测两例（`local_torrent_test` 磁盘一致性单点败、Android `buildscript kotlin-stdlib 2.2.0` 解析失败），都不是真回归。但重跑前必须确认失败是单点而非连片。
- **断言面自查**：改断言前 `grep -c "ck.check" tests/*.py` 数总量，再按中文关键词二次搜。

# 不适用条件

- **第 1 类的六条硬事实绑定 libtorrent 2.1.x**。升到 2.2/3.x 必须重验：`parse_magnet_uri` 的 `ti` 约束、`save_info_dict` 的 info 段类型、`status().pieces` 成本都可能变。
- **第 2 类只适用于「产物是否含新代码」的判断**，不适用于行为验证——字节/字符串证据能证明"代码在包里"，不能证明"功能生效"。
- **`sweep_stale_temp_dirs` 不适用于主动清理**：它是泄漏兜底，24h 门槛意味着刚泄漏的目录不会被立即回收。
- **第 6 类十例是桌面端的**。安卓侧对应问题另有修法（如 `PieceView.kt` 基线+锚点、`TaskStore.kt:192-218` 分锁），不要直接照搬桌面结论。
- **「子代理审计必须逐条实证」这条不能反向用**：它不是"不信子代理"，而是"任何 P0/P1 结论都要能复现"。已证伪的那条 P1 就是范例。

## 复用速查

| 现象 | 先查 | 定位 |
| --- | --- | --- |
| `mismatching info-hash` | 是否往 `parse_magnet_uri` 塞了 `ti` / 带 `ti` 回灌 `url` | `core/metacache.py:295 params_from_ti` |
| 重启后重新校验全部块 | `save_info_dict` 的 info 段类型 | `core/resume.py:41 normalized_resume` |
| 设置改了没效果 | 是否裸 `lt.session()` 验证 | 必须 `build_session_settings()` |
| 混合种子查表 miss | 用 `info_hash()` 而不是 `alias_keys()` | `core/metacache.py:242` |
| 测试超时无输出 | 持锁调自持锁公开方法 | `core/pieceview.py:189` |
| 路径反查返回旧记录 | 是否绕过 `*_locked` 改 `reg.torrents` | `core/registry.py:203` |
| 任务列表启动后为空 | `.tasks.json` 并发写 | `core/taskstore.py:175-197` |
| 临时目录堆满 | `mv_*` 泄漏 | `test_support.py:206` |
| 用户下载数据被删 | 是否绕过保留名单 | `core/cache_guard.py:28` |
| 新代码是否入包 | 字节数？无效 | 解 dex / `mapping.txt` |

## 陷阱

1. **本档案自身最大的陷阱是「以为写下来就不会再踩」**。这十例里有 ③④ 两例是同一类「测试走的路和用户走的路不是同一条」；⑦ 是「清理」这一类第二次复发。记录的价值在于**新代码必须回指到对应条目**，否则档案只是装饰。
2. **`plan/` 里的历史数字可能已被实测推翻**：引用旧计划的数据前先核对仓库。冲突时**以仓库为准**，并在本档案注明。范例：`plan/09` 立项的 `D5_LIMIT_ROUND_MS=0.05ms` 是未测量估计，实测下限 ≈0.11ms，已校正为 0.60ms。
3. **「静默失败」是本仓库最高频的故障形态**：resume 失败静默、`.tasks.json` 落盘失败静默、拼错的 settings 键被静默丢弃、`.meta` 不校验内容 `info_hash` 静默用错文件。凡是「没有报错」不等于「成功」——每一条静默路径都要有对应的自证手段（日志、`X-Why` 头、`diag_*` 探针）。
4. **不要用 `status().pieces` 在热路径上做任何事**。18.75ns/块听起来很小，但 40 万块 × 4 次/轮 = 31.5ms/轮，直接把 GUI 打满。热路径一律走 `PieceView` 增量。
5. **`tests/` 里的 fake handle 会给出假性能数据**（0.01ms vs 真句柄 0.20ms，差 20 倍）。性能结论只能来自真句柄 + 规模外推。
6. **安卓侧「已有实现」要先确认再移植**：`engine/ProxyProbe.kt` 已存在（失败回退直连），重复移植会引入两套逻辑；`listen_interface` 是**有意不移植**；`P-4`（无 `load_state`）、`cache_size`、`ti.trackers()` 在 libtorrent4j 上不可做。
7. **Kotlin 覆写接口方法不能带默认参数**（编译期不报，运行期行为错）。
8. **`replaceTrackers` 会抹掉磁力链自带的 `tr=`**，注入 tracker 只能用 `addTracker` 做加法（`TrackerPush` 已按此实现）。
