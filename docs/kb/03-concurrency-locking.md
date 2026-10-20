# 03 并发与锁纪律

> 知识单元 ID: `magnet-viewer-03-concurrency` ｜ 层: knowledge ｜ 证据: `core/registry.py:120`、`docs/adr/0001-锁纪律与单锁归属.md`、`docs/ARCHITECTURE.md:215-251`、`core/scheduler.py:135`

# 功能名
全项目**唯一任务锁** + `*_locked` 命名纪律 + **单向锁序** + **锁内禁 I/O**。
这套纪律的存在理由：多任务下载引擎天然多线程（GUI 线程、libtorrent alert 线程、HTTP 流服务请求线程、shutdown 线程），
任务状态被并发读写；历史上出过真实缺陷（R-1 裸写 `_resolving`、R-10 锁序边）。

# 生效条件
- 任何触碰 `torrents` / `tasks` / 当前别名组 / `TaskRecord` 字段的代码
- 任何在锁段内可能调用的函数（尤其是 `scheduler.*`、`handle.status()`、落盘）
- 任何新增线程或回调（alert 循环、流服务 handler、探测线程）

# 子功能
1. **单锁归属**：`TaskRegistry` 持全项目唯一任务锁 `self.lock = threading.Lock()`（`core/registry.py:120`，**不可重入**）。
   `SessionManager._lock` 只是它的 property 代理（`core/fetcher.py:227-229`）；taskops/resolver/preview/session 一律借用这一把，**不再各自新增任务级锁**。
2. **`*_locked` 命名纪律**：「一次调用一个锁段」——公开方法**自持锁**；名字以 `_locked` 结尾的版本要求调用方**已持锁**（复合临界区）。
   两者**绝不互相嵌套调用**：不可重入锁嵌套即自死锁，这个失败模式反过来就是纪律的强制执行机制。
3. **锁序单向**：`reg.lock` → `scheduler._lock` → `PieceView._lock`。
   - `scheduler` 是**锁序末端**：其锁段内绝不取 `reg.lock` / 落盘 / 任何 I/O
   - `PreviewCore._views_lock`、`PieceView._lock` 都是**叶子锁**：持有时绝不调用会取其他锁的方法
   - 历史锁序边 R-10（持 `reg.lock` 调 `scheduler.stop()`）已修：`taskops.remove_task` 锁内记 `stop_sched` 标志、出锁再停（`core/taskops.py:434-444` 记 / `:473-476` 停；`set_focus` `:541-550` 同款）
4. **锁内禁 I/O**：任务锁段内禁止落盘 / fsync / `remove_torrent` 等阻塞调用。
   - `tasks()` 锁内只做字典**浅拷贝**，`handle.status()` 等 libtorrent 绑定调用**出锁派生**（R-3，`core/taskops.py:555`）
   - `scheduler` 锁内的 libtorrent 调用是**登记在案的例外**：前提是「只做非阻塞状态变更 + 私有短锁 + 热路径非阻塞取锁跳过本拍」
   - 私有锁同样受约束：`metacache._PRUNE_LOCK` 的 `_count_entries`（scandir I/O）已改为**先锁外扫描、再回锁只写结果**（`core/metacache.py:456-466`）
5. **跨线程回调走 Qt Signal**：core 层**不 import Qt**；后台线程（alert 循环、流服务请求线程、inbound 探测线程）的回调经
   `ui/main_window.py:60` 的 `_Bridge`（QObject+Signal）与 `ui/inbound_host.py:21` 的 `_InboundBridge` marshal 回 UI 线程。
6. **调度器锁的 `@_exclusive` 装饰**：`core/scheduler.py:141` `_exclusive(blocking=True)` 统一「取锁→执行→放锁」；
   `:135` `_LOCK_TAKING` 是「会取锁的七个入口」名单，供静态检查与不变式约束使用。
   关键不变式：**`begin` / `seek_to_byte` 必须在调 `self.tick()` 之前放锁**，否则 tick 的非阻塞取锁必然失败、首窗预约静默丢失。

# 执行
写一个触碰任务状态的方法，标准形态：
```python
# 公开方法：自持锁
def do_thing(self, ...):
    with self.reg.lock:
        self._do_thing_locked(...)

# 内部版本：要求调用方已持锁
def _do_thing_locked(self, ...):
    ...

# 复合临界区：一次取锁，中间只调 *_locked
def composite(self, ...):
    with self.reg.lock:
        self._a_locked()
        flag = compute()          # 锁内只算，不做 I/O
    if flag:
        self.scheduler.stop()     # 出锁再做阻塞/跨对象调用
```
**死锁症状识别**：测试**超时且无输出**（不是断言失败）——第一嫌疑是持锁调了自持锁的公开方法。

# 验证方式
```bash
# 并发专项（AST 静态检查 + 锁探针 + 确定性反例）
.venv/Scripts/python.exe tests/concurrency_test.py
# 注册表锁归属（R-1 锁探针：try-acquire + property spy + 4 线程×500 轮）
.venv/Scripts/python.exe tests/registry_test.py
# 任务 CRUD 出锁派生（R-3 探针）
.venv/Scripts/python.exe tests/taskops_test.py
```
判据：退出码 0。`concurrency_test.py §F` 静态扫描 `@_exclusive` 与显式 `with self._lock` 两种形态；
`§E` 用同型 AST 断言钉住「敏感名单 `_count_entries` × 锁名 `_PRUNE_LOCK`」防再犯。

# 不适用条件
- **读探针刻意不加锁**（`tail_ready` / `buffer_progress` 等）：最坏返回一次陈旧值，下一拍（700ms）修正。
  这是有意取舍——接受展示层短暂陈旧，换取 HTTP 高频轮询不卷进锁车队。不要「顺手加锁」。
- **不要改用 `RLock`**：可重入会掩盖「持锁期间做了什么」，锁边界会越来越模糊。ADR-0001 明确拒绝。
- **锁序末端的例外不是扩展点**：scheduler 锁内允许非阻塞 libtorrent 状态变更，一旦引入阻塞调用该例外即失效。

## 复用速查
- 加锁前：确认是不是该用 `reg.lock`（唯一任务锁），还是对象私有短锁
- 跨对象停调度：锁内记标志、出锁再调（照 `taskops.remove_task` 抄）
- 要读句柄状态：出锁派生（照 `tasks()` 抄）
- 纪律全文：`docs/adr/0001-锁纪律与单锁归属.md`；并发模型：`docs/ARCHITECTURE.md:215-251`

## 陷阱
- **`threading.Lock` 不可重入**：`public()` 内调 `_locked()`、或 `_locked()` 内调 `public()` 都会自死锁。
- **`reg.torrents` 改动必须走 `*_locked` 族**：`_dir_index` 依赖 `struct_version`，裸改会让目录索引静默失效。
- **持锁落盘**是最常见的隐性违规：日志、`json.dump`、`os.replace`、`fsync` 都算 I/O。
- **出锁再停调度**有短暂不一致窗口（stop 之前一次 tick 可能读到新焦点句柄），已论证无害（轮询按焦点容错）；不要为了「消除窗口」把 stop 挪回锁内。
- 改锁相关行为前**先跑 `concurrency_test`**，它是唯一能抓住 AST 级违规的套件。
