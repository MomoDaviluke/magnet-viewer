# 10 缓存治理（目录守卫 / 配额 / 模式）

> 知识单元 ID: `magnet-viewer-10-cache-governance` ｜ 层: knowledge ｜ 证据: `core/cache_guard.py:22-130`、`core/cache_quota.py:34-198`、`core/cache_mode.py:1-10`、`core/fetcher.py:612-672`、`core/taskops.py:243-300`、`ui/main_window.py:101-111`

## 功能名

受管缓存目录的三道治理：**目录守卫**（只清自己的目录）、**配额 LRU**（超限淘汰最旧非活跃预览）、**预览缓存模式**（`convert` 关预览自动转正 / `hold` 关预览冻结暂停）。

核心红线：**永不删用户目录；清理永不删 `CLEANUP_KEEP` 保留名单**。

## 生效条件

- 用户设置/更换缓存目录（`core/cache_guard.ensure_cache_dir`）
- 预览缓存超过 `cache_limit_mb`（下次切换预览文件时生效）
- 程序退出（`clear_cache_on_exit`）或点「立即清理缓存」
- **关闭预览**时读 `preview_cache_mode` 决定 convert/hold 分支

## 子功能

### 1. 受管标记与目录守卫（`core/cache_guard.py`）

- `CACHE_MARKER = ".magnet_viewer_cache"`（`:22`）：只有带此标记文件的目录才被认定为受管缓存，才允许清理。
- `ensure_cache_dir(path)`（`:62`）：先 `is_risky_dir` 拒高风险目录（`ValueError`），再 `makedirs` + 写标记。标记写失败（只读介质）**不阻断使用**——清理守卫会因缺标记拒绝清理，属安全降级。
- `is_risky_dir(path)`（`:53`）：盘符根（`C:\`、`D:/`）+ 用户主目录及常见数据目录（`~/`、`~/Downloads` 等，`:35-50` `_user_data_dirs`）。
- `guard_ok_for_cleanup(path, require_marker=True)`（`:80`）：非高风险 **且**（默认）含标记 → 才允许清理。
- `clear_cache_contents(cache_dir, keep=None, keep_dirs=())`（`:88`）：**唯一清理入口**。逐个顶层条目判断，命中 `CLEANUP_KEEP` 或 `keep_dirs`（活任务目录）即跳过；父目录含受保子目录时转**部分清理**（只删无保兄弟）。
- `sweep_tmp_files(cache_dir, older_than=60.0)`（`:225`）：清临时残留文件。

**`CLEANUP_KEEP`（`:28-31，6 项，不可删）**：

```python
{"downloads", ".tasks.json", ".resume", CACHE_MARKER, ".meta", ".dht_state"}
```

理由（源码注释原文）：下载数据 + 任务持久化 + 受管标记 + `.meta`（info 段，删掉等于下次重新走一遍 DHT 往返）+ `.dht_state`——后两者是「可重建但重建很贵」的加速数据。

### 2. 配额 LRU（`core/cache_quota.py`）

- `dir_size_bytes(path)`（`:34`）：**递归累加每个文件的 `st_size`**（含子目录；统计失败按 0）。这是**配额判定**口径。
- `downloaded_bytes(file_progress)`（`:49`）：`handle.file_progress()` 汇总的**已下载字节**。这是**状态栏显示**口径。
  **两者口径不同、不可互换**（源码注释明写）：稀疏预分配后目录逻辑大小 ≈ 文件全长，4.1GB 种子刚下 59MB 就显示「缓存 4.1GB」——所以显示改用已下载字节，而配额必须用 `dir_size_bytes`（保守，管真实磁盘占用）。
- `scan_preview_dirs(preview_root)`（`:93`）：列出 `.preview` 下每个任务目录 `[(绝对路径, 大小, 最近活跃时间)]`，散落杂项文件不清理。
- `enforce_preview_limit(preview_root, limit_mb, keep_dirs=None, warn=None) -> (total, freed)`（`:131`）：
  - `limit_mb <= 0` = 不限制，只统计不删
  - 按 `(最近活跃时间, 路径)` 升序淘汰**最旧**；`keep_dirs` 命中的整目录跳过
  - `keep_dirs` 支持**集合或零参回调**（阶段 C C2）：回调形态下入口取一次快照、**每个候选 rmtree 前再取一次复核**，堵「取名单→扫描→删除」窗口内新登记目录被陈旧快照误删的竞态；回调抛异常 = 名单故障 → **本轮保守不删**
  - `keep_dirs=None`（名单取用失败）→ 跳过本轮删除
