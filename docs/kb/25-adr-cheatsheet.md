# 25 架构决策记录速查（ADR Cheat Sheet）

> 知识单元 ID: `magnet-viewer-25-adr-cheatsheet` ｜ 层: knowledge ｜ 证据: `docs/adr/0001-锁纪律与单锁归属.md`、`0002-fetcher-facade.md`、`0003-core-扁平分层.md`、`0004-跨平台双轨策略.md`、`0005-Protocol抽象层.md`、`0006-配置键注册机制.md`、`0007-SessionManager懒初始化评估.md`

## 功能名

7 篇 ADR（共约 3 万字）的**一页式速查**：每篇的决策要点、核心代价、**推翻条件**、约束了哪些 KB 章节。
用途：冷启动时判断「这个改法能不能做」而不必读完整 ADR；改动命中决策时知道该回改哪篇。

## 生效条件

- 想改 `core/` 分层结构 / 加锁 / 换配键机制 / 合并双端 / 引入 Protocol 继承
- 判断某个「历史遗留写法」是缺陷还是**登记在案的决策**
- 架构级重构前的可行性预判

## 子功能

### ADR-0001 锁纪律与单锁归属（`docs/adr/0001-锁纪律与单锁归属.md`，Accepted）

**决策**：①单锁归属——`TaskRegistry.lock` 是**全项目唯一任务锁**（不可重入），其余模块借用；②`*_locked` 命名纪律（公开自持锁 / `_locked` 要求已持锁，**两者绝不互调**）；③锁序单向 `reg.lock → scheduler._lock → PieceView._lock`，scheduler 是末端、锁内零 I/O；④跨对象停调度**锁内记标志、出锁再停**（R-10 修复形态）；⑤接受不可重入链的编写约束，换取锁边界显式可读。

**代价**：`begin`/`seek_to_byte` 必须在调 `self.tick()` **之前放锁**，否则首窗预约静默丢失（无异常无日志）。
**推翻条件**：需要递归加锁的场景（当前无）→ 必须改 ADR 并说明为何 RLock 的模糊边界可接受。
**约束章节**：[03](03-concurrency-locking.md)（纪律全文）、[09](09-task-lifecycle.md)（remove_task/set_focus 的出锁形态）、[13](13-ui-threading-shutdown.md)。

### ADR-0002 fetcher facade（`0002-fetcher-facade.md`，Accepted + 瘦身已落地）

**决策**：①**保留 facade 模式**——UI 只认 `SessionManager` 一个入口（这是 UI import 白名单 `core.fetcher` 的前提），不把 24 个 core 模块摊给 UI；②facade 必须瘦身（删 6 处 `noqa: F401` 再导出 → 定 `__all__` → 显式 facade + `_bootstrap()`），量化目标相对 import 22 行 → **≤10**；③组装期 DI 结构不变（getter/回调注入会被重绑的宿主状态）。
**落地状态**（`:46`）：Wave 2（7008cda, 2026-10-10）已落地；**仅决策③的 `_bootstrap()` 抽取未实施**。
**代价**：`fetcher.py` 会持续膨胀——它是 UI 唯一入口，加子系统最容易顺手写进去。
**推翻条件**：UI 需要直连多个 core 模块时——必须同时改 ADR + UI import 白名单 + `contract_check` 基线。
**约束章节**：[02](02-desktop-core-layering.md)（分层与白名单）、[24](24-android-index.md)（安卓对应 facade 无）。

### ADR-0003 core 扁平分层（`0003-core-扁平分层.md`，Accepted —— 方案 A）

**决策**：**不做物理分包**。六层划分以 `docs/ARCHITECTURE.md` §2 文档形式固化为契约；各模块文件头注释承担「局部契约」，文档承担「全局地图」。
**否决方案 B 的核心论证**：PyInstaller 连锁风险（`magnet-viewer.spec` 的 `hiddenimports`/`collect_submodules` + `pack_check.py` 路径断言 + 全仓 `from core.x import` + 测试 mock 路径都要改）。
**推翻条件**（`:44` 原文）：Phase 1-3 全部稳定 + 用户明确要求 → **必须作为独立分支重启**，并同步 spec/pack_check/全部 import/测试 mock，以 `build.bat` 出包 + `pack_check` 绿 + onedir 冒烟启动为验收。
**约束章节**：[02](02-desktop-core-layering.md)（六层与依赖规则）、[18](18-build-test-release.md)（打包连带影响）。

### ADR-0004 跨平台双轨（`0004-跨平台双轨策略.md`，Accepted）

