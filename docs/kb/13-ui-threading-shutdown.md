# 13 UI 线程模型与关窗停机

> 知识单元 ID: magnet-viewer-13-ui-threading-shutdown ｜ 层: knowledge ｜ 证据: `ui/main_window.py:19-26`、`ui/main_window.py:34`、`ui/main_window.py:60-63`、`ui/main_window.py:72-78`、`ui/main_window.py:187-196`、`ui/main_window.py:670`、`ui/main_window.py:672-725`、`ui/main_window.py:727-780`、`ui/main_window.py:782-821`、`ui/main_window.py:823-840`、`ui/inbound_host.py:21-40`、`ui/inbound_host.py:51-54`、`docs/ARCHITECTURE.md:171-184`、`tests/close_lag_test.py:57-58`、`tests/close_lag_test.py:64-99`、`tests/close_lag_test.py:175-199`

# 功能名
**GUI 线程只做 GUI，所有阻塞动作（解析、探测、入站、下载收尾）搬到后台线程，结果经 Qt 信号回主线程**；关窗不阻塞事件循环——先起遮罩 + 后台收尾线程，再 100ms 轮询，最多等 `SHUTDOWN_HARD_TIMEOUT_MS = 10000` 就强制关窗。配套一套「停机窗口守卫」：`_shutdown_started` 一置真，22 个入口/桥回调首行早退，窗口期内不再起新工作、不弹模态。

# 生效条件
- 三条标志语义不同，混用即 bug（`ui/main_window.py:72-78`、`:735-741`）：
  - `_shutdown_started`：停机窗口**一开始**置真且**永不复位**，所有守卫读它（`:762`）。
  - `_shutting_down`：语义是「**已真正关窗**」，只在 `_force_close` 里置真，`closeEvent` 用它放行关闭（`:747-748`、`:832-834`）。
  - `_shutdown_done` / `_shutdown_stage`：后台线程写的完成标志与进度文案，GUI 线程只读（`:823-828`）。
- 后台线程**绝不碰任何 QWidget**：`_shutdown_worker` 只写 `_shutdown_stage` 与 `_shutdown_done`（`:689-691`）；入站探测同样只经 `_InboundBridge` 信号回主线程（`ui/inbound_host.py:24-29`）。
- 信号桥必须是 `QObject` 子类且是**实例属性**（`ui/main_window.py:60-63`、`ui/inbound_host.py:21-29`、`:38`）——跨线程 `emit` 靠 Qt 的队列连接投递到主线程事件循环。
- `ui/*` 只准 import `core.models` / `core.config` / `core.fetcher`(facade) / `core.logutil`（`:23-26`，白名单同 `docs/ARCHITECTURE.md:171-184`）。其余能力（cache_guard/stream_server/inbound…）一律经 `SessionManager` facade 取用，协作者模块同受约束。

# 子功能
- **跨线程信号桥 `_Bridge`**：`class _Bridge(QObject)`（`:60`），带 `metadata_ready = Signal(object)` 与 `resolve_failed = Signal(str)`（`:62-63`）；解析在后台线程跑完 `emit`，槽在主线程更新树/错误条。
- **入站探测桥 `_InboundBridge`**：`done = Signal(dict)` / `failed = Signal(str)`（`ui/inbound_host.py:28-29`），`detect()` 先过 `win._shutdown_started` 守卫（`:51-52`）再防重入 `self._running`（`:53-54`），随后禁用按钮 + 改文案「检测中…」（`:56-57`）；探测阻塞约 3s（SSDP M-SEARCH 等待），所以必须后台。
- **四协作者（Wave 2 拆分）**：`ui/cache_host.py:82` `class CacheHost` / `:85` `__init__(win)`；`ui/stream_host.py:149` `class StreamHost` / `:169` `__init__(win)`；`ui/task_controller.py:44` `__init__(win)`；`ui/inbound_host.py:32` `class InboundHost` / `:35` `__init__(win)`。全部**晚绑定宿主**（持 `self._win`，用时读属性），所以守卫仍留在 MainWindow 入口槽、协作者方法体不重复守卫（`:19-21`）。
- **两个周期定时器**：`_status_timer` 700ms → `_refresh_status`（`:187-196`、`:612`）；`_cache_timer` 30_000ms → `_refresh_cache_usage`（`:187-196`）。关窗第一步就把它们 `stop()`（`:758-761`），否则 700ms 刷新会打到半死的会话上。
- **停机遮罩**：`_show_shutdown_overlay`（`:797-821`）建 `QWidget(self)`、`setObjectName("shutdownOverlay")`、显式 `setAttribute(Qt.WA_StyledBackground, True)`（`:805`，不依赖样式引擎隐式置位）、`QLabel("正在保存并退出…")` + 不确定进度条 `setRange(0,0)`（`:811-815`），几何取 `centralWidget().geometry()` 并 `raise_()`；`resizeEvent` 里同步跟随几何（`:782-795`）。
- **22 个停机守卫入口槽**：`_on_metadata/_on_error/_resolve/_resolve_input/_pick_torrent/dropEvent/_add_download_flow/_confirm_add_task/_preview_to_download/_open_settings/_open_preview/_on_gallery_file/_on_stream_failed/_retry_stream/_task_pause/_task_resume/_task_remove/_task_priority/_task_open_preview/_on_seek/_on_scrub_preview/_clear_cache_now`（清单见 `tests/close_lag_test.py:64-87`），首行统一 `if self._shutdown_started: return`。

