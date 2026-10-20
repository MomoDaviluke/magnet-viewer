# 09 任务生命周期与预览转正

> 知识单元 ID: `magnet-viewer-09-task-lifecycle` ｜ 层: knowledge ｜ 证据: `core/states.py:1-56`、`core/taskops.py:1-120,243-300,380-570`、`core/preview.py:1-320`、`core/registry.py`

# 功能名
任务状态机 + 任务 CRUD + 预览→下载的「转正」路径。
定义 `TaskRecord` 全字段语义、状态迁移合法边、以及「预览过的文件如何变成正式下载任务」而不重复下载。

# 生效条件
- 用户添加磁力链/种子（新建任务）
- 预览后点「下载」（转正）
- 暂停/恢复/停止/删除/聚焦切换
- 状态栏/列表刷新

# 子功能
1. **状态常量叶子模块**：`core/states.py` **不 import core 内任何东西**——存在意义就是斩断 `fetcher→persist→fetcher` 循环导入（`:1-13` 注释）。
   状态集合含：解析中（META_FETCH）、就绪（READY）、下载中（DOWNLOADING）、暂停（PAUSED）、停止（STOPPED）、完成（FINISHED）、失败（FAILED）。
2. **`TaskRecord` 单源真值**：任务全部可变状态挂在这个记录上（进度/焦点/句柄/清单/结果/失败原因/`resolve_started`）。
   `reg.torrents` 是 `info_hash → TaskRecord` 映射，改动**必须走 `*_locked` 族**（`_dir_index` 依赖 `struct_version`）。
3. **预览任务**：`PreviewCore`（`core/preview.py`）创建 `.preview/<ih>/` 任务，`upload_mode` + 仅目标文件优先级 4；
   记录预览会话（文件路径、字节偏移、流服务 URL）。同一磁力链重复预览 → 复用既有任务只切焦点。
4. **转正（promote / convert）**：预览任务转正式下载时——`_convert_to_download_locked`（`core/taskops.py:243`），
   源码 docstring 原文「沿用既有句柄与落盘目录（`.preview/<ih>`，已下载分块零额外下载），仅解除 `upload_mode` 并开始按文件优先级下载」：
   - 保留已下载分块（**不重新校验、不重下**）：靠同一 `info_hash` + 同一 `save_path` 继续用
   - **桌面 `save_path` 不变**（仍是 `.preview/<ih>/`）——⚠ 旧版本章写「迁到 `downloads/<ih>/`」是**错的**（2026-10-20 校正）：
     全仓库 `core/`+`ui/` **没有任何 `shutil.move`/`os.rename`**（已 grep 证实），桌面转换不做目录搬迁
   - 只是 `rec.download = True` + 恢复文件优先级（不再只 4）+ 解除 `upload_mode`
   - `request_resume` 让 fastresume 记住该任务（重启后不重新校验）
   - ⚠ **安卓不同**：安卓转正**会搬目录**（`TaskOps.kt:67-118 planPromote` + `TorrentHandle.moveStorage` → `downloads/<ih>`，并清理空源目录）。
     两端语义相同（沿用分块零重下）但**落盘位置不同**——判断「转正后文件在哪」必须先分端。
5. **CRUD 与锁**：`TaskOps`（`core/taskops.py`）——`add`/`remove_task`/`set_focus`/`pause`/`resume`/`stop`。
   出锁再停调度是锁纪律的既定模式（见 [03](03-concurrency-locking.md)）：锁内记 `stop_sched` 标志、出锁调 `scheduler.stop()`。
6. **目录隔离**：`downloads/<ih>/`（`add_task` 新建下载任务的落盘根，`core/taskops.py:147 task_dir`）与 `.preview/<ih>/`（预览任务的落盘根）两套目录。
   **但转正不会把预览目录搬到 `downloads/`**——convert 后任务仍住在 `.preview/<ih>/`（见上条）。两者隔离的意义是「新建下载」与「先预览看看」不互相覆盖。
7. **失败态**：`rec.error` 记录归因文案；失败任务保留在列表中可重试，不静默消失。

# 执行
```
状态迁移（合法边）:
  (新建) → META_FETCH        磁力链解析中
  META_FETCH → READY         元数据到达（review 任务）
  META_FETCH → DOWNLOADING   元数据到达（下载任务）
  META_FETCH → FAILED        90s 无元数据 / 解析失败
  READY → DOWNLOADING        开始下载
  DOWNLOADING ⇄ PAUSED       暂停/恢复
  DOWNLOADING → STOPPED      用户停止
  DOWNLOADING → FINISHED     全部完成
  PAUSED/STOPPED → DOWNLOADING  恢复（需 handle 仍有效）
  任意 → FAILED              不可恢复错误

转正（_convert_to_download_locked, core/taskops.py:243）:
  确认 rec.result 已就绪（元数据在）
  rec.download = True；rec.save_path 不变（仍 .preview/<ih>，不搬目录）
  所有文件 priority 恢复默认；clear upload_mode
  task_from_result(..., selected=selected_files) 写清单
  request_resume(rec)          # 带 info 段的 fastresume
  状态 → DOWNLOADING → activate_download(preserve_files=True)
```
关键方法：`TaskOps.add`、`remove_task`（`:434-476`）、`set_focus`（`:541-550`）、`tasks()`（`:555` 出锁派生）、
`PreviewCore.start_preview` / `demand_for_path`（`:246-253`）。

# 验证方式
```bash
# 任务 CRUD + 锁纪律（R-1/R-3 探针）
.venv/Scripts/python.exe tests/taskops_test.py
# 预览→转正→续传 全链路（真缓存目录）
.venv/Scripts/python.exe tests/cache_mode_e2e_test.py
# 注册表锁归属
.venv/Scripts/python.exe tests/registry_test.py
# 端到端下载管理（暂停/恢复/续传增量）
.venv/Scripts/python.exe tests/download_mgr_test.py
```
判据：`cache_mode_e2e_test` 断言转正后**已下载字节不回退**、不重新校验；`download_mgr_test` 断言恢复后进度续增。

# 不适用条件
- **不要给预览任务单独一套状态机**：预览与下载共用 `TaskRecord` + 状态常量，只靠 `upload_mode`/优先级/`save_path` 区分。
- **转正不允许重下**：任何「先删再建」的实现都是缺陷。
- 状态常量不要放回 `fetcher.py`——循环导入会立刻复发。
- `_dir_index` 失效只影响性能（扫描退化为全量），不影响正确性；但裸改 `reg.torrents` 会静默失效，不要「反正能跑」就绕过。

## 复用速查
- 加新状态：先改 `core/states.py`（保持零 core 依赖）→ 再改迁移边 → 补 `taskops_test`
- 预览重下/重复占用磁盘：查转正是否复用 `info_hash` 与 `save_path`
- 列表不刷新：查 `struct_version` 是否递增
- 契约：`docs/contract_spec.md` 任务生命周期节；双端对应 `domain/Task.kt`

## 陷阱
- **`states.py` 一旦 import 任何 core 模块，循环导入立刻回来**——这是它唯一的存在理由。
- **`remove_task` 锁内直接停调度 = 锁序边违规**（历史 R-10）；必须锁内记标志、出锁再停。
- **`set_focus` 同款**：焦点切换时停旧调度必须出锁。
- **转正后不 `request_resume`**：重启后 fastresume 仍指旧路径 → 重新校验/重下。
- **`.preview/<ih>/` 与 `downloads/<ih>/` 混淆**：同名 `ih` 两套目录，路径搞错会读到另一份不完整文件。
