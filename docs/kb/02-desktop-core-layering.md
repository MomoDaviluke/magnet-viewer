# 02 桌面分层契约（core/ 六层）

> 知识单元 ID: `magnet-viewer-02-layering` ｜ 层: knowledge ｜ 证据: `docs/ARCHITECTURE.md:93-211`、`core/interfaces.py`、各 `core/*.py` 文件头

# 功能名
`core/` 保持**扁平文件结构**（26 个 `.py`，不做物理分包），用**逻辑分层**作为依赖契约：
编排层 → 服务层 → 逻辑层 → 数据层 → 设施层 → 基础层（上=更靠近 UI，下=更基础）。
只允许**上层依赖下层**，禁止反向 import。

# 生效条件
任何新增/移动 `core/` 模块、新增 UI→core 调用、或判断「这个 import 合不合规」时适用。
依赖方向由**文件头注释纪律 + 测试门禁**双重约束，不是靠自觉。

# 子功能
1. **基础层**（几乎无 core 内依赖，被所有层引用）
   - `core/models.py` 数据模型（ParseResult/TorrentFile/PieceMap + 连续字节换算纯函数）；PieceMap 语义被 parity 夹具冻结
   - `core/states.py` 生命周期常量 + bootstrap/fallback tracker 列表；**不 import core 内任何东西**（存在就是为了斩断 `fetcher→persist→fetcher` 循环导入，见 `core/states.py:1-13`）
   - `core/logutil.py` 统一日志入口；绝不因日志抛异常、绝不向调用方传播
   - `core/parser.py` bencode 编解码 + `.torrent`/magnet 解析；DoS 上限 `MAX_TORRENT_SIZE`/`MAX_BENCODE_DEPTH`/`MAX_INT_DIGITS` 不得移除
   - `core/secretbox.py` Windows DPAPI 封装代理密码；解密失败返回空串而非抛异常
   - `core/interfaces.py` 4 个 `runtime_checkable` Protocol（Resolver/StreamTransport/CachePolicy/ThemeSource）；**纯声明、运行时零依赖**（不碰 libtorrent/Qt，跨模块类型只在 `TYPE_CHECKING` 块引用）
   - `core/exceptions.py` 7 类异常层级（`MagnetError` → ParseError/SessionError/DownloadError/CacheError/StreamError/StorageError）
2. **数据层**：`registry.py`（任务注册表 + 单锁归属）、`taskstore.py`（`.tasks.json` 原子写）、`metacache.py`（`.meta` 元数据缓存）、`resume.py`（fastresume 编解码）、`persist.py`（持久化编排）
3. **逻辑层**：`scheduler.py`（预览调度，**锁序末端**）、`preview.py`（预览桥/快照）、`pieceview.py`（块可用性视图）
4. **服务层**：`session.py`（libtorrent 会话生命周期）、`resolver.py`（解析编排）、`proxycheck.py`（代理自检）、`inbound.py`（入站能力自检）
5. **编排层**：`fetcher.py`（SessionManager facade，UI 唯一入口）、`taskops.py`（任务 CRUD）、`stream_server.py`（本地 HTTP 流服务）
6. **设施层**：`config.py`（QSettings）、`cache_guard.py`（缓存目录守卫）、`cache_mode.py`（convert/hold）、`cache_quota.py`（LRU 配额）
7. **UI import 白名单（已落地）**：`ui/*.py` 只准 import `core.models` / `core.config` / `core.fetcher` / `core.logutil`。
   验收 Grep：`ui/` 内 `^(from|import) core\.` 去掉白名单四类 = **0 命中**（2026-10-10 复核，`docs/ARCHITECTURE.md:171-184`）。
8. **两处登记在案的偏差**（不是遗漏，是决策）：
   - `resolver.py`（服务层）import `taskops.py`（编排层），`core/resolver.py:39`——头注释自认「persist/taskops 无环下游」，属登记例外，ADR-0005 只声明不重构，**维持原状**
   - `session.py`（服务层）import `config.py`（设施层），`core/session.py:31` `from .config import lt_proxy_settings`——设施层是横切底座，视为合法下行依赖

# 执行
判断一个 import 是否合规：
```
1) 确定两模块各自所属层（上表）
2) 上层 import 下层 → 合法
3) 下层 import 上层 → 违规，必须改为：回调注入 / Protocol / 把数据下沉到基础层
4) 同层 import → 需逐案判断（历史无禁止，但要避免成环）
5) ui/ 内的 core import → 必须命中四类白名单之一
```
**为什么 `states.py` 必须零 core 依赖**：`fetcher`（编排）与 `persist`（数据）都要用状态常量；常量留在 `fetcher` 会形成
`fetcher → persist → fetcher` 循环。下沉成叶子模块是唯一解。

# 验证方式
```bash
# 1) UI 越层检查（应为空）
grep -rnE "^(from|import) core\." ui/ | grep -vE "core\.(models|config|fetcher|logutil)" 
# 2) 契约自检（含 4 个 Protocol 的结构满足性 + 签名指纹）
.venv/Scripts/python.exe tests/contract_check.py     # 期望 208 项通过
# 3) 循环导入体检
.venv/Scripts/python.exe -c "import core.fetcher, core.persist, core.taskops, core.resolver; print('ok')"
```
判据：命令 1 零输出；命令 2 退出码 0；命令 3 打印 `ok`。

# 不适用条件
- **Protocol 是结构化类型，不要显式继承**：不写 `class ResolverCore(Resolver)`——那会把接口变成基类依赖，违反「只声明不重构」红线；满足性由 `contract_check` 的结构检查守门。
- `interfaces.py` 当前**生产码无 import 点**（「先立契约、后接消费」的预留面），不要因为「没人用」就删掉。
- 不要为了「更清晰」把 `core/` 拆成子包——扁平结构是 ADR-0003 的既定决策，拆包会破坏 `tests/` 的相对路径引导与 contract 快照。

## 复用速查
- 新增模块前：查本表定层 → 检查是否成环 → 若是常量/纯函数优先下沉基础层
- UI 要调 core 新能力：优先在 `fetcher.py` 加薄委托（facade），**不要**让 UI 直连
- 依赖规则全文：`docs/ARCHITECTURE.md:159-185`；决策：`docs/adr/0003-core-扁平分层.md`、`0005-Protocol抽象层.md`、`0002-fetcher-facade.md`
- 契约冻结清单：`contract_snapshot.md` + `tests/contract_check.py`

## 陷阱
- **`fetcher.py` 会持续膨胀**：它是 UI 唯一入口，加子系统最容易顺手写进 fetcher。ADR-0002 定的方向是「瘦 import 面、保持 DI 结构」；新增子系统应自成模块 + facade 薄委托。
- **`interfaces.py` 的注解必须 `from __future__ import annotations`**，否则运行时求值会把 libtorrent/Qt 拉进纯声明层。
- **同层 import 不是自由通行证**：`resolver → taskops` 是登记例外，不是先例；新增同层依赖要先论证无环。
- 历史文档曾把 `fetcher.py` 记成 766 行（审计已证伪），当前实测 **891 行 / 1 个顶层类**（`SessionManager`，`core/fetcher.py:77`；旧版本章误记为「2 类」，已于 2026-10-20 校正）；引用行数前先 `wc -l`。
- **模块计数口径**：`core/` 共 **27 个 `.py` 文件**，其中不含 `__init__.py` 的**功能模块 26 个**——本章说「26 个 `.py`」用的是功能模块口径，两者差的就是 `__init__.py`（空文件）。引用「core 有多少模块」时必须说明口径。
