# 15 设置项与生效时机

> 知识单元 ID: magnet-viewer-15-ui-settings-effects ｜ 层: knowledge ｜ 证据: `ui/settings_dialog.py:145-165`、`ui/settings_dialog.py:158-162`、`ui/settings_dialog.py:226-239`、`ui/settings_dialog.py:247-312`、`ui/settings_dialog.py:320-361`、`ui/settings_dialog.py:369-398`、`ui/settings_dialog.py:404-418`、`ui/settings_dialog.py:460-492`、`ui/settings_dialog.py:494-537`、`core/config.py:41`、`core/config.py:84`、`core/config.py:147-168`、`core/secretbox.py`

# 功能名
**一个模态设置对话框 + 一条 `QSettings` 持久化链**：四组设置（界面 / 网络 / 缓存 / 下载）在 `_save()` 里统一 `cfg.set()` 落盘；每条设置的生效时机分四档——保存即生效、需重启、下次切换预览文件、下次关闭预览。密码类字段经 `core/secretbox.py`（Windows DPAPI）加密后入注册表，明文不落盘。

# 生效条件
- 生效时机只有四档，界面里逐条标注（`ui/settings_dialog.py:158-162` 原文口径）：
  1. **保存后立即生效**：代理（类型/主机/端口/账号/密码/peer）、元数据超时、限速、日志开关、界面主题。
  2. **需重启**：缓存目录、默认下载目录、并发数（以及监听端口——「该值在会话启动时固定，修改后需重启程序生效」，`:296-302`）。
  3. **下次切换预览文件时生效**：预览缓存上限（`:340-347`）。
  4. **下次关闭预览时生效**：预览缓存模式 convert/hold（`:350-361`）。
- 落盘位置：`QSettings("Bitseed", "MagnetViewer")`（`core/config.py:150`）→ Windows 注册表 `HKEY_CURRENT_USER\Software\Bitseed\MagnetViewer`。
- 密码字段必须经 `core/secretbox.py`（Windows DPAPI）加解密（`core/config.py:162`、`:165-168`），注册表里不得出现明文；解密失败要能回退空串而不是抛异常炸启动。
- 类型映射（Qt6）：bool 存 `REG_SZ` 的 `"true"`/`"false"`，int 存 `REG_DWORD`；`cfg.get()` 的 bool 判定必须先于 int（`core/config.py:84` 注释「bool 必须先判：bool 是 int 子类」）。
- 主题项取值必须落在 `THEME_MODES = ("light","dark","system")`（`ui/theme.py:125`），下拉用 `findData` 定位、非法值回退 `index 0`（`:226-231`）；保存时 `mode = self.theme.currentData() or "light"` 兜底（`:534-536`）。

# 子功能
- **对话框骨架**：`__init__(cfg, cache_dir, on_clear_cache, keep_dirs_get)`（`:145-155`），`setMinimumWidth(600)`；`_build_groups()` 建四组 `(g_ui, g_net, g_cache, g_dl)`（`:156`）；内容装进 `QScrollArea`（`:182-184`）并 `_fit_height`（`:437-444`）——屏幕可用高的 `0.92`，下限 `360`。
- **界面组**：主题 `QComboBox` 遍历 `THEME_MODES` + `findData` + 非法回退（`:226-231`），tooltip 三档说明（`:232-236`），行标题「界面主题」+ note「保存后立即生效」（`:237-239`）。
- **网络组**：代理类型下拉（`:247-253`）；主机/端口（端口 `1..65535`，`:256-263`）；账号/密码（`EchoMode.Password`，`:265-271`）；peer 代理开关（`:273-275`）；`currentIndexChanged → _sync_proxy_state`（`:278`），`_sync_proxy_state` 用 `currentData() != "none"` 才启用其余五控件（`:409-418`）；元数据超时 `QSpinBox range(30, 600)` 秒（`:280-284`）；端口映射（tooltip 写明保存立即生效，`:287-294`）；监听端口（会话启动时固定，需重启，`:296-302`）；额外 tracker（「下次添加任务时生效」，`:304-312`）。
- **缓存组**：缓存目录输入框 + 浏览按钮，placeholder「留空 = 系统临时目录/magnet_viewer_cache（重启生效）」（`:320-325`）；退出时清理开关（`:327-329`）；预览缓存上限 `QSpinBox range(0, 1048576)` MB + `setSpecialValueText("不限制")`，tooltip「切换预览文件时生效」（`:340-347`）；缓存模式 `QComboBox`（`PREVIEW_CACHE_MODES`，convert=继续缓存 / hold=即暂停，「下次关闭预览时生效」，`:350-361`）。
- **下载组**：并发数 `QSpinBox range(1, 16)`（`:369-372`）；限速 `QSpinBox range(0, 1048576)` KB/s + `setSpecialValueText("不限")`（`:374-379`）；默认下载目录（placeholder「留空 = 缓存目录/downloads」，`:381-386`）；下载完继续做种开关（`:388-390`）；日志开关 tooltip 写明路径 `%TEMP%\magnet_viewer_logs\magnet-viewer.log`、单文件 `1 MB`、保留 `3` 份、开关保存后立即生效（`:392-398`）。
- **立即清理缓存**：按钮「立即清理缓存」（`:164-165`）→ `_clear_cache`（`:460-492`）先过 `guard_ok_for_cleanup` + `CACHE_MARKER` 拒绝非受管目录，再 `clear_cache_contents(target, keep_dirs=keep)`——P0-1 历史缺陷是曾误删 `downloads/`。

