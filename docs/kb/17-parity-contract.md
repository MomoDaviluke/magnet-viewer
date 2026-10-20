# 17 跨端契约与 parity

> 知识单元 ID: magnet-viewer-17-parity-contract ｜ 层: knowledge ｜ 证据: `docs/contract_spec.md:18,86,163,238,318,363,416`、`android/tools/gen_parity_fixtures.py:8-21,371-393,400-414,444-481`、`android/app/src/test/resources/parity/parity.json:3,2031-2032`、`shared/task-schema.json:4-30,100-102`、`docs/adr/0004-跨平台双轨策略.md:27-50`、`.github/workflows/android.yml:75-92`

# 功能名
**双轨不共享代码，靠三层机制保行为一致**：①`docs/contract_spec.md` 用平台无关伪代码写 6 大核心流程；
②parity golden 夹具把已冻结纯函数的桌面 Python 返回值逐条固化，安卓 Kotlin 侧断言相等；
③`shared/task-schema.json` 约束任务清单落盘结构。差异不靠运行时同步发现，靠审计流程登记编号（C11–C64）。

# 生效条件
- 改动命中**冻结面**就必须走本章流程：`PieceMap`/`contiguous_bytes`/`ready_until`/`range_available`/
  `window_pieces`/`tail_*`/`safe_rel_path`/`lt_proxy_settings`/状态常量/tracker 列表（`docs/contract_spec.md:416-453`）。
- 校验侧只需桌面 Python 依赖，**不需要** libtorrent 会话、不联网、不构建 APK（`android/tools/gen_parity_fixtures.py:21`）。
- CI：`.github/workflows/android.yml:75` 的 `parity` job（ubuntu-latest，`timeout-minutes: 20`），
  `:92` 执行 `python android/tools/gen_parity_fixtures.py --check`；安卓单测另在 `:60`/`:63`。
- 新增跨端行为（状态机取值、503 语义、诊断头、配额保护名单）时，改一端**必须**同步检查另一端并回写
  `docs/contract_spec.md`（`docs/adr/0004-跨平台双轨策略.md:36-44`）。

# 子功能
- **契约文档六大流程**：§1 磁力解析状态机（`:18`）、§2 边下边播调度（`:86`）、§3 Range 流服务语义（`:163`）、
  §4 任务持久化/fastresume（`:238`）、§5 缓存配额清理（`:318`）、§6 主题令牌映射（`:363`）；
  每节结构固定为「伪代码 → 实现位置 → 行为比对」，术语 `ih`/`转正`/`尾窗`/`入口` 在 §1 定义。
- **parity 夹具 14 组 / 156 条**（实测）：`contiguous_bytes` 13、`human_size` 11、`lt_proxy_settings` 17、
  `range_available` 11、`ready_until` 10、`safe_rel_path` 20、`state_constants` 11、`tail_entry_pieces` 14、
  `tail_piece_window` 16、`tail_window_bytes` 21、`window_pieces` 9、`bootstrap_trackers` 1、
  `download_states` 1、`fallback_trackers` 1（分组起始行 `parity.json:3,15,211,228,240,286,551,744,928,1069,1137,1363,1846,1974`）。
- **生成器 = 唯一真相源是桌面**：`android/tools/gen_parity_fixtures.py:8-19` 列明覆盖
  `core.models` 五函数、`core.scheduler` 四函数、`core.states` 常量与 tracker 列表、`core.config.lt_proxy_settings`；
  `:371-388` `build_payload()` 的 14 个 `_build_*` 白名单、`:389` 输出 `{generated_by, source_sha, cases}` 三键；
  `:392-393` `render()` 用 `json.dumps(..., ensure_ascii=False, indent=2, sort_keys=True) + "\n"` ——
  **键序/缩进/末尾换行都由 sort_keys 决定**，所以 `parity.json` 顶层键序是 `cases/generated_by/source_sha`、
  分组按字母序排列，手工重排必然 `--check` 红。
- **消费端只读不改**：`android/app/src/test/java/com/bitseed/magnetviewer/core/DesktopParitySelfCheckTest.kt:46`
  起 10 个 `@Test`，`:49-50` 从 classLoader 读 `parity/parity.json`，`:54-55` 缺分组直接
  `error("夹具里没有分组 $name（先跑 gen_parity_fixtures.py）")`；`:151-156` 用 `sorted()` 比状态常量与 tracker 集合。
- **共享数据模型**：`shared/task-schema.json:4` title「magnet-viewer 任务清单共享数据模型（Wave 4 / 4.3）」、
  `:7` required `["version","tasks"]`、`:9` `version` const 1、`:14` `schema_version` minimum 0（缺字段容忍旧文件）、
  `:25-30` `definitions.task` 15 属性、required 仅 `info_hash`、pattern `^([0-9a-f]{40}|[0-9a-f]{64})$`、
  `:102` `definitions.file` 6 属性全必填；两端各写 ~30 行加载断言，不引代码生成。
- **差异登记制**：总表 `docs/contract_spec.md:416`（每条含编号/所属流程/桌面行为/安卓行为/严重度/处置/证据）；
  已修复登记 `:504`、豁免登记 `:522`、C21 连带说明 `:535`；审计遗留不确定项 `:475`。

