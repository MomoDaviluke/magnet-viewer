# magnet-viewer 知识库 · 总索引

> **用途**：本目录是 magnet-viewer 项目的**可复用知识库（KB）**。任何后续会话在理解、修改、排障本项目时，
> 从本文件进入，按「任务 → 章节」跳转，再按章节的 `file:line` 证据直达源码。
>
> **生成方式**：对当前仓库（`main` @ 52e9038，v1.1.1）做取证式阅读后固化，非文档摘抄。
> 每章含 CCG 六要素（功能名/生效条件/子功能/执行/验证方式/不适用条件）+「复用速查」+「陷阱」。
>
> **同步义务**：`core/` 模块增删、分层变化、契约冻结项改动、安卓不可做项变化时，必须回改对应章节；
> 与源码冲突时**以源码为准**并回改本章节（与 `docs/ARCHITECTURE.md` 同一维护纪律）。

---

## 一、任务 → 章节速查表

| 我要做的事 | 先读 |
|---|---|
| 第一次接触本项目，搞清它是什么、双端怎么分工 | [01 系统总览](01-system-overview.md) |
| 新增/移动 `core/` 模块，判断能不能 import | [02 桌面分层契约](02-desktop-core-layering.md) |
| 加锁、改并发路径、怀疑死锁 | [03 并发与锁纪律](03-concurrency-locking.md) |
| 播放卡顿 / 缓冲不动 / 大块种子不出画面 / 拖动跳转 | [04 边下边播调度](04-playback-scheduling.md) |
| 流服务 416/503、播放器打不开、moov not found | [05 本地流服务](05-stream-server.md) |
| 磁力链解析慢、元数据重复拉、混合 v2 报错 | [06 元数据缓存与解析](06-metadata-cache.md) |
| 重启丢任务 / 续传重下 / fastresume 坏 | [07 持久化与恢复](07-persistence-resume.md) |
| 会话参数、代理、限速、端口映射、DHT | [08 会话与配置](08-session-config.md) |
| 任务增删改查、转正、优先级、暂停恢复 | [09 任务生命周期](09-task-lifecycle.md) |
| 「清理缓存」误删数据、配额清理、保留名单 | [10 缓存治理](10-cache-governance.md) |
| 该不该吞异常、日志怎么写、错误怎么分类 | [11 错误与日志策略](11-errors-logging.md) |
| 改界面颜色/间距/控件样式 | [12 UI 主题系统](12-ui-theme.md) |
| 跨线程回调、关窗卡死、停机守卫 | [13 UI 线程模型与关窗](13-ui-threading-shutdown.md) |
| 播放器交互、缓冲着色、画廊图片不显示 | [14 播放器与画廊](14-ui-player-gallery.md) |
| 设置项保存了不生效 | [15 设置项与生效时机](15-ui-settings-effects.md) |
| 改安卓端 / 判断某能力能不能移植 | [16 安卓端移植](16-android-port.md) |
| 改跨端行为、动 PieceMap 语义、跑 parity | [17 跨端契约与 parity](17-parity-contract.md) |
| 打包 exe/APK、跑回归、发版、CI 红了 | [18 构建测试发布](18-build-test-release.md) |
| 下载慢 / 吞吐上不去 / 超时链倒挂 | [19 性能与超时诊断](19-perf-timeout-diagnosis.md) |
| 遇到「明明改了却没生效」「字节数一样」类怪事 | [20 坑位档案](20-pitfalls.md) |
| 照着命令直接干活 | [21 操作手册（Runbook）](21-runbooks.md) |
| 术语看不懂（ih/转正/尾窗/入口块…） | [22 术语表](22-glossary.md) |
| 查某个配置项的默认值/生效时机/安卓有没有 | [23 配置项注册表](23-config-registry.md) |
| 定位「安卓侧某逻辑在哪个文件」 | [24 安卓实现索引](24-android-index.md) |
| 判断某个改法能不能做（架构约束） | [25 架构决策记录速查](25-adr-cheatsheet.md) |
| 判断「这个 bug 是已知已修/已知未修/全新」 | [26 已知缺陷与修复史](26-defect-history.md) |

---

## 一·补、2026-10-20 校正与扩充记录

本轮对该 KB 做了**取证式复核**（三名独立核稿 + 主控回源码仲裁），修正 6 类事实错误并新增 4 章：

**已修正的错误**

