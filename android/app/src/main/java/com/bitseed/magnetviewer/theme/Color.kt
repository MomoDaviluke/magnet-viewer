package com.bitseed.magnetviewer.theme

import androidx.compose.ui.graphics.Color

/**
 * 浅色主题色板（保留桌面 `ui/theme.py` 18 个共享语义键，同时补全移动端分层与灵动渐变色）。
 */
object Pal {
  val bg = Color(0xFFF4F5F7) // 窗口底
  val panel = Color(0xFFFFFFFF) // 面板 / 卡片
  val bgInput = Color(0xFFFFFFFF) // 输入 / 下拉
  val bgHover = Color(0xFFEEF0F3) // 悬停
  val bgPressed = Color(0xFFE6E9EE) // 按下
  val bgSelected = Color(0xFFE7EFFD) // 选中行 / 主色 tonal 底
  val border = Color(0xFFE1E4E9) // 常规边框
  val borderStrong = Color(0xFFC9CFD8) // 分组 / 聚焦边框
  val text = Color(0xFF1F2328) // 主文字
  val textMuted = Color(0xFF5B6472) // 次级
  val textDim = Color(0xFF8A929F) // 三级
  val accent = Color(0xFF2563EB) // 主强调蓝
  val accentHover = Color(0xFF3B78F0)
  val accentPressed = Color(0xFF1D4FD7)
  val accentEnd = Color(0xFF06B6D4) // 渐变尾色（灵动进度条 / 英雄徽章）
  val ok = Color(0xFF1A7F47) // 完成 / 做种
  val warn = Color(0xFF9A6700) // 警告 / 限速
  val warnSoft = Color(0xFFFEF5E7) // 警告容器底
  val danger = Color(0xFFC0392B) // 失败
  val altRow = Color(0xFFF3F5F8) // 交替行 / 卡内嵌区

  val surfaceSunken = Color(0xFFEDF1F7) // 浅冷灰画布底，与纯白卡片拉出层次
  val tonalPressed = Color(0xFFD8E4FA)
  val dangerSoft = Color(0xFFFBEAE8)
  val dangerPressed = Color(0xFFA32C1F)
  val okSoft = Color(0xFFE9F4EE)
  val videoPlaceholder = Color(0xFFD0D4DA)
  val navBarBg = Color(0xFAFFFFFF)
}

/**
 * 独立深色主题色板（彻底重构：对齐桌面 DARK 深邃蓝黑层次 `#0F131A / #171D28`，
 * 告别旧版把浅色灰 `#5B6472` 当卡片底造成的发灰发脏观感）。
 */
object DarkPal {
  val bg = Color(0xFF0F131A) // 深邃暗夜底
  val surfaceSunken = Color(0xFF0B0E14) // 画布底
  val panel = Color(0xFF171D28) // 卡片层（清晰浮起于画布之上）
  val bgInput = Color(0xFF111620) // 输入框内凹底
  val bgHover = Color(0xFF1E2635)
  val bgPressed = Color(0xFF252F42)
  val bgSelected = Color(0xFF1A2D4F) // 选中/主色 tonal 暗蓝底
  val border = Color(0xFF263042) // 细描边
  val borderStrong = Color(0xFF3A4760)
  val text = Color(0xFFEDF2FA) // 清晰高对比主字
  val textMuted = Color(0xFF9AA7BD) // 次级信息
  val textDim = Color(0xFF69778F) // 三级提示
  val accent = Color(0xFF5B9DFF) // 暗夜亮蓝强调
  val accentHover = Color(0xFF7CB2FF)
  val accentPressed = Color(0xFF2D6CE0)
  val accentEnd = Color(0xFF22D3EE) // 暗夜霓虹青渐变尾色
  val tonalPressed = Color(0xFF223A64)
  val okSoft = Color(0xFF133325)
  val ok = Color(0xFF4ADE80)
  val warnSoft = Color(0xFF33260F)
  val warn = Color(0xFFFBBF24)
  val dangerSoft = Color(0xFF3B1B1E)
  val danger = Color(0xFFF87171)
  val dangerPressed = Color(0xFF5A272C)
  val altRow = Color(0xFF1E2533)
  val videoPlaceholder = Color(0xFF9AA3AE)
  val navBarBg = Color(0xFA141923)
}
