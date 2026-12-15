package com.bitseed.magnetviewer.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.bitseed.magnetviewer.data.THEME_LIGHT
import com.bitseed.magnetviewer.data.isDarkTheme

/**
 * 统一语义色板（浅色 [Palette.Light] + 独立深邃暗夜色 [Palette.Dark]）。
 */
data class Palette(
  val bg: Color,
  val panel: Color,
  val bgInput: Color,
  val bgHover: Color,
  val bgPressed: Color,
  val bgSelected: Color,
  val border: Color,
  val borderStrong: Color,
  val text: Color,
  val textMuted: Color,
  val textDim: Color,
  val accent: Color,
  val accentHover: Color,
  val accentPressed: Color,
  val ok: Color,
  val warn: Color,
  val danger: Color,
  val altRow: Color,
  val surfaceSunken: Color,
  val tonalPressed: Color,
  val dangerSoft: Color,
  val dangerPressed: Color,
  val okSoft: Color,
  val videoPlaceholder: Color,
  // 翻新扩展色：渐变尾色 / 警告容器底 / 导航栏底 / 深浅标志
  val accentEnd: Color = Pal.accentEnd,
  val warnSoft: Color = Pal.warnSoft,
  val navBarBg: Color = Pal.navBarBg,
  val isDark: Boolean = false,
) {
  companion object {
    val Light =
      Palette(
        bg = Pal.bg,
        panel = Pal.panel,
        bgInput = Pal.bgInput,
        bgHover = Pal.bgHover,
        bgPressed = Pal.bgPressed,
        bgSelected = Pal.bgSelected,
        border = Pal.border,
        borderStrong = Pal.borderStrong,
        text = Pal.text,
        textMuted = Pal.textMuted,
        textDim = Pal.textDim,
        accent = Pal.accent,
        accentHover = Pal.accentHover,
        accentPressed = Pal.accentPressed,
        ok = Pal.ok,
        warn = Pal.warn,
        danger = Pal.danger,
        altRow = Pal.altRow,
        surfaceSunken = Pal.surfaceSunken,
        tonalPressed = Pal.tonalPressed,
        dangerSoft = Pal.dangerSoft,
        dangerPressed = Pal.dangerPressed,
        okSoft = Pal.okSoft,
        videoPlaceholder = Pal.videoPlaceholder,
        accentEnd = Pal.accentEnd,
        warnSoft = Pal.warnSoft,
        navBarBg = Pal.navBarBg,
        isDark = false,
      )

    val Dark =
      Palette(
        bg = DarkPal.bg,
        panel = DarkPal.panel,
        bgInput = DarkPal.bgInput,
        bgHover = DarkPal.bgHover,
        bgPressed = DarkPal.bgPressed,
        bgSelected = DarkPal.bgSelected,
        border = DarkPal.border,
        borderStrong = DarkPal.borderStrong,
        text = DarkPal.text,
        textMuted = DarkPal.textMuted,
        textDim = DarkPal.textDim,
        accent = DarkPal.accent,
        accentHover = DarkPal.accentHover,
        accentPressed = DarkPal.accentPressed,
        ok = DarkPal.ok,
        warn = DarkPal.warn,
        danger = DarkPal.danger,
        altRow = DarkPal.altRow,
        surfaceSunken = DarkPal.surfaceSunken,
        tonalPressed = DarkPal.tonalPressed,
        dangerSoft = DarkPal.dangerSoft,
        dangerPressed = DarkPal.dangerPressed,
        okSoft = DarkPal.okSoft,
        videoPlaceholder = DarkPal.videoPlaceholder,
        accentEnd = DarkPal.accentEnd,
        warnSoft = DarkPal.warnSoft,
        navBarBg = DarkPal.navBarBg,
        isDark = true,
      )
  }
}

val LocalPal = staticCompositionLocalOf { Palette.Light }

data class UiShapes(
  val shapeCard: Shape = RoundedCornerShape(18.dp),
  val shapeButton: Shape = RoundedCornerShape(12.dp),
  val shapeChip: Shape = CircleShape,
  val shapeInput: Shape = RoundedCornerShape(14.dp),
)

val LocalShapes = staticCompositionLocalOf { UiShapes() }

private val LightColors =
  lightColorScheme(
    primary = Pal.accent,
    onPrimary = Color.White,
    primaryContainer = Pal.bgSelected,
    onPrimaryContainer = Pal.accent,
    secondary = Pal.textMuted,
    onSecondary = Color.White,
    background = Pal.surfaceSunken,
    onBackground = Pal.text,
    surface = Pal.panel,
    onSurface = Pal.text,
    surfaceVariant = Pal.altRow,
    onSurfaceVariant = Pal.textMuted,
    outline = Pal.border,
    outlineVariant = Pal.borderStrong,
    error = Pal.danger,
    onError = Color.White,
  )

private val DarkColors =
  darkColorScheme(
    primary = DarkPal.accent,
    onPrimary = DarkPal.bg,
    primaryContainer = DarkPal.bgSelected,
    onPrimaryContainer = DarkPal.accentHover,
    secondary = DarkPal.textMuted,
    onSecondary = DarkPal.bg,
    background = DarkPal.surfaceSunken,
    onBackground = DarkPal.text,
    surface = DarkPal.panel,
    onSurface = DarkPal.text,
    surfaceVariant = DarkPal.altRow,
    onSurfaceVariant = DarkPal.textMuted,
    outline = DarkPal.border,
    outlineVariant = DarkPal.borderStrong,
    error = DarkPal.danger,
    onError = DarkPal.bg,
  )

@Composable
fun MagnetViewerTheme(themeMode: String = THEME_LIGHT, content: @Composable () -> Unit) {
  val dark = isDarkTheme(themeMode, isSystemInDarkTheme())
  val view = LocalView.current
  if (!view.isInEditMode) {
    SideEffect {
      val window = (view.context as? Activity)?.window
      if (window != null) {
        val ctrl = WindowCompat.getInsetsController(window, view)
        ctrl.isAppearanceLightStatusBars = !dark
        ctrl.isAppearanceLightNavigationBars = !dark
      }
    }
  }
  CompositionLocalProvider(
    LocalPal provides if (dark) Palette.Dark else Palette.Light,
    LocalShapes provides UiShapes(),
    LocalSpacing provides Spacing(),
  ) {
    MaterialTheme(
      colorScheme = if (dark) DarkColors else LightColors,
      typography = Typography,
      content = content,
    )
  }
}