# 执行
```
用户点 × → closeEvent(event)                        ui/main_window.py:727
  ├ _shutting_down 为真 → super().closeEvent() 放行   :747-748
  ├ 遮罩已存在 → event.ignore() 直接返回（不重复起线程） :750-752
  └ 首次关闭（try 包裹，异常回退同步放行 :771-780）：
      event.ignore()                                  :754
      _status_timer.stop() / _cache_timer.stop()      :758-761
      _shutdown_started = True                        :762
      _show_shutdown_overlay()                        :763 → :797-821
      Thread(_shutdown_worker, daemon=True).start()   :764-765
      QTimer(self) 100ms → _poll_shutdown，start()     :766-769
      QTimer.singleShot(10000, _force_close)          :770

后台线程 _shutdown_worker（:672-725）
  ① _shutdown_stage="正在保存任务状态…"                :699
  ② exit_clear = bool(cfg.get("clear_cache_on_exit"))  :706   ← 单读（D4b）
     exit_keep = _live_cache_dirs() if exit_clear else set()  :707  ← C1 快照必须早于 shutdown
  ③ session.shutdown()          ≈3.8s 主体（2s join + 最多 3s fastresume drain） :708
  ④ server.shutdown()           ≈0.5s                 :710
  ⑤ 若 exit_clear：_clear_preview_cache_now(keep_dirs=exit_keep, log_key="main.close.clear_cache")  :719-721
  finally: _shutdown_done = True                      :724-725

GUI 线程 _poll_shutdown（100ms，:823-828）
  label.setText(_shutdown_stage) → 若 _shutdown_done: _force_close()
_force_close（:830-840）
  if _shutting_down: return（幂等） → _shutting_down=True → _shutdown_timer.stop()（RuntimeError 吞掉）→ self.close()
```
确切常量/阈值：`SHUTDOWN_HARD_TIMEOUT_MS = 10000`（`:670`）；轮询间隔 `setInterval(100)`（`:767`）；状态刷新 700ms、缓存用量 30_000ms（`:187-196`）；窗口 `resize(1200, 800)` / `setMinimumSize(960, 640)`（`:82-83`）；遮罩进度条 `260×6`（`:814-815`）；入站探测阻塞约 3s（`ui/inbound_host.py:45-46`）。实测关窗曲线：首次 `close()` < 200ms 返回且窗口仍可见 → 遮罩 → 后台收尾 ≈3.8s → 完成或 10s 硬超时强制关窗。

# 验证方式
```bash
# 1) 关窗延迟 + 22 守卫清点（AST 逐条断言首条语句恰为 if self._shutdown_started: return）
.\.venv\Scripts\python.exe tests\close_lag_test.py
# 2) 主题/样式门禁（关窗遮罩的 QSS 规则也在里面）
.\.venv\Scripts\python.exe tests\theme_check.py
# 3) 越层 import 自查：ui/* 只准四类 core 模块（`from core import logutil` 这种裸包导入要展开成 core.logutil 再比）
.\.venv\Scripts\python.exe -c "import ast,glob;OK={'core.models','core.config','core.fetcher','core.logutil'};bad=[];[bad.append((p,n.lineno,n.module,a.name)) for p in glob.glob('ui/*.py') for n in ast.walk(ast.parse(open(p,encoding='utf-8').read())) if isinstance(n,ast.ImportFrom) and (n.module or '').startswith('core') for a in n.names if (n.module+'.'+a.name if n.module=='core' else n.module) not in OK];print('违规',bad if bad else '0 条')"
```
判据：① `close_lag_test` 全绿——`FAST_LIMIT = 0.2` 秒内首次 `close()` 必须返回且窗口仍 `isVisible()`（`tests/close_lag_test.py:57`），后台收尾在 `WORK_TIMEOUT = 5.0` 秒内完成（`:58`）；AST 清点 22 个入口全部首行守卫（`:175-199`、`:590-601`），`NOT_GUARDED` 的 7 项（`_refresh_status/_stop_preview/_task_open_dir/_enforce_cache_quota/_clear_preview_cache_now/resizeEvent/closeEvent`，`:90-99`）**必须不被误加守卫**。② `theme_check` 输出 `=== 主题门禁：OK ===`。③ 第 3 条命令输出 `违规 0 条`（实测当前仓库为 0 条，`ui/main_window.py:43` 的 `from core import logutil` 是合法裸包导入）。

