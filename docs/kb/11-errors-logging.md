# 11 错误处理与日志（logutil / exceptions）

> 知识单元 ID: `magnet-viewer-11-errors-logging` ｜ 层: knowledge ｜ 证据: `core/logutil.py`、`core/exceptions.py`、`ui/main_window.py`（_Bridge）、各处 `except` 纪律

# 功能名
统一日志入口 + 7 类异常层级 + 后台线程→UI 的错误传递通道。
三条纪律：**日志绝不抛异常**、**异常分层可归因**、**错误不静默吞**（要么记录、要么上报 UI、要么明确降级）。

# 生效条件
- 任何 `except` 块
- 后台线程（alert 循环/流服务/探测线程）要向 UI 报错
- 新增异常类型
- 排查「没有报错但行为不对」

# 子功能
1. **统一日志入口** `core/logutil.py`：
   - 单点配置 handler/格式/级别；模块级 `get_logger(__name__)`
   - **绝不因日志失败而抛异常**（磁盘满、编码错、handler 关闭都不能中断业务）
   - 不向调用方传播日志异常
2. **异常层级** `core/exceptions.py`：`MagnetError` 为根，下分 7 类——
   `ParseError`（解析）、`SessionError`（会话）、`DownloadError`（下载）、`CacheError`（缓存）、
   `StreamError`（流服务）、`StorageError`（持久化）等。用途是**归因**，不是「为了有异常而抛」。
3. **后台→UI 传递**：core 层**不 import Qt**；后台线程回调经
   `ui/main_window.py:60` 的 `_Bridge`（QObject + Signal）与 `ui/inbound_host.py:21` 的 `_InboundBridge` marshal 回 UI 线程。
   绝不在后台线程直接碰 widget。
4. **降级而非崩溃**：缓存损坏 → 按未命中重建；fastresume 损坏 → 静默重建；代理密码解不出 → 空串 + 认证失败提示；
   监听端口占用 → 降级提示继续。**只有不可恢复错误才进 FAILED 态**。
5. **流服务诊断头**：`X-Why` / `X-Ready-Bytes` / `Retry-After` 是给播放器与用户的双重归因（见 [05](05-stream-server.md)）；
   `last_response_note()` 把最近一次流应答摘要带给 UI。
6. **不刷屏**：`_QuietHTTPServer.handle_error` 只吞 4 类网络异常；周期性失败的日志要限流，不要每拍打一行。

# 执行
```
记录错误（标准形态）:
  try:
      risky()
  except SpecificError as e:
      log.warning("可归因的失败：%s", e)     # 记录
      fallback()                            # 降级
  except Exception:
      log.exception("未预期失败")            # 完整栈
      raise                                 # 或转 FAILED 态

后台线程报错到 UI:
  线程内 → bridge.error.emit(msg)   → UI 槽在 Qt 主线程执行
  绝不: widget.setError(msg)  ← 跨线程碰 UI 必崩
```
新增异常类型：
```
1) 判断能否归入现有 7 类（优先复用）
2) 确实需要新类 → 继承 MagnetError 下的合适分支
3) 调用点必须真的处理它，不要造一个只被 raise 不被 catch 的类
```

# 验证方式
```bash
# 全量回归（含错误路径）
.venv/Scripts/python.exe tests/run_all.py
# 流服务失败路径（503/X-Why）
.venv/Scripts/python.exe tests/wait_timeout_test.py
# 缓存损坏自愈
.venv/Scripts/python.exe tests/perf_cache_test.py
```
判据：`run_all` 全绿；故意损坏 `.meta` / `.fastresume` 后程序仍能启动（按未命中重建）。

# 不适用条件
- **不要为日志失败加 try/except 套娃**：logutil 内部已保证不抛；调用点不必再包。
- **不要用 `except Exception: pass`**：静默吞是历史缺陷高发点。至少 `log.exception`。
- **不要为每种小错误造新异常类**：7 类够用；异常层级不是 taxonomy 玩具。
- 安卓端异常层级独立（Kotlin），语义对齐但代码不共享。

## 复用速查
- 「没报错但不对」：先确认该路径是否有 `except: pass`，再查日志级别是否被过滤
- 「UI 卡死/崩溃」：查是否后台线程直接碰 widget（必须走 `_Bridge`）
- 「错误文案看不懂」：`X-Why` 头 + `last_response_note()` 是流侧归因入口
- 契约：`docs/contract_spec.md` 错误与日志节

## 陷阱
- **`core/` 里出现 `from PySide6 import ...` 就是分层违规**：core 必须能在无 GUI 环境跑（`tests/` 大量用例依赖这点）。
- **日志格式化里 `%s` 惰性求值**：不要用 f-string 拼大对象，热路径（每拍 700ms）会白烧 CPU。
- **`log.exception` 只在 except 块内有栈**：在别处调用等于 `log.error`。
- 失败文案要能被用户转述给客服：带 `X-Why` 值、`info_hash` 前 8 位、操作名，而不是「出错了」。
