# 12 UI 主题系统

> 知识单元 ID: magnet-viewer-12-ui-theme ｜ 层: knowledge ｜ 证据: `ui/theme.py:37`、`ui/theme.py:60`、`ui/theme.py:89`、`ui/theme.py:93`、`ui/theme.py:96`、`ui/theme.py:110`、`ui/theme.py:124`、`ui/theme.py:147`、`ui/theme.py:149`、`ui/theme.py:151`、`ui/theme.py:188`、`ui/theme.py:537`、`tests/theme_check.py:12-19`、`tests/theme_check.py:45-61`

# 功能名
单一来源设计系统：**色值、QSS、间距/圆角/字号 token 全部只住在 `ui/theme.py`**，其余 `ui/*.py` 只能通过 `setObjectName` + QSS 规则（动态属性配属性选择器）表达样式；双主题（light/dark/system）可热切换。这条纪律由 `tests/theme_check.py` 机器门禁守，不靠 review。

# 生效条件
- 程序启动时必须调用一次 `apply_theme(app, mode)`，否则 `QSS` 为空、`BG/ACCENT` 等模块常量为空串（`ui/theme.py:537`）。
- 主题名必须在注册表里：`THEMES` 只含 `register_theme` 注册过的名字，内置仅 `"light"` / `"dark"`（`ui/theme.py:89`、`:121-122`）。
- 自定义主题的色板**必须覆盖全部 21 个键**（17 固定色键 + 4 渲染扩展键），否则注册即抛 `ValueError`（`ui/theme.py:110-112`）。
  实测只传 17 键 → `ValueError: 主题 'x' 调色板缺键：['alt_row', 'bg_compartment', 'image_bg', 'segment']`
  （`_REQUIRED_PALETTE_KEYS = frozenset(LIGHT)`，`:93`，而 `LIGHT` 是 21 键 —— **不是 17**，2026-10-20 校正）。
- 自绘控件必须**绘制时**读模块属性（`import ui.theme as theme` → `theme.SLIDER_SEGMENT`），不得 `from ui.theme import SLIDER_SEGMENT` 固化导入期快照，否则热切换不跟随（`ui/preview_player.py:51-53`）。
- 主题名值域由 `THEME_MODES = ("light", "dark", "system")`（`ui/theme.py:125`）声明，`DEFAULT_MODE = "light"`（`:126`）；设置下拉的选项就是这三档（`ui/settings_dialog.py:227`），自定义主题名不进下拉（`resolve_mode` 却认，`:496`）。
- 模块导入时已自带一次基线初始化：`_ACTIVE_MODE = DEFAULT_MODE`、`QSS = qss(LIGHT)`（`ui/theme.py:470-471`）——所以**不调 `apply_theme` 也能跑**，只是永远停在浅色、且 `app.setStyleSheet` 从未被调用。

# 子功能
- **双内置色板**：`LIGHT`（`ui/theme.py:37`）/ `DARK`（`:60`）各 17 固定键 + 4 渲染扩展键（`alt_row`/`image_bg`/`bg_pressed`/`bg_compartment`，见 `:32-36` 与 `:56-58`、`:79-81`）。`segment` 是 `(r,g,b,a)` 元组而非 hex 串（浅 `(0,0,0,40)` / 深 `(255,255,255,46)`，`:55`、`:78`）。
- **主题注册表**：`THEMES = {}`（`:89`）+ `register_theme(name, palette)`（`:96`）；重复名**拒绝、首注册者胜**返回 `False` 并 `log_warning`（`:113-116`）；非字符串名 / 非 dict / 缺键一律抛错（`:106-112`）。
- **要求键集**：`_REQUIRED_PALETTE_KEYS = frozenset(LIGHT)`（`:93`）——新增内置键自动进入要求集，与门禁 R4「双主题键集一致」同向。
- **兼容别名**：`PALETTES = THEMES` 是**同一 dict 对象**（`:124`），不是拷贝；改一个另一个立刻可见。
- **固定 token**：间距 `SP_XS, SP_SM, SP_MD, SP_LG, SP_XL = 4, 8, 12, 16, 24`（`:147`）；圆角 `R_SM, R_MD, R_LG = 6, 8, 10`（`:149`）；字号 `FS_CAPTION, FS_BODY, FS_TITLE, FS_DISPLAY = 13, 14, 16, 20`（`:151`）；另有 `ON_ACCENT="#ffffff"`、`OVERLAY="rgba(10, 12, 15, 200)"`、`VIDEO_BG="#000000"` 三处与主题无关的固定值（`:142-144`）。
- **热切换入口**：设置对话框保存时 `self.cfg.set("ui_theme", mode)` 后立刻 `apply_theme(QApplication.instance(), str(mode))`，再 `accept()`（`ui/settings_dialog.py:534-537`）——先落配置再切主题，切失败也不会丢用户选择。
- **QSS 生成**：`qss(palette)`（`ui/theme.py:222`）从调色板拼整段样式表——全局 `* { outline: none; }`、`QWidget` 统一 `font-size: FS_BODY`、`QMainWindow/QDialog` 用 `bg`、`QToolTip` 用 `bg_input`+`border_strong`+`SP_XS/SP_SM`+`R_SM`、`QFrame#card` 用 `bg_panel`+`border`+`R_LG`、`QLabel#sectionTitle` 用 `FS_TITLE`（`:229-239`）。
- **常量同步表**：`_CONST_NAMES`（`:129-139`）是「调色板键 → 模块常量名」的唯一映射，`apply_theme` 据此循环写 `globals()`；注意它**只覆盖 19 个键**——`alt_row` / `image_bg` 不在表里（只被 QSS 直接消费，没有 `ALT_ROW`/`IMAGE_BG` 常量）。
- **输入控件高度算术**：`FIELD_CONTENT_H=30` + `FIELD_PAD_V=7` + border → `FIELD_H=46`；分组框内 `26 + 5*2 + 2 = 38`（`:172-177`）。Qt 样式表**不支持百分比长度**（`height: 100%` 被解析成 100px），所以分区高度只能写绝对像素，且内容高必须取偶数（`:156-171`）。

