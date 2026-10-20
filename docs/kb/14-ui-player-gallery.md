# 14 播放器与画廊

> 知识单元 ID: magnet-viewer-14-ui-player-gallery ｜ 层: knowledge ｜ 证据: `ui/preview_player.py:46`、`ui/preview_player.py:49-53`、`ui/preview_player.py:56-70`、`ui/preview_player.py:72-99`、`ui/preview_player.py:108`、`ui/preview_player.py:110`、`ui/preview_player.py:118-125`、`ui/preview_player.py:191-198`、`ui/preview_player.py:203-212`、`ui/preview_player.py:222-238`、`ui/preview_player.py:318`、`ui/preview_player.py:364-430`、`ui/gallery.py:17-18`、`ui/gallery.py:29-42`、`ui/gallery.py:65-68`、`ui/gallery.py:72-97`、`ui/gallery.py:104-114`、`ui/gallery.py:116-141`、`ui/gallery.py:143-169`、`ui/gallery.py:171-177`、`ui/main_window.py:585`、`core/pieceview.py:48`、`core/pieceview.py:54`

# 功能名
**边下边播的视频播放器（`VideoPreviewWidget` + `BufferedSlider`）与图片画廊（`GalleryWidget`）**：播放器把「已落盘可读的分段」画在进度条 groove 上，拖动时防抖 seek 并按目标区间预取；画廊按任务落盘根目录读已下载图片缩略图，切到未下载的图片就发 `file_requested` 触发按需下载。

# 生效条件
- 分段着色只在**会话层已把 piece 落盘**的区间上成立：分段来自 `fetcher.buffered_segments_of_preview`（`ui/preview_player.py:49`），`total <= 0` 时 `set_segments` 直接清空（`:60-63`）；空区间 `e > s` 才收（`:65`）。
- 分段色必须**绘制时**读 `ui.theme.SLIDER_SEGMENT`（`:51-53`）——`from ui.theme import SLIDER_SEGMENT` 会固化导入期快照，切主题后不跟随。
- 画廊路径必须是 `disk_root(result.cache_dir, save_subdir)`（`ui/gallery.py:104-114`），即包含任务隔离子目录 `.preview/<ih>` / `downloads/<ih>`；直接用 `result.cache_dir` 拼会让磁盘路径恒不存在，已下载图片永远显示「下载中…」（P0-2 历史缺陷）。
- 缩略图载入有双重判据：`progress[f.index] >= f.size > 0` **且** `os.path.isfile(path)`（`ui/gallery.py:116-127`），缺一不可——前者防「字节够但文件没写完」，后者防「状态说够了但盘上没有」。
- 实时分段探测有预算上限：`SEG_PROBE_BUDGET = 256`（`core/pieceview.py:54`），超预算走 `k = ceil(n / 256)` 降采样；`MAX_ADVANCE = 4096`（`:48`）。所以**进度条分段会停在开播那刻的覆盖**，不是实时全量。

