package com.bitseed.magnetviewer.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitseed.magnetviewer.core.states.STATE_COMPLETED
import com.bitseed.magnetviewer.core.states.STATE_DOWNLOADING
import com.bitseed.magnetviewer.core.states.STATE_FAILED
import com.bitseed.magnetviewer.core.states.STATE_META_FETCH
import com.bitseed.magnetviewer.core.states.STATE_PAUSED
import com.bitseed.magnetviewer.core.states.STATE_QUEUED
import com.bitseed.magnetviewer.core.states.STATE_READY
import com.bitseed.magnetviewer.core.states.STATE_SEEDING
import com.bitseed.magnetviewer.core.states.STATE_STOPPED
import com.bitseed.magnetviewer.core.states.STATE_VALIDATE
import com.bitseed.magnetviewer.theme.LocalPal
import com.bitseed.magnetviewer.theme.LocalShapes

/** 任务状态的中文友好文案映射（复用 TaskStates 常量，全界面绝不裸露英文枚举）。 */
fun statusLabelZh(state: String): String =
  when (state.uppercase()) {
    STATE_DOWNLOADING -> "下载中"
    STATE_META_FETCH -> "解析中"
    STATE_QUEUED -> "排队中"
    STATE_VALIDATE -> "校验中"
    STATE_PAUSED -> "已暂停"
    STATE_COMPLETED -> "已完成"
    STATE_STOPPED -> "已停止"
    STATE_FAILED -> "失败"
    STATE_SEEDING -> "做种中"
    STATE_READY -> "已就绪"
    else -> state.ifBlank { "处理中" }
  }

/** 是否为活跃态（渲染灵动呼吸光点 + 渐变进度条）。 */
fun isActiveTaskState(state: String): Boolean =
  when (state.uppercase()) {
    STATE_DOWNLOADING, STATE_META_FETCH, STATE_VALIDATE, STATE_SEEDING -> true
    else -> false
  }

/** 带呼吸光点的中文状态徽章。 */
@Composable
fun LiveStatusChip(state: String, modifier: Modifier = Modifier) {
  val pal = LocalPal.current
  val shapes = LocalShapes.current
  val upper = state.uppercase()
  val active = isActiveTaskState(upper)
  val (bg, fg) =
    when (upper) {
      STATE_DOWNLOADING, STATE_META_FETCH, STATE_VALIDATE -> pal.bgSelected to pal.accent
      STATE_COMPLETED, STATE_SEEDING, STATE_READY -> pal.okSoft to pal.ok
      STATE_FAILED -> pal.dangerSoft to pal.danger
      STATE_PAUSED, STATE_STOPPED, STATE_QUEUED -> pal.altRow to pal.textMuted
      else -> pal.altRow to pal.textMuted
    }

  val pulseAlpha =
    if (active) {
      val transition = rememberInfiniteTransition(label = "status-pulse")
      transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
          animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
          repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse-dot",
      ).value
    } else {
      1f
    }

  Row(
    modifier = modifier
      .clip(shapes.shapeChip)
      .background(bg)
      .padding(horizontal = 10.dp, vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(5.dp),
  ) {
    if (active) {
      Box(
        modifier = Modifier
          .size(6.dp)
          .alpha(pulseAlpha)
          .clip(CircleShape)
          .background(fg),
      )
    }
    Text(
      text = statusLabelZh(state),
      style = MaterialTheme.typography.labelMedium,
      color = fg,
      fontWeight = FontWeight.SemiBold,
      maxLines = 1,
    )
  }
}