# 执行
```
启动 / 设置保存
  → apply_theme(app, mode)                       ui/theme.py:537
       resolve_mode(mode)                        :492-506
         mode=="system" → system_mode()           :502-503（:474-489，Qt6 styleHints().colorScheme()，拿不到回退 light）
         非法/空 → DEFAULT_MODE="light"           :126、:505（绝不抛错）
       pal = THEMES[name]                         :548
       for key, const in _CONST_NAMES.items():     :551-552
           globals()[const] = pal[key]            ← 自绘控件读到的模块属性
       QSS = qss(pal)                             :553（纯函数，:222）
         _asset_tag(palette)                      :215-219（仅 palette is DARK 取 dark 箭头）
         asset_url(...)                           :210-212（正斜杠 + 双引号，QSS 不吃反斜杠）
       app.setStyleSheet(QSS)                     :555（Qt 自动 re-polish 全部部件）
       _repaint_open_widgets(app)                 :519-534（topLevelWidgets + findChildren 逐个 update()，异常全吞）
  → 返回实际生效名（system 已解析为 light/dark）   :544
```
- `qss(palette)` 是**纯函数**（`:222`），`QSS` 全局变量只是 `qss(当前激活色板)` 的缓存；想预览另一套主题不必改全局态。
- `asset_path(name)`（`:188-207`）优先 `sys._MEIPASS`（PyInstaller onefile 解包目录 / onedir 的 `_internal`），源码运行回落 `ui/assets/<name>`；**文件缺失只 `log_warning` 不抛**（打包自检靠这条 WARNING 暴露漏进 datas 的资源）。
- 箭头资源 4 个固定文件：`chevron-down-light.svg`/`chevron-up-light.svg`/`chevron-down-dark.svg`/`chevron-up-dark.svg`（`ASSET_FILES`，`:184-185`），12×12 视窗，描边色 = 对应主题 `text_muted`，走 QSS 的 `::drop-down` / `::up-button` 子控件规则。

# 验证方式
```bash
# 门禁（不启 libtorrent、不联网、秒级；退出码 0 通过 / 1 违规 / 2 依赖异常）
.\.venv\Scripts\python.exe tests/theme_check.py
```
断言判据（`tests/theme_check.py:12-19`）：
- **R1**：`ui/*.py`（除 `theme.py`）零 hex 字面量——正则 `HEX_RE = re.compile(r"#[0-9a-fA-F]{3,8}\b")`（`:46`），词边界避免误吃 `#topBar` 这类 objectName；白名单 `ALLOW: set[str] = set()` **当前为空**（`:43`）。
- **R2**：`ui/*.py`（除 `theme.py`）零 `.setStyleSheet(` 调用——`CALL_RE = re.compile(r"\.setStyleSheet\s*\(")`（`:48`）；仅注释里提名字只 WARN 不 FAIL（`MENTION_RE`）。
- **R3**：`ui/theme.py` 导出 26 个约定 token（`REQUIRED_TOKENS`，`:52-60`）：18 个色常量 + `SP_XS..SP_XL` 5 个 + `R_SM..R_LG` 3 个。
- **R4**：`LIGHT`/`DARK` 键集一致且覆盖 17 个固定色键（`PALETTE_KEYS`，`:62-66`），两套 QSS 产出可辨，`apply_theme` 接受 `mode`。
- 通过输出 `=== 主题门禁：OK ===`（`:203`）；失败打印每条 `[FAIL]` 明细并以 1 退出。

补充的即时断言（不依赖 GUI，可粘贴）：
```bash
# 1) 两套色板键集必须完全相同，且 segment 是 4 元组
.\.venv\Scripts\python.exe -c "import ui.theme as t; a,b=set(t.LIGHT),set(t.DARK); print('键集一致' if a==b else ('差异',a^b)); print(len(a),'键')"
# 2) 别名是同一对象（不是拷贝）
.\.venv\Scripts\python.exe -c "import ui.theme as t; print(t.PALETTES is t.THEMES)"
# 3) 缺键必须抛 ValueError（自定义主题的唯一硬门槛）
.\.venv\Scripts\python.exe -c "import ui.theme as t; t.register_theme('bad', {'bg':'#000'})"   # 期望 ValueError: 调色板缺键
```
判据：① 输出 `键集一致` 且键数 = 21（17 固定 + 4 渲染扩展）；② 输出 `True`；③ 抛 `ValueError` 而非静默注册成功。