# 子功能
- **`BufferedSlider`（`:46`）**：`set_segments(segs, total)`（`:60-66`）把字节区间归一化为 0~1 比例并 `update()`；`clear_segments()`（`:68-70`）；`paintEvent`（`:72-99`）用 `QStyleOptionSlider` + `CC_Slider`/`SC_SliderGroove` 取 groove 矩形，`QColor(*theme.SLIDER_SEGMENT)`，`bar_h = max(4, groove.height() // 3)` 逐段 `drawRect`，最后只重画 `SC_SliderHandle` 以免 handle 被分段盖住。
- **播放器控件 `VideoPreviewWidget`（`:102`）**：四个 Signal（`:103-106`）`play_toggled(bool)` / `seek_requested(int)` / `scrub_preview(int)` / `stream_failed()`；`QMediaPlayer` + `QAudioOutput` + `QVideoWidget`（`:127-131`）；标题 `setObjectName("playerTitle")` 且 `setProperty("error", False)`（`:133-137`）。
- **seek 防抖状态机（`:118-125`）**：`_seek_target: int | None`、`_seek_at: float`、`_drag_handled`、`_jumping`、`_resume_ms`、`_errored`、`_wait_stage`。`_mark_seek(v)`（`:379-383`）写 `_seek_target = v`、`_seek_at = time.monotonic()`、`_jumping = True`——`_on_player_error` 据此把播放位置回滚到跳转目标（`:340-354`）。
- **拖动预取节流**：`SCRUB_INTERVAL_MS = 300`（`:108`），`_on_slider_moved`（`:385-405`）按 `now - self._last_scrub < 0.3` 早退，节流通过后 `scrub_preview.emit(int(v / dur * self._size))`；`request_range` 自带 60 块上限，误预取带宽代价可控（`:391`）。
- **点击 seek 与拖动 seek 分流**：`sliderReleased → _on_seek`（`:191`）、`sliderMoved → _on_slider_moved`（`:192`）、`valueChanged → _on_value_changed`（`:199`）；`_click_timer` 单发 400ms（`:195-198`）把「点击轨道跳转」与「拖动结束」区分开，`_on_value_changed`（`:407-416`）用 `abs(value - position) > 2000` 判定为点击。
- **错误态**：`_set_title_error(on)`（`:222-232`）改 `setProperty("error", ...)` 后必须 `unpolish` + `polish` + `update()`；`show_error(message)`（`:234-238`）加 ⚠ 前缀并写 `buffer_label`；`_restore_title`（`:240-242`）复位。
- **画廊 `GalleryWidget`（`ui/gallery.py:17`）**：`file_requested = Signal(object)`（`:18`）；`thumb_list` 为 IconMode 列表（`setObjectName("thumbList")`，iconSize 120×120，gridSize 140×160，spacing `SP_SM`，`setFixedWidth(200)`，`:29-37`）；`viewer` 为 `setObjectName("imageViewer")`、最小 300×300（`:39-42`）；`QTimer` 1200ms 轮询 `_poll_completed`（`:65-68`）。
- **画廊交互**：`set_result`（`:72-90`）`blockSignals` 定位首图以免触发下载；`show_file`（`:92-97`）；`_show_index`（`:143-164`）未下载则 `file_requested.emit(f)`（`:158`）；`wheelEvent`（`:171-177`）Ctrl+滚轮缩放，factor `1.15`/`0.87`，clamp `0.2~5.0`。

# 执行
```
播放器
  session 侧 buffered_segments_of_preview → update_segments(segs)  ui/preview_player.py:318
    → slider.set_segments(segs, total) 归一化 0~1            :60-66
  sliderMoved → _on_slider_moved                              :192 / :385-405
    → 节流 SCRUB_INTERVAL_MS=300 未到则 return                 :396
    → scrub_preview.emit(int(v/mx*self._size))（mx=slider.maximum()）:403-405
  sliderReleased → _on_seek(v)                                :191 / :364-377
    → maximum() <= 0 直接 return
    → _mark_seek(v)：_seek_target=v / _seek_at=monotonic() / _jumping=True  :379-383
    → _drag_handled = True；_click_timer.start()（400ms）      :375
    → player.setPosition(v)；_emit_seek_byte(v) 请求目标区间    :377
  valueChanged → _on_value_changed                            :407-416
    → abs(value - player.position()) > 2000 → 视为点击 → _click_timer.start()
  _click_timer 超时 → _on_click_seek                          :198 / :418-429
  player errorOccurred → _on_player_error                     :340-354
    → _resume_ms = _seek_target 或 position；_errored=True；slider.setEnabled(False)；show_error；stream_failed.emit()
  stop()/set_stream() → _reset_seek_state()（停 timer、清 _drag_handled/_seek_target/_jumping） :203-212

画廊
  set_result(result) → 填列表 + blockSignals 选首图            ui/gallery.py:72-90
  点缩略图 → _show_index(row)                                  :143-164
    → 已下载（progress >= size 且 isfile）→ _load_thumb → viewer
    → 未下载 → file_requested.emit(f)                          :158
  MainWindow._on_gallery_file(f)                               ui/main_window.py:585
    → 停机守卫 → 同一文件去重 → _enforce_cache_quota() → session.start_preview(f)
  QTimer 1200ms → _poll_completed：刷新已完成的缩略图          ui/gallery.py:65-68 / :116-127
```
确切常量/阈值：`SCRUB_INTERVAL_MS = 300`（`:108`）；`_click_timer` 单发 `400` ms（`:197`）；点击判定阈值 `2000` ms（`:407-416`）；画廊轮询 `1200` ms（`ui/gallery.py:65-68`）；缩略图 `120×120` / grid `140×160` / 列表宽 `200`（`:29-37`）；缩放 factor `1.15` / `0.87`、clamp `0.2~5.0`（`:171-177`）；`SEG_PROBE_BUDGET = 256`、`MAX_ADVANCE = 4096`（`core/pieceview.py:54`、`:48`）。拖动中预取目标区间的体感收益：seek 后等待 2~3s → 0.5~1.5s。