# 执行
```
打开设置：MainWindow._open_settings                    ui/main_window.py:317-330
  → 停机守卫 → SettingsDialog(cfg, cache_dir, on_clear_cache, keep_dirs_get).exec()
  → 返回 Accepted 才 apply_proxy / apply_metadata_timeout / apply_rate_limit
    / apply_port_mapping / logutil.set_enabled
保存：_save()                                          ui/settings_dialog.py:494-537
  ├ 代理类型选了但主机为空 → QMessageBox 拒绝保存        :494-520 区间内
  ├ ensure_cache_dir(cache_dir) 校验
  ├ 连写 20 条 cfg.set(key, value)                      :520-533
  └ mode = self.theme.currentData() or "light"
     cfg.set("ui_theme", mode)                          :534-535
     apply_theme(QApplication.instance(), str(mode))     :536  ← 主题立即生效
     self.accept()                                      :537
持久化：AppConfig.set → QSettings(...).setValue          core/config.py:165-168
  └ 密码字段先 secretbox.protect（DPAPI），读时 protect→unprotect  :162
```
确切常量/阈值：对话框最小宽 `600`（`:152`）；`_fit_height` 取屏幕可用高 `0.92`、下限 `360`（`:437-444`）；元数据超时 `30..600` 秒（`:280-284`）；监听/代理端口 `1..65535`（`:256-263`）；预览缓存上限 `0..1048576` MB，`0` 显示「不限制」（`:340-347`）；并发数 `1..16`（`:369-372`）；限速 `0..1048576` KB/s，`0` 显示「不限」（`:374-379`）；日志单文件 `1 MB` 保留 `3` 份（`:392-398`）；缓存目录留空 → 系统临时目录下 `magnet_viewer_cache`（`:322`）；下载目录留空 → 缓存目录下 `downloads`（`:381-386`）。

# 验证方式
```bash
# 1) 注册表落盘与类型（Windows；期望 bool 为 REG_SZ、int 为 REG_DWORD）
reg query "HKCU\Software\Bitseed\MagnetViewer"
# 2) 密码不得明文：搜注册表值里是否出现明文口令
reg query "HKCU\Software\Bitseed\MagnetViewer" /s | findstr /i "<你的测试口令>"
# 3) 配置层自检（DPAPI 往返 + bool/int 判定顺序）
.\.venv\Scripts\python.exe -c "from core.config import AppConfig; c=AppConfig(); c.set('probe_pw','secret123'); print(repr(c.get('probe_pw'))); print(c.get('logging_enabled'))"
# 4) 设置对话框特征回归
.\.venv\Scripts\python.exe tests\gui_feature_test.py
```
判据：① `reg query` 能列出键，`logging_enabled` 类值为字符串 `"true"`/`"false"`（`REG_SZ`），数值项如 `metadata_timeout` 为 `REG_DWORD`；② `findstr` 无输出（零明文命中）——有输出即 DPAPI 未生效；③ 第 3 条打印 `'secret123'`（往返解密正确）且 bool 打印为 `True`/`False` 而非 `1`/`0`；④ `gui_feature_test` 全绿。