| 章节 | 原错误 | 真值 |
|---|---|---|
| 08 | 类名 `ConfigStore` | `AppConfig`（`core/config.py:146`） |
| 08 | 配置键 `cache_quota_bytes` / `cache_keep_preview` / `cache_mode` | 不存在；真名 `cache_limit_mb` / `cache_keep_preview` 无 / `preview_cache_mode` |
| 08 | 默认目录 `<Downloads>/magnet-viewer` | `%TEMP%/magnet_viewer_cache`（`ui/main_window.py:103`） |
| 08 | 方法 `apply_settings()` 全量重载 | 只有三个：`apply_proxy` / `apply_rate_limit` / `apply_port_mapping` |
| 08 | 链接 `22-android-porting.md` | 应为 `16-android-port.md` |
| 09 | 转正时 `save_path` 迁到 `downloads/<ih>/` | **不搬目录**，仍 `.preview/<ih>/`（全仓无 `shutil.move`/`os.rename`） |
| 09 | 证据行标称 states.py 到第 80 行 | 文件共 **56 行**（`core/states.py:1-56`） |
| 10 | convert/hold 语义写反 | convert=转正继续缓存（不搬目录）/ hold=冻结暂停 |
| 10 | 函数 `is_managed`/`safe_clear`/`usage`/`evict`/`promote_path` | 不存在；真名 `guard_ok_for_cleanup`/`clear_cache_contents`/`dir_size_bytes`/`enforce_preview_limit` |
| 10/11/08 | 测试 `cache_quota_test.py`/`run_all.py`/`proxy_ab_test.py`/`config_test.py` | **均不存在** |
| 11 | `get_logger(__name__)` | 不存在；`core/logutil.py` 全是模块级函数 |
| 02 | `fetcher.py` 有 2 个类 | **1 个顶层类** `SessionManager`（`:77`） |
| 11 | 宽泛捕获「27 处」未分口径 | core/ 27（含 1 处 `BaseException`）；core+ui 共 52 |

**新增章节**：23 配置项注册表（20 键总表 + 安卓 14 键对照）｜ 24 安卓实现索引（59 个 `.kt` 逐类）｜ 25 ADR 速查（7 篇决策/代价/推翻条件）｜ 26 已知缺陷与修复史（P0-P3 + R-编号 + 未修项）。

**权威性声明**：以上修正均为**回源码实测**结论。三名核稿员中有一名的结论（「convert 会迁移到 downloads/」）被主控以
「全仓 grep 无 `shutil.move`/`os.rename`」+ `core/taskops.py:247-250` docstring 原文**证伪并驳回**——本 KB 一切结论以源码为准。


---

## 二、章节地图

### A. 架构与约束（读代码前必看）
- **01 系统总览** — 项目定位、双端技术栈、端到端数据流、关键目录
- **02 桌面分层契约** — core/ 六层划分、依赖方向、UI import 白名单、两处登记在案的偏差
- **03 并发与锁纪律** — 单锁归属、`*_locked` 纪律、锁序、锁内禁 I/O、锁序末端

### B. 桌面端核心机制
- **04 边下边播调度** — 字节预算窗口、递增 deadline、尾窗/入口块、开播门控、点播与跳转
- **05 本地流服务** — Range 语义、渐进服务、503+Retry-After、X-Why/X-Ready-Bytes、并发限流
- **06 元数据缓存与解析** — `.meta/<ih>.torrent`、alias_keys、params_from_ti、解析编排与 gen 换代
- **07 持久化与恢复** — `.tasks.json` 原子写、fastresume 含 info 段、启动恢复、退出 drain
- **08 会话与配置** — `build_session_settings` 覆盖顺序、端口回退、代理/限速热更新、alert 循环、看门狗
- **09 任务生命周期** — 状态机、CRUD、转正、优先级、移除守卫、`tasks()` 出锁派生
- **10 缓存治理** — 配额 LRU、保留名单、危险目录拒绝、convert/hold 两档
- **11 错误与日志策略** — 异常层级、宽泛捕获 27 处的分布与保留理由、`logutil` 绝不抛

### C. 桌面端 UI
- **12 UI 主题系统** — 单一色值来源、17+4 键、间距/字号/圆角 token、热切换纪律、theme_check 四条硬规则
- **13 UI 线程模型与关窗** — `_Bridge` 跨线程、22 个停机守卫入口、关窗异步化+遮罩+10s 硬超时
- **14 播放器与画廊** — seek 防抖、拖动预取、缓冲分段着色、画廊按需下载
- **15 设置项与生效时机** — QSettings 键、四类生效时机、凭据字段加密