**决策**：①**接受双轨**，不强行统一语言（libtorrent 官方绑定只覆盖 C++/Python；UI 范式差异；两端已各自成熟）；②以**行为契约**替代代码共享（`contract_spec.md` 6 大流程 + `shared/task-schema.json` + parity 夹具），差异靠审计登记不靠运行时同步；③**远期 Rust 共享核心：仅评估不实施**，设有重启触发条件。
**后果**：改一端必须问「另一端有没有同型缺陷」；一致性靠审计流程，运行时不报警。
**推翻条件**：Rust 评估的触发条件满足（见 ADR `:56` 起）。
**约束章节**：[16](16-android-port.md)、[17](17-parity-contract.md)、[24](24-android-index.md)。

### ADR-0005 Protocol 抽象层（`0005-Protocol抽象层.md`，Accepted）

**决策**：①新建 `core/interfaces.py`，声明 **4 个 `@runtime_checkable` Protocol / 16 个方法**——`Resolver`(5) / `StreamTransport`(4) / `CachePolicy`(3) / `ThemeSource`(4)；②**只声明、不重构**——不写 `class ResolverCore(Resolver)`，Protocol 是结构化类型，显式继承会把接口变成基类依赖；③签名与现有实现**逐字一致**（提取自 contract_check 冻结表）；④**纯声明层、运行时零依赖**——不 import libtorrent/Qt，跨模块类型放 `TYPE_CHECKING` + `from __future__ import annotations`。
**后果**：`interfaces.py` 当前**生产码无 import 点**（「先立契约、后接消费」的预留面），不要因「没人用」删掉。
**约束章节**：[02](02-desktop-core-layering.md)、`tests/contract_check.py` `[5]` 段（结构满足性检查）。

### ADR-0006 配置键注册机制（`0006-配置键注册机制.md`，Accepted）

**决策**：①提供 `register_config_key(key, default, validator=None)`；②**既有键保持集中声明**、逐字冻结（不把注册物理搬进领域模块——避免 config→领域→config 导入环 + 「未 import 即键缺失」的隐式时序耦合）；③validator **只在读取侧**生效，非法值回落 default + log，**绝不抛异常**；写入侧不设卡；④**重复注册拒绝、首注册者胜**；参数误用直接抛错；⑤同一纪律推广到 `ui.theme.register_theme`。
**约束章节**：[23](23-config-registry.md)（20 键总表 + 注册机制）、[08](08-session-config.md)、[12](12-ui-theme.md)（主题注册表同款纪律）、`contract_check` `[6]`/`[7]` 段。

### ADR-0007 SessionManager 懒初始化评估（`0007-SessionManager懒初始化评估.md`，Accepted —— **结论：不实施**）

**决策**：**不实施懒初始化**。SessionManager 维持「轻对象急切构造、重资源天然按需」——按需化的两个真实目标（会话、流服务）已分别落在 `SessionCore.start` 与 `create_stream_server` 工厂上，无需重复建设。
**后果**：`SessionManager.__init__`（`core/fetcher.py:80-221`）构造期只做轻量组装，不建会话；会话在 `start()` 里建。
**推翻条件**：出现「构造 SessionManager 但不启动会话」的高频路径且构造成本可测地影响启动时延。
**约束章节**：[08](08-session-config.md)（会话在 start 时建）、[21](21-runbooks.md)（启动顺序）。

### ADR × 章节交叉矩阵

| ADR | 主要约束章节 | 改动命中时必回改 |
|---|---|---|
| 0001 锁 | 03, 09, 13 | 03 正文 + `concurrency_test §F` 静态名单 |
| 0002 facade | 02, 08 | 02 白名单 + `contract_check` 签名表 + `contract_snapshot.md` |
| 0003 扁平 | 02, 18 | 02 分层 + spec/pack_check + 全仓 import |
| 0004 双轨 | 16, 17, 24 | `contract_spec.md` + parity 夹具 + 两端实现 |
| 0005 Protocol | 02 | `contract_check` `[5]` 段 + 实现签名 |
| 0006 配键 | 08, 12, 23 | 23 键表 + `contract_check` `[6]`/`[7]` |
| 0007 懒初始化 | 08, 21 | 08 会话装配段 |

### 已事实落地但**未**写成 ADR 的决策（待文档化）

以下决策已在代码/文档中生效，但 `docs/adr/` 无对应篇目——判断「能不能改」时要知道它们同样是既定方针：