# 不适用条件
- **`_shutting_down` 不能当守卫**：窗口期它仍是假，拿它判早退等于没有守卫；反向同理，用 `_shutdown_started` 判「能否关窗」会死锁（`:735-741`）。
- **硬超时不是「安全兜底」而是有损路径**：`_shutdown_worker` 跑在 daemon 线程，10s 到点强关会**中途截断**，最新 fastresume 可能来不及落盘，下次启动按更早的 `.resume` 续传或重新校验未确认分块（`:682-685`）。
- **保护名单必须在 `session.shutdown()` 之前快照**：`SessionCore.shutdown` 末段 `clear_runtime_state_locked()` 会清空注册表，事后取 `protected_dirs()` 必为空 → 会删掉 convert 转正任务的 `.preview/<ih>`（`:703-707`、`:715-718`）。
- **退出清理不清 `downloads/`**：只清预览缓存，任务持久化文件（`.tasks.json`/`.resume`）保留，且根目录须过受管标记守卫（`:711-714`）。
- **不保证「关窗即干净」**：`closeEvent` 整体 try/except，异步组件逆常时回退 `super().closeEvent(event)` 同步放行（`:771-780`）——此时没有遮罩、没有收尾线程，可能留下未 flush 的状态。
- **`_InboundBridge` 不在 22 入口清点表内**：它的守卫是「逐字保留」而非 AST 断言覆盖（`ui/inbound_host.py:9-11`）。

## 复用速查
- 新增一个会阻塞的入口：① 后台 `Thread(daemon=True)` 干活；② 建一个 `QObject` 子类的 Signal 桥（实例属性，别用局部变量——会被 GC 掉导致信号丢失）；③ 桥的槽在主线程改控件；④ 入口方法**首行**加 `if self._shutdown_started: return`，并同步把名字加进 `tests/close_lag_test.py:64-87` 的 `GUARDED`。
- 新增一个周期定时器：创建时记到 `self._xxx_timer`，并在 `closeEvent` 的 `:758-761` 那个元组里加进去，否则关窗窗口期还会触发。
- 要读会话/缓存状态给 UI：经 `SessionManager` facade，不要 `import core.cache_guard`。
- 想确认「现在是否停机窗口期」：读 `self._shutdown_started`；想确认「窗口是否已关」：读 `self._shutting_down`。

## 陷阱
- **`event.ignore()` 之后必须保证终有一条放行路径**：`closeEvent` 先 `ignore()` 再起异步组件，任何一步抛异常都会让窗口永远关不掉（只能杀进程）——所以 `:771-780` 的 except 分支必须 `_shutting_down = True` + `super().closeEvent(event)`。
- **重复 close 不重入**：遮罩非空时直接 `event.ignore()` 返回（`:750-752`），别再起第二个后台线程/第二个硬超时。
- **`_shutdown_timer.stop()` 要吞 `RuntimeError`**：关窗竞态下底层 C++ 对象可能已销毁（`wrapped C/C++ object deleted`），`:838-839` 只捕这一个异常，别改成裸 `except`。
- **遮罩不显式 `WA_StyledBackground` 可能不绘制背景**：PySide6 6.11 会替被 QSS 规则命中的 QWidget 隐式打开该位，但显式置位在正常/逆常下都成立且不会双绘（`:801-805`）。
- **遮罩几何只在创建时取一次会错位**：拖边框/最大化/DPI 变化后只盖旧区域——`resizeEvent` 必须同步（`:782-795`）。
- **后台线程写 GUI 属性是最隐蔽的崩溃源**：`_shutdown_worker` 只写字符串/布尔，**不** `setText`、**不** `QMessageBox`、**不** `update()`。
- **`cfg.get("clear_cache_on_exit")` 只能读一次**：双读之间设置被改会「快照了却不清理 / 清理了没快照」（`:700-706`）。