# 不适用条件
- **「保存后立即生效」不等于所有控件都热生效**：只有代理/超时/限速/日志/主题这五类；并发数、缓存目录、默认下载目录、监听端口改了要重启（`:158-162`、`:296-302`）。别指望保存后并发数立刻变。
- **预览缓存上限与模式有延迟**：上限「下次切换预览文件时」才读，模式「下次关闭预览时」才读（`:340-361`）——当前正在播放的预览不受新上限约束。
- **缓存目录留空不是「不缓存」**：是回落到系统临时目录下的 `magnet_viewer_cache`（`:322`），且重启才生效。
- **`cfg.set` 不做校验**：范围/合法性校验都在 UI 控件层（`QSpinBox` 的 `range`、`_save` 里的主机非空检查），直接调 `cfg.set` 可以写入越界值。
- **主题名越界不报错**：`resolve_mode` 对未注册名回落 `DEFAULT_MODE`（`ui/theme.py:492-506`），写错主题名只会静默变浅色。
- **DPAPI 是用户级加密**：同一台机器换 Windows 用户后旧密文解不开，属预期行为，不是 bug。

## 复用速查
- 加一个设置项：① 控件加进对应 `_group_*`，行标题走 `_add_row`；② `_save()` 里加一条 `cfg.set`（现有 20 条之后顺延，`:520-533`）；③ 判断它属四档中的哪一档，写进 `:158-162` 的提示文案；④ 若是密码类，`core/config.py` 的 `set/get` 里挂 `secretbox.protect/unprotect`。
- 让设置热生效：在 `MainWindow._open_settings` 的 `exec() == Accepted` 分支里调对应 `session.apply_*`，不要在对话框内部直接改运行时对象。
- 要读缓存目录/下载目录：统一走 `core.models.disk_root(cache_dir, save_subdir)`，别手拼。
- 清理缓存的入口：`_clear_cache`（`:460-492`）已有受管标记守卫，新入口必须复用，别新写 `rmtree`。

## 陷阱
- **bool 必须先判再判 int**（`core/config.py:84`）：`bool` 是 `int` 子类，先判 int 会把 `True` 读成 `1`。
- **Qt6 的 bool 落注册表是 `REG_SZ`**：`"true"`/`"false"` 字符串，用 `reg query` 时别按 `REG_DWORD` 找。
- **`_save` 里代理主机为空要拒绝**：选了代理类型但不填主机，直接保存会让后续解析全失败（`:494-520` 区间的 `QMessageBox` 分支）。
- **主题要「先落配置再切主题」**：`cfg.set("ui_theme", mode)` 在 `apply_theme` 之前（`:534-536`），切主题抛异常也不会丢用户选择。
- **`_sync_proxy_state` 用 `currentData()` 而非 `currentIndex()`**：索引顺序变了不会误判，但新增代理类型必须补 `data`（`:409-418`）。
- **清理缓存必须过受管标记**：`guard_ok_for_cleanup` + `CACHE_MARKER` 双守卫缺一即可能误删用户数据（P0-1 事故，`:460-492`）。
- **`_fit_height` 有下限 360**：小屏（可用高 × 0.92 < 360）时会超出屏幕，滚动区仍然可用但底部按钮可能被挤。
- **日志开关立即生效但旧日志不迁移**：改开关只影响新写入，`%TEMP%\magnet_viewer_logs` 下已有文件不会删（`:392-398`）。
- **`cfg.set` 不检查 `QSettings.status()`，写失败是静默的**：`core/config.py:165-170` 只做 `setValue` + `sync()`，无返回值/无异常。实测在受限令牌或注册表不可写的环境里 `status()` 变成 `Status.AccessError`，`set` 看似成功、随后 `get` 拿回旧值——表现为「改了设置没反应」。要确认落盘请显式 `reg query` 或断言 `cfg.q.status() == QSettings.Status.NoError`。
- **`clear_cache_on_exit` 这类开关的测试依赖真实注册表写**：`tests/close_lag_test.py` §C 用 `cfg.set("clear_cache_on_exit", True)` 打开开关（`:280`），写失败则 `_shutdown_worker` 走 `exit_clear=False` 分支，清理替身 0 次调用、keep 快照为 `None`——这是环境问题不是逻辑缺陷，排查时先看 `status()`。