/** 灵动平滑渐变进度条（支持弹簧过渡 + 完成态自动切翠绿）。 */
@Composable
fun FluidProgressBar(
  fraction: Float,
  completed: Boolean = false,
  failed: Boolean = false,
  height: Dp = 7.dp,
  modifier: Modifier = Modifier,
) {
  val pal = LocalPal.current
  val shapes = LocalShapes.current
  val animated by animateFloatAsState(
    targetValue = fraction.coerceIn(0f, 1f),
    animationSpec = spring(stiffness = Spring.StiffnessLow, dampingRatio = Spring.DampingRatioNoBouncy),
    label = "progress-fill",
  )
  val brush =
    when {
      failed -> Brush.horizontalGradient(listOf(pal.danger, pal.danger))
      completed -> Brush.horizontalGradient(listOf(pal.ok, pal.ok))
      else -> Brush.horizontalGradient(listOf(pal.accent, pal.accentEnd))
    }

  Box(
    modifier = modifier
      .fillMaxWidth()
      .height(height)
      .clip(shapes.shapeChip)
      .background(pal.altRow),
  ) {
    if (animated > 0.002f) {
      Box(
        modifier = Modifier
          .fillMaxHeight()
          .fillMaxWidth(animated)
          .clip(shapes.shapeChip)
          .background(brush),
      )
    }
  }
}

/** 统一现代质感卡片容器（清晰圆角 + 1dp 细描边，浅色白卡/深色暗蓝卡层次分明）。 */
@Composable
fun SurfaceCard(
  modifier: Modifier = Modifier,
  highlighted: Boolean = false,
  padding: Dp = 16.dp,
  content: @Composable ColumnScope.() -> Unit,
) {
  val pal = LocalPal.current
  val shapes = LocalShapes.current
  Column(
    modifier = modifier
      .fillMaxWidth()
      .clip(shapes.shapeCard)
      .background(pal.panel)
      .border(
        width = if (highlighted) 1.5.dp else 1.dp,
        color = if (highlighted) pal.accent.copy(alpha = 0.7f) else pal.border,
        shape = shapes.shapeCard,
      )
      .padding(padding),
    content = content,
  )
}

/** 柔和色底圆形/圆角图标徽章。 */
@Composable
fun TintedIconBadge(
  icon: ImageVector,
  tint: Color,
  background: Color,
  size: Dp = 40.dp,
  iconSize: Dp = 20.dp,
  modifier: Modifier = Modifier,
) {
  val shapes = LocalShapes.current
  Box(
    modifier = modifier
      .size(size)
      .clip(shapes.shapeButton)
      .background(background),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint = tint,
      modifier = Modifier.size(iconSize),
    )
  }
}

/** 轻盈胶囊操作按钮（支持图标 + 短文案，主操作 / 柔和 tonal / 描边 / 危险四档）。 */
@Composable
fun ActionPill(
  label: String,
  icon: ImageVector? = null,
  onClick: () -> Unit,
  enabled: Boolean = true,
  primary: Boolean = false,
  danger: Boolean = false,
  outlined: Boolean = false,
  modifier: Modifier = Modifier,
) {
  val pal = LocalPal.current
  val shapes = LocalShapes.current
  val bg =
    when {
      !enabled -> pal.altRow
      primary -> pal.accent
      danger -> pal.dangerSoft
      outlined -> Color.Transparent
      else -> pal.bgSelected
    }
  val fg =
    when {
      !enabled -> pal.textDim
      primary -> Color.White
      danger -> pal.danger
      outlined -> pal.text
      else -> pal.accent
    }
  val borderColor =
    when {
      !enabled -> pal.border
      outlined -> pal.borderStrong
      else -> Color.Transparent
    }

  Row(
    modifier = modifier
      .clip(shapes.shapeButton)
      .background(bg)
      .then(if (borderColor != Color.Transparent) Modifier.border(1.dp, borderColor, shapes.shapeButton) else Modifier)
      .clickable(enabled = enabled, onClick = onClick)
      .padding(horizontal = 14.dp, vertical = 9.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.Center,
  ) {
    if (icon != null) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = fg,
        modifier = Modifier.size(16.dp),
      )
      Spacer(Modifier.width(6.dp))
    }
    Text(
      text = label,
      style = MaterialTheme.typography.bodySmall,
      color = fg,
      fontWeight = FontWeight.SemiBold,
      maxLines = 1,
    )
  }
}