# 验证方式
```bash
# 1) 分段归一化与空区间过滤（不依赖 GUI）
.\.venv\Scripts\python.exe -c "import ui.preview_player as p, ui.theme as t; s=p.BufferedSlider(); s.set_segments([(0,0),(10,20)], 100); print(s._segments)"
# 2) 画廊路径必须含任务隔离子目录（P0-2 回归）
.\.venv\Scripts\python.exe -c "from core.models import disk_root; print(disk_root('C:/tmp/cache','.preview/abc123'))"
# 3) 全量 UI 特征回归（含播放器/画廊/关窗）
.\.venv\Scripts\python.exe tests\gui_feature_test.py
```
判据：① 输出 `[(0.1, 0.2)]` —— 零长区间被丢弃、比例按 total 归一化（已实测）；② 输出以 `.preview\abc123` 结尾（Windows 反斜杠，实测 `C:/tmp/cache\.preview\abc123`），不是裸 `C:/tmp/cache`；③ `gui_feature_test` 全绿且无 `QObject::startTimer` 类跨线程告警。

# 不适用条件
- **分段进度条不是「实时下载进度」**：`SEG_PROBE_BUDGET = 256` 是实时探测上限，缓存会停在开播那刻（`core/pieceview.py:54`）；`buffered_runs` 刻意**不用**缓存基线位图，因为陈旧基线会让进度条停在开播那刻（`local_torrent_test` 实测「分段覆盖 0% / 0 段」，`core/pieceview.py:313-334`）。想要「下载进度」请读下载页，不是这条。
- **画廊不负责下载**：它只 `emit file_requested`，真正的 `session.start_preview` 与配额检查在 `MainWindow._on_gallery_file`（`ui/main_window.py:585`）——`_enforce_cache_quota()` 必须在 `start_preview` 之前，否则连刷图片会绕过 limit。
- **`set_result` 期间不触发下载**：靠 `blockSignals` 抑制首图选中（`ui/gallery.py:72-90`），别在信号槽里手动再 `emit`。
- **非 Qt 支持的容器不适用**：`QMediaPlayer` 解码面有限，`_on_player_error` 走的是「回滚到 `_resume_ms` + 禁用 slider + 报错」路径，不会自动转码（`:340-354`）。
- **图片缩放只对 viewer 生效**：`wheelEvent` 处理的是 `Ctrl+滚轮`，普通滚轮交给 `super().wheelEvent`（`ui/gallery.py:171-177`）。

## 复用速查
- 要在进度条上画更多信息：改 `BufferedSlider.paintEvent`（`:72-99`），沿用「先 `super().paintEvent` → 取 groove → 画附加层 → 只重画 handle」的顺序，别整条重绘。
- 新增一种 seek 来源：必须经过 `_mark_seek(v)` 记账（`:379-383`），否则错误回滚拿不到目标位置。
- 新增一个跨线程触发的 UI 更新：走 Signal，不在后台线程 `setText`。
- 画廊要加一种文件类型：`_poll_completed` 的完成判据（`progress >= size > 0` 且 `isfile`）与 `_load_thumb` 的解码器要一起改。
- 想调 seek 手感：先调 `SCRUB_INTERVAL_MS`（越小预取越勤、越费带宽），再考虑 400ms 的点击判定窗口。

## 陷阱
- **`from ui.theme import SLIDER_SEGMENT` 会让分段色永不跟随主题**（`:51-53` 的注释就是这条教训）——必须 `import ui.theme as theme` 后读 `theme.SLIDER_SEGMENT`。
- **改动态属性不 `unpolish`/`polish` 样式不刷新**：`_set_title_error` 必须三步都做（`:222-232`），只 `setProperty` 外观不变。
- **`_seek_target` 不重置会污染下一次错误回滚**：`stop()`/`set_stream()` 都要走 `_reset_seek_state()`（`:203-212`、`:251`、`:285`、`:326`）。
- **`maximum() <= 0` 时必须早退**：时长未知（元数据未到）时 `setPosition` 是无效跳转（`:364-377`）。
- **`valueChanged` 与 `sliderReleased` 会重复触发**：靠 `_drag_handled` + `_click_timer.isActive()` 双闸（`:410`）过滤，删掉任一个都会双重 seek。
- **画廊平铺拼路径是 P0-2 级事故**：`result.cache_dir` 后面必须拼 `save_subdir`（`ui/gallery.py:104-114`），否则「图片永不显示」且无任何报错。
- **`QTimer` 1200ms 轮询在关窗窗口期仍在跑**：它读的是已停机会话的状态，所以 `closeEvent` 里要先停周期定时器（`ui/main_window.py:758-761`）。