| 决策 | 事实依据 | 应补 ADR 的主题 |
|---|---|---|
| Wave 2 按宿主拆 UI 协作者（`cache_host`/`stream_host`/`inbound_host`/`preview_pane`/`downloads_pane`/`task_controller`） | `ui/main_window.py` 协作者段；`docs/ARCHITECTURE.md:186-201` | UI 拆分边界与宿主晚绑定约定 |
| Wave 3 主题注册表「首注册者胜」 | `ui/theme.py:96-118` | 已并入 ADR-0006 决定⑤ |
| R-10 锁序边修复形态 | `core/taskops.py:434-476` | 已并入 ADR-0001 决定④ |
| `port_mapping` 默认 `True`（实测裁决） | `core/config.py:43-49` 注释 | 「默认值由实测推翻」的决策记录规范 |
| 超时链铁律（停滞 < 渐进 < 服务端等待 < 消费端读超时） | `docs/kb/19`、`plan/08` | 跨端超时预算契约 |

## 执行

```
判断「这个改法能不能做」:
1) 命中哪篇 ADR 的决策面？→ 读该篇「决策」段（上表已浓缩）
2) 是不是「登记在案的例外」？→ 是例外就不是缺陷，不要「顺手修」
3) 要推翻？→ 先改 ADR 的「状态」与「决策」，再改代码，最后回改被约束章节
4) 只是扩展？→ 遵守该 ADR 的补充通道（如 0006 的 register_config_key、
   0005 的「别显式继承」、0004 的「改前先改夹具」）

改完必查（三重）:
  .venv/Scripts/python.exe tests/contract_check.py    # 签名/常量/注册表冻结
  .venv/Scripts/python.exe regression_run.py          # 27 套
  .venv/Scripts/python.exe android/tools/gen_parity_fixtures.py --check   # 跨端（如命中纯函数）
```

## 验证方式

```bash
# ADR 清单与状态
grep -h "^- \*\*状态\*\*" docs/adr/*.md
# 决策条数（每篇「## 决策」段的编号条目）
for f in docs/adr/*.md; do echo -n "$f: "; sed -n '/^## 决策/,/^## /p' "$f" | grep -cE "^[0-9]+\. |^\*\*"; done
# 契约面（ADR 变更的第一道红灯）
.venv/Scripts/python.exe tests/contract_check.py
```

判据：7 篇 ADR 状态均为 Accepted；`contract_check` 208/0（无注册表写权限的会话为 206/2，属环境）。

## 不适用条件

- **ADR 不是实现文档**：它记录「为什么这样定」，具体怎么做要看被约束的 KB 章节与源码。
- **ADR 的「决策」不等于「现状」**：ADR-0002 明确「③ `_bootstrap()` 未实施」——引用现状前先看「落地状态」节。
- **ADR 里的常量/行号可能过时**：如 ADR-0006 写 `config.py:91`，实测 `register_config_key` 在 `:94`（文件头注释增长导致漂移）。**ADR 不作为行号权威**，行号以源码为准。
- **未写成 ADR 的决策同样有效**（见上表）——不要因为「没 ADR」就当自由。

## 复用速查

- 「能加一把锁吗」→ ADR-0001：不能，单锁归属；要加只能对象私有短锁且做叶子锁
- 「能拆 core/ 子包吗」→ ADR-0003：方案 B 需独立分支 + spec/pack_check/import/mock 全改
- 「能合并双端吗」→ ADR-0004：只能靠行为契约，Rust 核心仅评估
- 「能显式继承 Protocol 吗」→ ADR-0005：不能，结构化类型
- 「能在领域模块里直接注册配置键吗」→ ADR-0006：能，但既有 `DEFAULTS` 不动
- 「能懒初始化 SessionManager 吗」→ ADR-0007：不实施（已评估否决）
- 「这段奇怪写法是 bug 吗」→ 先查本 ADR 的「登记在案的例外」，再下结论

## 陷阱

- **把「登记例外」当缺陷修**：`resolver → taskops`（[02](02-desktop-core-layering.md)）、`scheduler` 锁内非阻塞 libtorrent 调用（[03](03-concurrency-locking.md)）都是 ADR 认可的状态。
- **ADR-0002 的「瘦身已完成」不等于「全部决策已实施」**：决策③ `_bootstrap()` 仍空着。
- **ADR-0004 是「接受双轨」不是「已对齐」**：豁免项（C61-C64）带「登记待办」，把「已豁免」当「已验证」会在真机回归返工。
- **ADR-0005 的 interfaces.py 无消费方**：它是预留面，删了会让 `contract_check` `[5]` 段失去主体。
- **改 ADR 要连「后果」段一起看**：后果段常写着「不要这样用」的约束（如 0003 的「不要为更清晰而分包」）。