# 执行
```
# 冻结面改动时的正确顺序（顺序反了会静默分叉）
1. 改桌面 core/ 纯函数
2. $PY android/tools/gen_parity_fixtures.py          # 重新生成夹具（不要手改 json）
3. git diff android/app/src/test/resources/parity/parity.json   # 确认变更面=预期面
4. 改安卓 Kotlin 实现 → gradle :app:testDebugUnitTest
5. 回写 docs/contract_spec.md 对应节 + 差异表处置
# 校验链（CI 同款；$PY = .venv/Scripts/python.exe）
$PY android/tools/gen_parity_fixtures.py --check     # :444 main → :447 --check → :467 分支
```
`--check` 的真实语义（`gen_parity_fixtures.py:467-481` + `:400 first_difference`）：重新生成到内存，与磁盘
文件**逐字节**比；不一致打印「首个差异（组名 + 用例序号 + 期望与实际）」退出 1；一致打印 `PARITY OK` 退出 0。
关键细节：`:476-477` 先用正则 `"source_sha": "[0-9a-f]{40}"` 归一化为 `"<ignored>"` 再比 ——
**`source_sha` 不参与判定**（`:407-409` 注释），所以 HEAD 前进或 CI 浅克隆都不会误红；`:480` 通过时单独打印
`source_sha=ac260516…` 仅作溯源（当前值见 `parity.json:2032`，`generated_by` 在 `:2031`）。
夹具里每个 `expect` 都是**真实调用桌面实现**的返回值，不是手写推导（`:8-13` 头注）。

配套硬约束的确切数值（`tests/contract_check.py` 冻结）：`:199-200` `LOOKAHEAD_BYTES == 16MB`、
`:203` `LOOKAHEAD_PIECES == 60`、`:379-383` `preview.LOOKAHEAD_PIECES` 绑定 scheduler 且取值 60；
`LOOKAHEAD_PIECES` 在 C21 修复后降级为「块数上限」但仍被 `windowPieces` 引用，常量不许删。
状态常量冻结面：**11 个 `STATE_*`**（QUEUED/META_FETCH/VALIDATE/DOWNLOADING/PAUSED/COMPLETED/STOPPED/FAILED/SEEDING/DELETED/READY，`core/states.py:18-28`）
+ **`DOWNLOAD_STATES`（10 项**，`:31-33`，**不含 READY**——READY 是内部态、不持久化、不进 `tasks()` 快照；`tests/contract_check.py:453` 显式断言 `== 10`）
+ **`BOOTSTRAP_TRACKERS` 5 条 udp** + **`FALLBACK_TRACKERS` 5 条 http/https**，对应夹具四组共 **14 条**（11+1+1+1）。
（⚠ 2026-10-20 校正：旧版本章把「10 个 `STATE_*` / `DOWNLOAD_STATES` 11 项」写反了。）

# 验证方式
```bash
# 两个脚本都必须用仓库 .venv 的 Python：它们 import core.config → PySide6，
# 系统 python 直接 ModuleNotFoundError: No module named 'PySide6'
PY=.venv/Scripts/python.exe                                  # Windows；Linux CI 为 python
# 1) 夹具与桌面 core/ 一致（CI 门禁，唯一必需项）
$PY android/tools/gen_parity_fixtures.py --check             # 期望末行 PARITY OK，退出 0
# 2) 桌面契约基线（签名/常量/状态表冻结）
$PY tests/contract_check.py                                 # 期望末行「契约自检：OK 208 / FAIL 0」
# 3) 安卓消费端逐条断言（本机用外部 gradle.bat，别用 ./gradlew，见 16 章）
(cd android && "$LOCALAPPDATA/Android/tools/gradle-9.1.0/bin/gradle.bat" :app:testDebugUnitTest --no-daemon --stacktrace)   # 期望 364 用例全绿
#    CI（Linux）才是 cd android && ./gradlew :app:testDebugUnitTest --no-daemon --stacktrace
# 4) 共享 schema 结构自检
python -c "import json;d=json.load(open('shared/task-schema.json',encoding='utf-8'));assert d['\$schema'].endswith('draft-07/schema#');assert d['required']==['version','tasks'];assert len(d['definitions']['task']['properties'])==15;assert len(d['definitions']['file']['properties'])==6;print('SCHEMA OK')"
```
判据：①`--check` 退出码 0 且 stdout 含 `PARITY OK`（退出 1 = 夹具与桌面已分叉，退出码非 0 即 CI 红）；
②`contract_check` 输出 `FAIL 0`；③`DesktopParitySelfCheckTest` 10 个方法全绿（任一条 `assertEquals`
失败即说明该组夹具的桌面语义没被安卓复现）；④schema 断言打印 `SCHEMA OK`。
**本机实测偏差**：直接跑 `tests/contract_check.py` 得到 `OK 206 / FAIL 2`，两条都在 `[6] register_config_key`
（`tests/contract_check.py:521`「validator 放行合法值（42 原样读回）」、`:546`「无 validator 的键：读值零行为变化」）。
根因是**本机注册表写入被拒**：`QSettings.status()` 返回 `Status.AccessError`，`setValue` 后
`q.value(key, default, type=int)` 读回仍是 default —— 环境问题，不是契约分叉。换有注册表写权限的会话
（或 CI Linux 用 ini 后端）应回到 208/0；判定前先看 `QSettings.status()`。
反向验证：故意把 `parity.json` 里任一 `expect` 改一个字符 → `--check` 必须报出该组名与用例序号；
若没红，说明该组不在 `build_payload()` 覆盖列表内（见「陷阱」）。

