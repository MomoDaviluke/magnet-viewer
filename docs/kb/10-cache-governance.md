# 10 缓存治理（目录守卫 / 配额 / 模式）

> 知识单元 ID: `magnet-viewer-10-cache-governance` ｜ 层: knowledge ｜ 证据: `core/cache_guard.py`、`core/cache_mode.py`、`core/cache_quota.py`、`CLEANUP_KEEP` 名单

# 功能名
受管缓存目录的三道治理：**目录守卫**（只清自己的目录）、**配额**（LRU 淘汰）、**模式**（convert 转正 / hold 保留）。
核心红线：**永远不删用户目录、不删 `.meta`/`.dht_state`**。

# 生效条件
- 用户设置/更换缓存目录
- 缓存占用超过配额
- 程序退出（可选清理预览缓存）
- 转正时决定「搬走」还是「留在缓存」

# 子功能
1. **受管标记**：`CACHE_MARKER`（`magnet-viewer` 写入的标记文件）——只有带标记的目录才被认定为「受管缓存」，才允许清理。
2. **目录守卫** `core/cache_guard.py`：
   - 校验目标目录是否受管（标记存在 + 路径合法）
   - 拒绝清理用户自选目录（无标记 → 只统计不删）
   - 拒绝危险路径（盘根、`Downloads` 根、`..` 穿越）
3. **配额与 LRU** `core/cache_quota.py`：
   - 按目录占用统计（**含预分配稀疏文件的实际占用口径**，见下方陷阱）
   - 超 `cache_quota_bytes` → 按 LRU（最近访问时间）淘汰**最旧的非活跃任务目录**
   - 活跃任务（正在下载/预览）**永不淘汰**
4. **清理保留名单 `CLEANUP_KEEP`**：`.meta`（元数据缓存）、`.dht_state`（路由表）、`.tasks.json`、`.resume/`、受管标记本身。
   这些「可重建但极贵」，清理时绝不能删。
5. **模式** `core/cache_mode.py`：
   - `convert`（默认）：预览任务转正后把数据**迁到正式下载目录**
   - `hold`：预览数据**留在缓存目录**作为正式下载，避免二次搬运（大文件友好）
6. **退出清理**：`cache_keep_preview` 开关决定退出时是否删预览缓存；rmtree 本身极快（200MB ≈ 15ms），不是退出耗时主因。

# 执行
```
选缓存目录:
  用户指定 dir → 检查是否受管（有 CACHE_MARKER）
    受管   → 允许清理/配额治理
    非受管 → 仅统计与提示，禁止删除
  危险路径（盘根/用户主目录/Downloads 根）→ 直接拒绝并回退默认

配额检查（周期或退出前）:
  used = 统计受管目录实际占用
  used > quota:
    候选 = 非活跃任务目录，按 last_access 升序
    逐个 rmtree 直到 used <= quota
    跳过 CLEANUP_KEEP 内的一切条目

转正:
  cache_mode == convert → 迁到 downloads/<ih>/（保留已下载分块，不重下）
  cache_mode == hold    → 原地保留，只改任务归属与优先级
```
关键函数：`cache_guard.is_managed` / `safe_clear`、`cache_quota.usage` / `evict`、`cache_mode.promote_path`。

# 验证方式
```bash
# 缓存治理专项：守卫/配额/LRU/保留名单/模式
.venv/Scripts/python.exe tests/cache_quota_test.py
.venv/Scripts/python.exe tests/cache_mode_e2e_test.py
# 缓存与重启恢复（.meta 不被清）
.venv/Scripts/python.exe tests/perf_cache_test.py
```
判据：`cache_quota_test` 断言非受管目录在超配额时**零删除**；`cache_mode_e2e_test` 断言 convert/hold 两种模式下已下载字节不回退。

# 不适用条件
- **无标记目录一律不删**——即使它看起来像缓存目录。这是不可协商的安全红线。
- **活跃任务目录永不淘汰**：正在下载/预览的目录被删会导致句柄写入失败与数据损坏。
- `.meta`/`.dht_state` 在保留名单里，**不参与 LRU 淘汰**：它们体积小、重建成本高（要重新走 DHT 往返）。
- 配额判定按**目录实际占用**，状态栏「缓存」按**已下载字节**——两套口径不同，不互换（见 [04](04-playback-scheduling.md) 陷阱）。

## 复用速查
- 「缓存怎么不清理」：查目录是否受管（有标记）、配额是否设置、候选是否全是活跃任务
- 「我的文件被删了」：查是否被误判受管——`cache_guard` 是第一嫌疑
- 大文件转正慢：改用 `cache_mode=hold` 免搬运
- 清理逻辑改动前必跑 `cache_quota_test`（含非受管目录零删除断言）

## 陷阱
- **稀疏文件预分配**：libtorrent 会预分配文件尺寸，`os.stat().st_size` 报的是逻辑大小（可能 4.1GB），
  而实际占用是已下载分块。配额统计若用 `st_size` 会立刻误判超配额并疯狂淘汰。必须用实际占用口径。
- **`CLEANUP_KEEP` 漏项**：新增持久化文件（如未来加 `.xxx`）必须同步进保留名单，否则退出清理会删掉它。
- **rmtree 用户目录**是不可逆灾难：`cache_guard` 的标记校验是唯一防线，不要为了「方便」绕过它做 ad-hoc 删除。
- 安卓端缓存治理有独立实现（`data/CacheStore.kt` 等），语义对齐但代码不共享；不要假设桌面改动自动生效。