- 入口：`SessionManager.enforce_preview_limit()` 薄委托（`core/fetcher.py:432-438`）。

### 3. 缓存模式（`core/cache_mode.py` + `SessionManager.stop_preview`）

`PREVIEW_CACHE_CONVERT = "convert"`（默认）/ `PREVIEW_CACHE_HOLD = "hold"`，`PREVIEW_CACHE_MODES` 为两常量元组（`core/cache_mode.py:8-10`）。值域即校验，**不新增校验逻辑**。

| 模式 | 关闭预览时发生什么 | 落盘目录 |
|---|---|---|
| **`convert`（默认，迅雷式）** | 预览记录**自动转正为下载任务**：`stop_preview(release_only=True)` 只清 deadline/锚点（**不 pause、不清优先级**）→ `_convert_to_download` → `persist_tasks` + `activate_download(preserve_files=True)` + `request_resume`。引擎继续按 `begin()` 置下的 file-priority 4 全量缓存。 | **桌面仍是 `.preview/<ih>/`**（沿用已落盘分块，**零重下**），天然进入 `protected_dirs()` 保护名单 |
| **`hold`** | 基线行为，与迁移前**逐字一致**：`self._preview.stop_preview()`（清优先级 + pause + 撤 `auto_managed`）——即**冻结暂停**。 | `.preview/<ih>/` 不变 |

⚠ **跨端差异（实测，务必注意）**：**安卓的转正确实会搬目录** —— `android/app/src/main/java/com/bitseed/magnetviewer/data/TaskOps.kt:67-118` 的 `planPromote()` / `promoteDirFor()` 把 `.preview/<ih>` 转成 `<cache>/downloads/<ih>`，由 `TorrentHandle.moveStorage` 执行（`:17` 注释原文「转成 `<cache>/downloads/<ih>`，因为 `.preview/` …」），并配套 `EmptyDirCleanup` 清理搬空后的源目录（`:165-218`）。
**桌面不搬**（全仓 `core/`+`ui/` 无 `shutil.move`/`os.rename`，`core/taskops.py:247-250` docstring 原文「沿用既有句柄与落盘目录（`.preview/<ih>`）」）。
→ 判断「转正后文件在哪」必须**先分端**：桌面仍在 `.preview/<ih>/`，安卓在 `downloads/<ih>/`。

⚠ **校正（2026-10-20）**：旧版本章把两档写反了（说 convert 迁到 `downloads/<ih>/`、hold 留在缓存作为正式下载），且臆造了 `cache_mode.promote_path` / `cache_quota.usage` / `cache_quota.evict` / `cache_guard.is_managed` / `cache_guard.safe_clear` 等**不存在的函数名**。真值见上表与源码 `core/fetcher.py:612-672` 的 docstring（原文「转正后目录仍是 `.preview/<ih>`…零重下」）。

## 执行

```
清理预览缓存（手动 / 退出）:
  guard_ok_for_cleanup(cache_dir)          # 高风险 or 无标记 → 拒绝
  clear_cache_contents(cache_dir, keep_dirs=session.protected_dirs())
    逐顶层条目：命中 CLEANUP_KEEP / keep_dirs → 跳过
    父目录含受保子目录 → 部分清理（只删无保兄弟）

配额执行（切换预览文件时）:
  enforce_preview_limit(preview_root, cache_limit_mb, keep_dirs=<回取最新名单>)
    limit<=0 → 只统计
    按 (last_active, path) 升序 → 逐个 rmtree 到 total-freed <= limit
    每个候选删前重取名单（回调形态）；名单故障 → 本轮中止

关闭预览:
  mode = preview_cache_mode（读取失败按默认 convert）
  mode == convert:
    锁内快照 (rec, ih, 预览文件路径) → 出锁 _preview.stop_preview(release_only=True)
    → 锁内 TOCTOU 复核 rec.download → _convert_to_download(selected=[预览文件])
    → 出锁 persist_tasks / activate_download(preserve_files=True) / request_resume
    （已是下载任务 / 元数据未就绪 / 无预览 → 仅 release，不重复转正）
  mode == hold:
    _preview.stop_preview()   # 基线：清优先级 + pause + 撤 auto_managed
```

