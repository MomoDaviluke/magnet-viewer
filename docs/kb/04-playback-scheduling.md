# 04 边下边播调度（PreviewScheduler）

> 知识单元 ID: `magnet-viewer-04-playback-scheduling` ｜ 层: knowledge ｜ 证据: `core/scheduler.py:21-36,39-59,62-120,141-160,440-760`、`docs/contract_spec.md:86-120`、`plan/07_large_piece_playback_plan.md`

# 功能名
预览下载调度器：对**单个目标文件**做「字节预算窗口 + 递增 deadline + 尾部索引优先 + 按需点播」的顺序化调度，
让播放器从播放位置起尽快拿到**连续前缀**，而不是让 libtorrent 在几十个同级「紧急」块里散抓。

# 生效条件
- 双击视频/图片进入预览（`PreviewCore.start_preview` → `PreviewScheduler.begin`）
- 仅当文件在种子内、且会话已拿到元数据（有 `TorrentFile`）
- 周期驱动：UI 定时器约 700ms 调 `tick()`；流服务请求未就绪区间时调 `request_range()`；用户拖动调 `seek_to_byte()`

# 子功能
1. **播放窗口按字节预算**（不是按块数）：`window_pieces(piece_length)`（`core/scheduler.py:39-59`）
   = `max(4, min(LOOKAHEAD_PIECES, ceil(LOOKAHEAD_BYTES / piece_length)))`
   - `LOOKAHEAD_PIECES = 60`（`:21`，块数口径上限，**契约冻结**）
   - `LOOKAHEAD_BYTES = 16 * 1024 * 1024`（`:22`，16MB 字节预算）
   - 含义：16KB 块 → 60 块（960KB，与旧行为一致）；4MB 块 → 4 块（16MB，而非旧式的 240MB 全 ASAP）
2. **窗口内 deadline 递增保序**：`DEADLINE_STEP_MS = 400`（`:23`），第 i 块 deadline = `i × 400ms`。
   libtorrent 按 deadline 先后取块 → 保证从播放位置起的**连续前缀先到齐**。
3. **尾部索引窗口按字节收敛**：`tail_window_bytes(size)`（`:62`）= `min(size, max(TAIL_BYTES_MIN, TAIL_RATIO·size), TAIL_BYTES_MAX)`
   - `TAIL_BYTES_MIN = 2MB`（`:29`）、`TAIL_BYTES_MAX = 16MB`（`:30`）、`TAIL_RATIO = 0.0025`（`:31`，0.25%）
   - `TAIL_MAX_PIECES = 128`（`:33`，一次预约的尾部块数上限）
   - 4.1GB 文件：从旧式 44MB（11 块）收敛到 ≈10MB（3 块）
4. **开播门控只需两块**：头部连续前缀 ≥ `min(1MB, size)` **且** 「尾部入口」就绪。
   - 入口 = 文件最后 `TAIL_ENTRY_BYTES = 2MB`（`:32`）覆盖的块（`tail_entry_pieces`，`:81`）
   - 入口块 deadline 提到 `DEADLINE_STEP_MS`，与头窗第 2 块**并行**，不等整个尾窗
   - 尾窗家族：`TAIL_FIRST_EXTS = {".mp4", ".mov", ".m4v", ".3gp", ".3g2", ".mj2"}`（`:36`）
   - 尾窗其余块 deadline = `头窗规模 × 400 + 1000 + j × 400`（`:289`，排在头窗之后）
5. **点播（demand）有块数上限**：`PreviewCore.demand_for_path` 里 `last = min(last, first + LOOKAHEAD_PIECES - 1)`（`core/preview.py:246`），
   deadline 从 0 递增（`:253`）。**与头窗同源的字节口径**——这是契约项，两端逐值一致。
6. **跳转必须真正生效（阻塞取锁）**：`seek_to_byte`（`core/scheduler.py:540`）
   清全部旧 deadline（`_clear_deadlines`，`:586`）→ `play_from` = 目标块 → 重建尾窗预约 + 新位置头窗 → tick。
   **不清旧预约 = 远端残留块抢带宽，已缓存区反而卡顿**（历史实测）。