# 不适用条件
- **冻结包资源路径**：源码树里 `ui/assets/` 存在不代表打包后存在；onefile 必须把 4 个 svg 写进 spec 的 `datas`，否则箭头静默不显示（只剩 `asset_path` 的 WARNING）。
- **自定义主题的箭头档位**：`_asset_tag` 按**对象身份**判定（`palette is DARK`，`:219`），自定义板一律取 `"light"` 档雪佛龙；要第三套箭头必须同时扩 `ASSET_*` 与 `_asset_tag`。
- **`segment` 不是 hex**：它是 RGBA 元组，任何「扫 theme.py 找颜色串」的脚本不能拿它当 hex 处理。
- **百分比高度无效**：QSS 里写 `height: 50%` 等于 50px，别指望响应式；输入类分区高度必须等于 `FIELD_H`/`FIELD_H_GB`。
- **热切换不等价于重启**：`apply_theme` 只重建 QSS + 同步常量 + `update()`，不重建控件；把颜色写进 `__init__` 的局部变量的控件不会跟随。
- **不是运行时校验**：门禁 R1/R2 只扫 `ui/` 顶层目录下 `*.py`（`scan_sources`，`tests/theme_check.py:79-90`，`os.listdir(UI_DIR)` 非递归），`ui/assets/` 与子目录、`core/`、测试脚本里的 hex 完全不管。
- **不是色盲/对比度检查**：门禁只断言「键集一致 + 两套 QSS 产出可辨」，不校验 WCAG 对比度；`LIGHT["alt_row"]` 与面板底的可辨性靠注释约定（`:56` 记录了旧值 `#fafbfc` 对比过弱被换掉）。

## 复用速查
- 加一个新颜色：① 在 `LIGHT` 与 `DARK` **两处**同时加同名键（`:37`、`:60`）；② 若需模块常量，加进 `_CONST_NAMES`（`:129-139`）；③ 若门禁要覆盖，加进 `tests/theme_check.py` 的 `REQUIRED_TOKENS`/`PALETTE_KEYS`；④ `register_theme` 的缺键校验会自动把新键纳入要求集（`_REQUIRED_PALETTE_KEYS`，`:93`）。
- 给某个控件上局部样式：`setObjectName("xxx")`（如 `ui/gallery.py:30` 的 `thumbList`、`:40` 的 `imageViewer`），在 `qss()` 里加 `QWidget#xxx` 规则；错误态用动态属性 + 属性选择器（`#playerTitle[error="true"]`），**改完属性必须 `unpolish` + `polish`**（`ui/preview_player.py:222-232`）。
- 要画自定义图形：在 `paintEvent` 里 `import ui.theme as theme` 后读 `theme.X`，不要 from-import。
- 想知道当前主题：`active_mode()`（`:509`）、`current_palette()`（`:514`）。
- 新增一个自绘控件要跟主题：`paintEvent` 里读 `theme.<CONST>`；若常量不在 `_CONST_NAMES`（如 `alt_row`），只能 `theme.THEMES[theme.active_mode()]["alt_row"]` 取，别硬编码。
- 加箭头/图标资源：放 `ui/assets/`，名字写进 `ASSET_FILES`（`:184-185`），经 `asset_url()` 生成 `image: url("...")`，由 QSS 的 `::drop-down`/`::up-button` 引用——不要在 Python 里 `setIcon` 手拼路径。

## 陷阱
- **`PALETTES` 是别名不是副本**（`:124`）：`PALETTES["light"]["accent"] = ...` 会直接污染 `LIGHT` 与所有已注册引用，且门禁 R4 只在导入期检查一次。
- **重复注册静默失败**：`register_theme` 同名返回 `False` 而非抛错（`:113-116`），调用方若忽略返回值，会以为自定义主题生效了——实际仍是首次注册的那套。
- **`_asset_tag` 用身份比较**：传 `dict(DARK)` 的**拷贝**进去会落到 `"light"` 档（`palette is DARK` 为假，`:219`），深色界面出现浅色箭头。
- **`from ui.theme import SLIDER_SEGMENT` 是经典 bug**：导入期固化，热切换后分段颜色不变（`ui/preview_player.py:51-53` 的注释就是这条教训）。
- **hex 门禁会抓注释里的色值**：R1 扫的是整行文本，注释里写 `#ffffff` 也算违规（`HEX_RE` 无注释豁免），文档示例要写成 `#fff` 之外的形式或放进 `theme.py`。
- **`_repaint_open_widgets` 吞掉一切异常**（`:533-534`）：重绘失败不会报错，只会表现为「切主题后某个自绘控件颜色没变」。