# 不适用条件
- **不覆盖运行时并发/句柄行为**：夹具只固化**纯函数**。C11（超时不 pause 句柄）、C12（完成无 D3 自动停止）、
  C32（并发分账）这类只能靠审计 + 单测 + 真机发现，别指望 parity 报红（`docs/contract_spec.md:426-427`）。
- **不覆盖 UI 呈现数值**：C61 深色板、C62 令牌集合、C63 圆角/字号、C64 主题注册表均登记为豁免
  （`:522-533`），安卓数值故意不同，任何一方改数值都不该触发夹具变更。
- **不覆盖平台缺失能力**：`load_state`/`cache_size`/`ti.trackers()` 属 libtorrent4j 绑定缺口（P-4 等），
  没有「两端一致」可谈，登记为不可做而非差异。
- **不覆盖桌面独有模块**：`core/cache_guard.py`（高风险目录拒绝/受管标记/保留名单）安卓无对应，
  平台性豁免 C53（`:450`）；`connect_peer` 手动直连 C17、`.torrent` 新添加口 C16 同样是功能集差异。
- **`--check` 不比语义只比字节**：它判「生成结果是否与磁盘一致」，不判「语义是否仍正确」；
  两端一起改错且夹具同步更新时**全绿**——这种情形只能靠 §1.3/§2.3 式行为比对评审兜。
- **`source_sha` 不是一致性判据**：它只绑定生成时的提交，不参与比对（`:409`、`:473-477`）。

## 复用速查
- 判断「这个改动要不要动夹具」→ 命中「生效条件」的冻结面清单才动；只改 UI/句柄/平台能力不动。
- 新增一个跨端纯函数 → ①桌面 `core/` 实现 ②`gen_parity_fixtures.py` 加组（`:371` build_payload）
  ③重新生成 ④安卓侧 `DesktopParitySelfCheckTest` 加 `@Test` ⑤回写 `contract_spec` 对应节。
- 查某条差异的来龙去脉 → `docs/contract_spec.md:416` 总表拿 C 编号 → 对应节 §1.3–§6.3 的论证 →
  `:504` 已修复 / `:522` 豁免登记看最终处置。
- 查任务清单字段合法值 → `shared/task-schema.json`（task 15 属性、file 6 属性、info_hash 40/64 hex 小写）。
- 双轨要不要合并 → 读 `docs/adr/0004-跨平台双轨策略.md:27-48`（3 条决策 + Rust 核心的 3 个重启触发条件）。
- 桌面侧契约基线 → `tests/contract_check.py`（208 项，签名表 + 常量 + 状态表）。

## 陷阱
- **顺序反了会静默分叉**：先改安卓再改夹具，等于把安卓实现当真相源，`--check` 会「通过」但桌面已被绕过。
  夹具的唯一真相源**只有桌面 Python**（`gen_parity_fixtures.py:8` 头注），这是不可协商的。
- **不要手改 `parity.json`**：2033 行文件、156 条 `expect`，手改一个空格 `--check` 就红；正确动作是改桌面实现后重新生成。
- **新纯函数不会自动进夹具**：`build_payload()`（`:371`）是白名单，加了桌面函数但没加组 → 该函数永不参与对拍，
  两端可任意分叉而 CI 全绿。新增函数时**必须**同时改生成器 + 消费端测试。
- **`source_sha` 不参与判定是特性不是 bug**：看到 `parity.json` 的 sha 与当前 HEAD 不一致不要当失败修
  （`:409` 注释已写明原因：HEAD 前进、CI 浅克隆都会变）；只有 `--check` 退出码才是判据。
- **`LOOKAHEAD_PIECES = 60` 不许删**：C21 修复后它从「点播块数口径」降级为「块数上限」，但仍被
  `windowPieces` 引用且是 `contract_check.py:203` 的冻结项；删常量会同时红两边（`docs/contract_spec.md:535`）。
- **豁免 ≠ 已对齐**：`:522` 的豁免项（C13 auto_managed 方向、C31 开播等待、C34 keep-alive）都带「登记待办」，
  真机回归后可能要翻案；把「已豁免」当「已验证」会在真机回归时返工。
- **消费端类名已改名，注释没跟上**：`gen_parity_fixtures.py:9` 头注写的消费端是 `ParityFixturesTest`，
  该文件**不存在**；实际消费者是 `android/app/src/test/java/com/bitseed/magnetviewer/core/DesktopParitySelfCheckTest.kt`
  （10 个 `@Test`，`:46` 起）。按旧名 `--tests '*ParityFixturesTest'` 过滤会 0 用例静默通过。