### D. 安卓端与跨端
- **16 安卓端移植** — 分层与双端对应表、libtorrent4j 能力边界、三件移植件、发布链
- **17 跨端契约与 parity** — contract_spec 六大流程、15 组/165 条夹具、冻结语义、改前先改夹具

### E. 工程与运维
- **18 构建测试发布** — 27 套回归、contract_check 208 项、打包瘦身、安卓构建、CI、发版链
- **19 性能与超时诊断** — 取证方法论、超时链铁律、千兆吞吐已修项
- **20 坑位档案** — libtorrent 硬事实、字节陷阱、断言铁律、锁坑、清理坑、历史 P0 十例
- **21 操作手册** — 可直接复制的命令序列（开发/回归/打包/发版/诊断）
- **22 术语表** — ih、转正、尾窗、入口块、upload_mode、gate 等 56 条受控词（每条带 `file:line` 出处）

---

## 三、不可违背的硬约束（先记这 12 条）

1. **单锁归属**：全项目唯一任务锁 = `TaskRegistry.lock`（`core/registry.py:120`，不可重入）。不要新增任务级锁。
2. **锁序单向**：`reg.lock` → `scheduler._lock` → `PieceView._lock`；scheduler 是锁序末端，锁段内绝不取 `reg.lock`/落盘。
3. **`*_locked` 纪律**：公开方法自持锁；`_locked` 版要求调用方已持锁；两者绝不互相嵌套（会自死锁）。
4. **UI 只准 import 四类**：`core.models` / `core.config` / `core.fetcher`（facade）/ `core.logutil`。
5. **流服务只暴露已下载分块**：未就绪一律走点播+等待或 503/416，**绝不**把稀疏零数据喂给播放器（历史 P0 根源）。
6. **色值只在 `ui/theme.py`**：其他 `ui/*.py` 出现 hex 或调 `setStyleSheet` → `theme_check` 红。
7. **自绘控件绘制时读模块属性**（`import ui.theme as theme; theme.SLIDER_SEGMENT`），不得 `from ... import X` 固化快照。
8. **改契约面必同步**：改 `PreviewScheduler` 等公开签名 → 同步 `tests/contract_check.py` 基线表 + `contract_snapshot.md`。
9. **改 PieceMap 换算语义前先改 parity 夹具**（`android/app/src/test/resources/parity/parity.json` 冻结）。
10. **异常策略**：业务分支必须收窄；基础设施兜底可宽泛但**必须** `log_exception` 且注释说明；禁止 `except Exception: pass`。
11. **验证铁律**：改行为前先跑既有测试；`Edit` 后必须回读校验；批量 `git add` 后 `git status` 确认零残留。
12. **用 `.venv/Scripts/python.exe`** 跑一切 Python 测试（managed Python 缺 libtorrent 会假失败）。

---

## 四、记忆层对应关系

本 KB 同时以**记忆节点**形式入库（灵枢 `cg`），共 **23 个节点**：

| 层 | 数量 | 内容 |
|---|---|---|
| `anchor` | 1 | 根索引节点 `magnet-viewer 项目知识库（KB）根索引`（`mem_1792489663864_5ed779`，importance 0.95）—— 章节清单 + 检索方式 + 权威层级 + 同步义务 |
| `knowledge` | 22 | 每章一个节点，正文 = 章节摘要 + 关键常量与 `file:line` + `完整章节：docs/kb/NN-xxx.md` 指针；`tags` 含 `magnet-viewer`/`kb`/主题词；importance 0.8–0.95 |

检索方式：

```
cg(op="read",  query="magnet-viewer <关键词>", layer="knowledge")   # 关键词召回
cg(op="route", intent="<任务描述>")                                 # 意图路由
grep -rn "<关键词>" docs/kb/                                        # 直接翻仓库文件
```

**权威层级（冲突时按此顺序）**：源码 > `docs/contract_spec.md` / `contract_snapshot.md` >
`docs/kb` 章节 > 记忆节点摘要 > `.workbuddy/memory/` 历史笔记。

**同步义务**：`core/` 模块增删、分层变化、契约冻结项改动、常量取值变化 → 必须回改对应章节 **并重写对应记忆节点**
（记忆节点与章节是一一对应的，只改一边会造成「记忆说 A、章节说 B」）。

> 记忆节点是**索引与结论层**；逐行代码细节以本目录章节 + 源码为准。
