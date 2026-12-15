# 05 本地流服务（StreamServer）

> 知识单元 ID: `magnet-viewer-05-stream-server` ｜ 层: knowledge ｜ 证据: `core/stream_server.py:28-48,51-63,126-260,274-340,442-520,531-629`、`docs/contract_spec.md`（Range 语义节）

# 功能名
本地 HTTP Range 流服务：把「已下载分块」以 HTTP 字节流暴露给播放器（QMediaPlayer/ExoPlayer），
未就绪区间**点播 + 等待**（不是直接 416），失败时带诊断头归因。仅监听 `127.0.0.1`。

# 生效条件
- 预览视频时由 `ui/stream_host.py` 构造并启动（经 facade `create_stream_server` 工厂）
- 播放器发 `GET/HEAD` + `Range` 请求
- 多根目录支持：`StreamServer(base_dir, bases=...)`，`download_dir` 在缓存目录之外时仍可服务

# 子功能
1. **只监听本机 + 双鉴权**：`ALLOWED_HOSTS = ("127.0.0.1", "localhost", "::1")`（`:48`）；
   URL 带每会话随机 token 参数 `TOKEN_PARAM = "t"`（`:47`）。无 token 或伪造 Host → **403**（`:107` `_authorized`、`:204` `_respond_forbidden`）。
   防的是 DNS rebinding 与同机其他进程。
2. **Range 语义：只暴露已下载分块**：`_availability`（`:126`）、`_range_available`（`:163`）。
   未下载区间**绝不**返回零数据——历史 P0「稀疏零数据喂播放器」的修复核心。
3. **渐进服务（避免 seek 无上界请求卡死）**：`CHUNK = 256KB`（`:28`）、`PROGRESSIVE_MIN = 256KB`（`:36`）。
   对 `bytes=X-` 这类无上界请求，从 start 起就绪前缀 ≥256KB（或 1.5s 无增长）即回 **206**，播放器读尽后自动续发下一段，
   **不再等待整个剩余区间就绪而超时 416**（`_progressive_ready` `:454`）。
4. **点播 + 等待**：`_demand`（`:442`）通知调度器 `request_range`；`_wait_ready`（`:467`）挂起等待数据到达。
   `DEMAND_RENEW_SECS = 2.0`（`:37`）等待期间幂等续期点播；`STALL_POLLS = 10`（`:45`）判定停滞。
5. **失败带诊断头**：`_respond_503(why)`（`:210`）发 `Retry-After: 1`（`:218`）、`X-Why: <why>`（`:219`）、
   `X-Ready-Bytes: <就绪前缀字节数>`（`:221`）。`X-Why` 取值集合见 `:212-214` 注释；
   416 路径也带 `X-Why: range`（`:234`）。自定义头播放器按 HTTP 规范忽略，**不影响播放**。
6. **并发限流**：鉴权前由 _QuietHTTPServer.process_request 非阻塞准入，每个服务最多 32 个连接线程，满额直接回 503 并断开。线程启动失败或处理结束后归还名额。
   鉴权后，`threading.BoundedSemaphore(max(1, max_concurrency))`（`:554`）限制同时服务数；
   `wait_limiter = BoundedSemaphore(...)`（`:557`，= `max_concurrency × 4` 派生）分离「服务中」与「等待中」；
   handler timeout 15s；`_QuietHTTPServer.handle_error`（`:523`）吞 4 类网络异常不刷屏。
7. **安全边界**：`_is_within(root, path)`（`:51`）用 `os.path.commonpath()` + `normcase` 判定，
   **不用 `startswith`**——后者会把同前缀兄弟目录（`cacheT` vs `cacheT_evil`）误判为合法（历史安全缺陷）。
8. **最近应答摘要**：`last_response_note()`（`:588`）供 UI 显示流侧状态与失败原因（C4 摘要联动）。

# 执行
```
播放器 GET /path?t=<token>  Range: bytes=start-end
  → _authorized()            失败 → 403
  → _availability(fp, logical) → PieceMap/可用性
  → 区间已就绪            → 206 _respond_range
  → 区间未就绪:
       _demand(start,end) → scheduler.request_range  （幂等，有块数上限）
       _wait_ready(...)   → 轮询就绪（最多 20s，期间每 2s 续期点播）
       就绪        → 206
       超时/停滞   → 503 + Retry-After:1 + X-Why + X-Ready-Bytes
       请求本身非法 → 416 + X-Why: range
```
关键方法：`do_GET` `:102`、`_authorized` `:107`、`_availability` `:126`、`_respond_503` `:210`、`_respond_416` `:226`、
`_respond_range` `:238`、`_send_file` `:274`、`_serve` `:311`、`_progressive_ready` `:454`、`_wait_ready` `:467`、
`StreamServer.__init__` `:540`、`start` `:580`、`url_for` `:584`、`shutdown` `:613`。

# 验证方式
```bash
# 流服务语义 + 鉴权 + 分块级可用性 + 点播等待 + 不降级（无 GUI）
.venv/Scripts/python.exe tests/smoke_test.py
# 单文件/多文件种子 × 流服务 206 与磁盘字节一致
.venv/Scripts/python.exe tests/single_file_test.py
.venv/Scripts/python.exe tests/local_torrent_test.py
# 等待超时与门控（含 503/X-Why 路径）
.venv/Scripts/python.exe tests/wait_timeout_test.py
```
判据：`smoke_test` 覆盖「无 token / 伪造 Host → 403」「Range 206」「不可判定 → 503 绝不喂零数据」；
实测 `_is_within` 修复前对 `/../cacheT_evil/secret.mp4` 返回 True 并放行，修复后拒绝。

# 不适用条件
- **不做全功能 HTTP 服务**：只服务预览文件，仅 `GET/HEAD`，仅本机。
- **不按逻辑大小响应未下载区间**：这是硬红线，任何「先返回 200 再补数据」的改法都会复发 P0。
- 允许返回**比请求更短**的合法区间（RFC 7233 §4.1），但「绝不短写」= `Content-Length` 恒等于实际发送字节数。
  安卓旧注释曾混淆二者，勿再犯。
- 503 是**可重试**语义（播放器会重试）；416 是**请求非法**语义。不要把超时误报成 416——FFmpeg 把 416 当致命错误（moov not found 的直接成因）。

## 复用速查
- 播放器打不开/`moov atom not found`：先看响应头 `X-Why`/`X-Ready-Bytes` 与 `last_response_note()`
- 拖动卡死：确认渐进服务（`PROGRESSIVE_MIN`）与点播上限都在
- 安全审计：搜 `startswith` —— 流服务路径校验绝不能用它
- 契约：`docs/contract_spec.md` Range 语义节；双端对应 `stream/StreamServer.kt`

## 陷阱
- **`_is_within` 必须 `commonpath` + `normcase`**：`startswith` 的同前缀兄弟目录误判是实测过的越权读取。
- **416 vs 503 的语义混淆**是 moov 问题的根因：旧实现把「还没下载」当「区间非法」回 416，FFmpeg 直接放弃。
- **等待必须有上界**：无界等待会让播放器线程永久挂起；上界必须与消费端读超时匹配（见 [19](19-perf-timeout-diagnosis.md) 超时链铁律）。
- **鉴权后的两个信号量不要合并**：`limiter` 管服务中、`wait_limiter` 管等待中；合并会让等待请求占满服务槽 → 全员饿死。
- `handle_error` 吞异常是**有意**的（单请求失败不能让服务线程刷屏/崩溃），但只吞 4 类网络异常，不要扩大成 `except Exception: pass`。