关键符号：`CACHE_MARKER` `:22`、`CLEANUP_KEEP` `:28`、`is_risky_dir` `:53`、`ensure_cache_dir` `:62`、`guard_ok_for_cleanup` `:80`、`clear_cache_contents` `:88`、`sweep_tmp_files` `:225`｜`dir_size_bytes` `:34`、`downloaded_bytes` `:49`、`scan_preview_dirs` `:93`、`enforce_preview_limit` `:131`。

## 验证方式

```bash
# 缓存治理：守卫 / 保留名单 / 部分清理 / TOCTOU 复核
.venv/Scripts/python.exe tests/concurrency_test.py      # 含原子写/落盘/关窗不在锁内落盘
# 转正/续传真链路（真 libtorrent）：convert 零重下、hold 冻结
.venv/Scripts/python.exe tests/cache_mode_e2e_test.py
# 缓存与重启恢复（.meta 命中、fastresume 含 info 段、配额不误删）
.venv/Scripts/python.exe tests/perf_cache_test.py
# 关窗清理路径（closeEvent 顺序 + keep 快照在 shutdown 之前抓）
.venv/Scripts/python.exe tests/close_lag_test.py
```

判据：`cache_mode_e2e_test` 断言 convert 转正后**已下载字节不回退、不重新校验**；`perf_cache_test` 断言 `.meta` 命中与重启不全体重拉；
`close_lag_test` 断言清理拿到的 keep 快照**含活任务目录**（证明快照取自 shutdown 之前）。

> ⚠ 本章旧版引用的 `tests/cache_quota_test.py` **不存在**（已核验），配额逻辑由上述四套覆盖。

## 不适用条件

- **无标记目录一律不删**——即使它看起来就是缓存目录。这是不可协商的安全红线（历史 P0-1：设置对话框曾绕开保留名单二次清空整个目录）。
- **活跃任务目录永不淘汰**：正在下载/预览的目录被删 → 句柄写入失败、`rmtree` 后「引擎假完成：磁盘空、零错误日志、不重下」。
- **`.meta`/`.dht_state` 不参与 LRU**：体积小、重建成本高。
- **配额判定口径 ≠ 显示口径**：`dir_size_bytes`（磁盘）vs `downloaded_bytes`（进度），不互换。
- **安卓端独立实现**（`data/CacheStore.kt` 等），语义对齐但代码不共享；桌面改动不自动生效于安卓。

## 复用速查

- 「缓存怎么不清理」→ 查：目录有 `.magnet_viewer_cache` 标记吗？是盘根/用户目录吗？候选是否全是活跃任务？
- 「我的文件被删了」→ 第一嫌疑是误判受管：`guard_ok_for_cleanup` + `CLEANUP_KEEP` 是唯一防线。
- 「转正要重下吗」→ 不。convert 沿用 `.preview/<ih>/` 已落盘分块，零重下。
- 「大文件转正慢/想省空间」→ `hold` 是冻结暂停（不继续下），convert 才继续全量缓存。
- 清理逻辑改动前必跑 `cache_mode_e2e_test` + `close_lag_test`。

## 陷阱

- **稀疏预分配陷阱**：`st_size` 是逻辑大小，预分配后目录逻辑大小 ≈ 文件全长。**配额必须用 `dir_size_bytes`**（源码就是这么定的），但**显示必须用 `downloaded_bytes`**——把两者互换会立刻产生「刚开种就超配额被删」或「状态栏显示缓存 4.1GB」。
- **`CLEANUP_KEEP` 漏项**：新增持久化文件（如未来加 `.xxx`）必须同步进保留名单，否则退出清理会删掉它。
- **`rmtree` 用户目录不可逆**：`cache_guard` 的标记校验是唯一防线，不要为「方便」绕过它做 ad-hoc 删除。
- **TOCTOU 窗口真实存在**：`keep_dirs` 用**回调**而非集合，就是为了在每次 rmtree 前复核——删的快照里没有的新任务目录是最难查的「数据凭空消失」。
- **`closeEvent` 里 keep 快照必须在 `session.shutdown()` 之前抓**：shutdown 之后名单为空，清理就会删掉活任务目录（`close_lag_test` 专门断言这一点）。
- **convert 模式不是「搬到 downloads/」**：路径不变，只是记录 `download=True` + 优先级恢复 + 写 fastresume。别在代码里做目录搬迁。
