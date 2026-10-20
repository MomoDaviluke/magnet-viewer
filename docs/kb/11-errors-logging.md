# 11 错误处理与日志（logutil / exceptions）

> 知识单元 ID: `magnet-viewer-11-errors-logging` ｜ 层: knowledge ｜ 证据: `core/logutil.py:1-143`、`core/exceptions.py:1-83`、`ui/main_window.py:60`、`ui/inbound_host.py:21`、`core/stream_server.py:523`

## 功能名

统一日志入口 + 7 类业务异常层级 + 后台线程→UI 的错误传递通道。

三条纪律：**日志绝不抛异常**、**异常分层可归因**、**错误不静默吞**（要么记录、要么上报 UI、要么明确降级并注释说明）。

## 生效条件

- 任何 `except` 块（尤其是 core/ 里的宽泛捕获）
- 后台线程（alert 循环 / 流服务 handler / 探测线程）要向 UI 报错
- 新增异常类型
- 排查「没有报错但行为不对」

## 子功能

### 1. 统一日志入口 `core/logutil.py`（**无 logger 对象，是模块级函数**）

`LOGGER_NAME = "magnet_viewer"`（`:31`）、`LOG_FILENAME = "magnet-viewer.log"`、`MAX_BYTES = 1 MB`、`BACKUP_COUNT = 3`（`:31-34`）。

公开 API（**全是模块级函数，没有 `get_logger()`**——旧版本章臆造过这个方法名）：

| 函数 | 行 | 说明 |
|---|---|---|
| `default_log_dir()` | `:41` | 系统临时目录下 `magnet_viewer_logs` |
| `setup(log_dir=None, *, console=False) -> str` | `:46` | 初始化（**幂等**），返回日志路径；`console=True` 同时输出 stderr |
| `set_enabled(enabled)` | `:98` | 运行日志总开关（对应配置 `logging_enabled`，关闭后全部调用降为空操作） |
| `is_enabled()` | `:104` | |
| `log_path()` | `:108` | 当前日志文件路径 |
| `log_exception(tag, exc=None)` | `:127` | **只在 except 块内有栈** |
| `log_warning(tag, msg)` | `:138` | |
| `log_info(tag, msg)` | `:142` | |

设计约束（模块 docstring 原文，`:17-23`）：①**绝不因日志本身抛异常**——所有入口吞掉自身错误，日志是旁路设施；②线程安全（`logging` 本身线程安全，不再加锁）；③可关闭；④滚动（1MB × 3 份）。

> **没有 `get_logger(__name__)` 这种用法**，也没有「模块级 logger」概念。调用一律 `from .logutil import log_warning, log_exception`。
> 历史`self-guard` 说明：`logutil.py` 自身的 `except` 是**唯一登记豁免**（它不能再调自己）。

### 2. 异常层级 `core/exceptions.py`

`MagnetError(Exception)` 为根，**7 个类 = 1 基类 + 6 子类**（`:29` 起）：

`ParseError`（解析）`SessionError`（会话）`DownloadError`（下载）`CacheError`（缓存）`StreamError`（流服务）`StorageError`（持久化）。

用途是**归因**，不是「为了有异常而抛」。两条纪律（模块 docstring 原文）：

1. **业务分支**只捕获实际可能抛出的具体类型（`OSError`/`ValueError`/`KeyError`/`RuntimeError`/`lt` 异常），需要向上层传领域语义时 `raise XxxError(...) from e` 保留原始链；
2. **基础设施兜底**（HTTP handler / alert 循环 / 进程退出清理 / 日志器自身）允许宽泛捕获，但**必须**「有日志记录 + 注释说明为何宽泛」，绝不静默 pass。

**既有对外契约抛出的 `ValueError`/`RuntimeError` 不在此层级内、也不做转换**（`TaskOps.add_task` 空源抛 `ValueError`、会话未启动抛 `RuntimeError`，`taskops_test` 有断言）——收窄的是「捕获侧」，「抛出侧」契约保持稳定。

### 3. 后台 → UI 传递

core 层**不 import Qt**；后台线程回调经：
- `ui/main_window.py:60` 的 `_Bridge(QObject)`（QObject + Signal）marshal 回 UI 线程
- `ui/inbound_host.py:21` 的 `_InboundBridge(QObject)`

**绝不在后台线程直接碰 widget**。

### 4. 降级而非崩溃

| 故障 | 降级行为 |
|---|---|
| `.meta` 缓存损坏 | 按未命中处理并静默重建（[06](06-metadata-cache.md)） |
| fastresume 损坏 | 静默重建，绝不阻断启动（[07](07-persistence-resume.md)） |
| 代理密码解不出 | 返回空串 → 表现为「代理认证失败」而非崩溃 |
| 监听端口占用 | 回退随机端口；再失败才抛（[08](08-session-config.md)） |
| 缓存目录高风险 | 回退默认目录并写回设置 |

**只有不可恢复错误才进 `FAILED` 态。**

### 5. 宽泛捕获的分布（实测口径）