# 执行
```
begin(handle, file):
  仅 file 优先级=4，其余=0；解 upload_mode；置 auto_managed；resume
  play_from = file.start_piece; scheduled_to = start-1
  尾窗非空 → 预约尾块（入口 deadline=400ms 提前）
  tick()   ← 必须在放锁后调用

tick()（@_exclusive(blocking=False)，拿不到锁就跳过本拍）:
  尾窗未齐 → 重发尾窗预约（入口保持提前）
  first_missing = 从 play_from 起第一个未落盘块
  防抖 slack = max(1, min(16, 窗口块数 / 2))
  first_missing <= scheduled_to - slack → 不动（防抖）
  否则从 max(first_missing, scheduled_to+1) 预约 min(end, first_missing+n-1)，deadline 以 play_from 为锚递增

request_range(s,e)（点播，幂等）:
  字节 → 块区间；last 夹取 first+window-1；逐块 deadline 从 0 递增；不移动顺序锚点

seek_to_byte(offset):
  清全部旧 deadline → play_from = 目标块 → 重建尾窗+头窗 → tick
```
关键函数：`window_pieces` `:39`、`tail_window_bytes` `:62`、`tail_entry_pieces` `:81`、`tail_piece_window` `:100`、
`_exclusive` `:141`、`attach_view` `:248`、`_request_tail` `:268`、`tail_ready` `:343`、`tail_entry_ready` `:356`、
`contiguous_progress` `:373`、`gate_snapshot` `:404`、`begin` `:440`、`request_range` `:490`、`seek_to_byte` `:540`、
`tick` `:669`、`rearm` `:723`、`buffer_progress` `:757`、`stop` `:771`。

# 验证方式
```bash
# 播放窗口按字节 + deadline 递增专项（假句柄，秒级）
.venv/Scripts/python.exe tests/playback_window_test.py
# 门控与等待超时专项（单快照门控/位图路径/重试退避）
.venv/Scripts/python.exe tests/wait_timeout_test.py
# 块可用性视图专项（与位图路径对拍）
.venv/Scripts/python.exe tests/pieceview_test.py
# 端到端：moov 尾部优先（需 ffprobe/ffmpeg，缺失退出码 2=SKIP）
.venv/Scripts/python.exe tests/moov_stream_test.py
# 真播放器 offscreen 开播
.venv/Scripts/python.exe tests/qt_stream_open_test.py
```
判据：`playback_window_test` 断言 16KB/4MB 块下的窗口块数与 deadline 序列；真机实测门控从 **36.0s → 10.0s**（4.1GB / 4MB 块）。

# 不适用条件
- **非 moov 尾部格式**（MKV / faststart MP4）：尾窗不触发，只走头窗顺序下载。
- **单次点播必须有上限**：无上限会让播放器一次请求把整个剩余区间标成紧急，退化为旧的全 ASAP 洪泛。
- **scheduler 是锁序末端**：`_lock` 段内不得取 `reg.lock`、不得落盘；`begin`/`seek_to_byte` 调 `tick` 前必须已放锁（否则首窗预约静默丢失）。
- 门控「只需两块」是**开播条件**，不是「只下两块」——开播后仍按窗口持续补。

## 复用速查
- 播放慢/不出画面：先算 `window_pieces(块长)` 与 `tail_window_bytes(文件大小)` 是否符合预期 → 再查门控是否卡在尾入口
- 改窗口语义：**先改 parity 夹具**（`window_pieces`/`tail_*` 在 `parity.json` 冻结），再改两端
- 拖动摇摆：查 `_clear_deadlines` 是否执行、点播是否夹到 `LOOKAHEAD_PIECES`
- 契约伪代码：`docs/contract_spec.md:86-120`；方案：`plan/07_large_piece_playback_plan.md`

## 陷阱
- **块数口径与字节口径混用**是历史 P0 根源：4MB 块下 `LOOKAHEAD_PIECES=60` 等价 240MB 全 ASAP，头迟迟凑不出连续前缀（真机缓冲恒 0%、30s 不出画面）。任何「块数上限」都必须经 `window_pieces` 换算。
- **不清旧 deadline 就跳转**：远端残留块与新位置争带宽，用户看到「拖回已缓存区反而卡」。
- **`begin` 里在锁内调 `tick`**：非阻塞取锁失败，首窗预约静默丢失——现象是「开播后一直不下载」，无异常无日志。
- 状态栏「缓存」口径是**已下载字节**（`file_progress` 汇总），不是 `.preview` 目录的**预分配尺寸**；4.1GB 稀疏文件不会一上来就显示「缓存 4.1GB」。配额判定仍按目录占用——**两套口径不同，不互换**。
- 客户端开启**下载限速** + 4MB 大块可能硬停滞（libtorrent 限速器与本地大块通道交互，不在应用层可控范围）；遇「越下越慢最后不动」先在设置里关限速。