`core/` + `ui/` 中 `except Exception` **52 处**、`except BaseException` **1 处**（2026-10-20 实测 `grep -rn`）。
历史审计曾记「31 处」「27 处」——**引用此数前必须重新 grep**，该数字随重构单调变化。

**允许宽泛的登记场景**（每处都必须带注释）：
- `_QuietHTTPServer.handle_error`（`core/stream_server.py:523`）——只吞 4 类网络异常，不刷屏
- alert 循环 / UI 线程回调 / 进程退出清理 / 日志器自身（4 个最终兜底点）
- 宿主注入回调边界（`warn`/`keep_dirs`/配置闭包）——异常类型不可枚举
- 单任务恢复损坏（绝不能阻断整个启动）

**禁止**：`except Exception: pass`。历史 P0 教训（`logutil.py:4-14` 原文）：告警批次异常导致 `metadata_received_alert` 整批丢弃、流服务回调签名错误被吞后降级为「按完整静态文件服务」把稀疏零数据喂播放器、路径映射键错位导致预览静默退化。

### 6. 不刷屏

`_QuietHTTPServer.handle_error` 只吞 4 类网络异常；周期性失败的日志要限流，不要每拍打一行。

## 执行

```
记录错误（标准形态）:
  try:
      risky()
  except SpecificError as e:
      log_warning("tag", f"可归因的失败：{e}")     # 记录 + 归因
      fallback()                                   # 降级
  except Exception as e:
      log_exception("tag", e)                      # 完整栈（仅 except 块内有栈）
      raise

后台线程报错到 UI:
  bridge.error.emit(msg)  → UI 槽在 Qt 主线程执行
  绝不: widget.setError(msg)    ← 跨线程碰 UI 必崩

新增异常类型:
  1) 先判断能否归入现有 6 个子类（优先复用）
  2) 确实需要 → 继承 MagnetError 下合适分支
  3) 调用点必须真的处理它，不要造只 raise 不 catch 的类
```

## 验证方式

```bash
# 全量回归（含错误路径）——没有 run_all.py，用运行器
.venv/Scripts/python.exe regression_run.py
# 流服务失败路径（503 + X-Why）
.venv/Scripts/python.exe tests/wait_timeout_test.py
# 缓存损坏自愈
.venv/Scripts/python.exe tests/perf_cache_test.py
# 关窗收尾（异常不得卡死进程）
.venv/Scripts/python.exe tests/close_lag_test.py
# 日志行为自检（开关、路径、滚动参数）
.venv/Scripts/python.exe -c "from core import logutil; print(logutil.setup()); print(logutil.log_path()); logutil.log_warning('t','ok')"
```

判据：`regression_run.py` 退出码 0；故意损坏 `.meta`/`.fastresume` 后程序仍能启动（按未命中重建）；
`logutil.setup()` 幂等返回同一路径；`set_enabled(False)` 后所有日志调用静默空操作。

> ⚠ 旧版本章引用的 `tests/run_all.py` **不存在**（已核验），运行器是仓库根的 `regression_run.py`。

## 不适用条件

- **不要为日志失败加 try/except 套娃**：logutil 内部已保证不抛；调用点不必再包。
- **不要用 `except Exception: pass`**：静默吞是历史缺陷高发点。至少 `log_exception`。
- **不要为每种小错误造新异常类**：6 个子类够用；异常层级不是 taxonomy 玩具。
- **不要把既有 `ValueError`/`RuntimeError` 契约改成 `MagnetError` 子类**：`taskops_test` 有断言，改了会红。
- 安卓端异常层级独立（Kotlin），语义对齐但代码不共享。

## 复用速查

- 「没报错但不对」→ 先确认该路径是否有 `except: pass`，再查 `logging_enabled` 是否被关、日志级别是否被过滤
- 「UI 卡死/崩溃」→ 查是否后台线程直接碰 widget（必须走 `_Bridge` / `_InboundBridge`）
- 「错误文案看不懂」→ `X-Why` 头 + `last_response_note()` 是流侧归因入口（[05](05-stream-server.md)）
- 「日志在哪」→ `logutil.log_path()`；默认 `%TEMP%\magnet_viewer_logs\magnet-viewer.log`，1MB × 3 份
- 契约：`docs/contract_spec.md` 错误与日志节

## 陷阱

- **`core/` 里出现 `from PySide6 import ...` 就是分层违规**：core 必须能在无 GUI 环境跑（`tests/` 大量用例依赖这点）。
- **日志格式化里 `%s` 惰性求值**：不要用 f-string 拼大对象，热路径（UI 每拍 700ms）会白烧 CPU。
- **`log.exception` 只在 except 块内有栈**：在别处调用等于 `log.error`。
- **`logutil` 自身唯一的 `except` 是登记豁免**：不能再给它套 try/except，它是旁路设施的最外圈。
- **静默丢写**：`Edit` 之后必须立刻回读——历史出现过两次「编辑成功但内容没落盘」（[20](20-pitfalls.md) §3）。
- 失败文案要能被用户转述：带 `X-Why` 值、`info_hash` 前 8 位、操作名，而不是「出错了」。
