package com.bitseed.magnetviewer.ui.magnet

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bitseed.magnetviewer.R
import com.bitseed.magnetviewer.theme.AppIcons
import com.bitseed.magnetviewer.theme.LocalPal
import com.bitseed.magnetviewer.ui.components.ActionPill

/** 空态引导页：渐变磁铁徽章 + 极简中文引导 + 添加/示例快捷入口。 */
@Composable
fun EmptyState(
  onSample: () -> Unit = {},
  onAddClick: (() -> Unit)? = null,
  sampleLabel: String = stringResource(R.string.sample_magnet),
) {
  val pal = LocalPal.current
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 24.dp, vertical = 56.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    Box(
      modifier = Modifier
        .size(88.dp)
        .clip(CircleShape)
        .background(
          Brush.linearGradient(
            listOf(pal.accent.copy(alpha = 0.16f), pal.accentEnd.copy(alpha = 0.18f)),
          ),
        ),
      contentAlignment = Alignment.Center,
    ) {
      Box(
        modifier = Modifier
          .size(62.dp)
          .clip(CircleShape)
          .background(Brush.linearGradient(listOf(pal.accent, pal.accentEnd))),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = AppIcons.Magnet,
          contentDescription = null,
          tint = Color.White,
          modifier = Modifier.size(30.dp),
        )
      }
    }
    Spacer(Modifier.height(22.dp))
    Text(
      text = stringResource(R.string.empty_title),
      style = MaterialTheme.typography.titleLarge,
      color = pal.text,
      fontWeight = FontWeight.Bold,
    )
    Spacer(Modifier.height(8.dp))
    Text(
      text = "支持磁力链与本地种子文件\n先看清单、点视频边下边播、按需勾选下载",
      style = MaterialTheme.typography.bodySmall,
      color = pal.textMuted,
      textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(24.dp))
    if (onAddClick != null) {
      ActionPill(
        label = "添加磁力链 / 种子",
        icon = AppIcons.Add,
        onClick = onAddClick,
        primary = true,
      )
      Spacer(Modifier.height(10.dp))
    }
    ActionPill(
      label = sampleLabel,
      icon = AppIcons.Bolt,
      onClick = onSample,
      outlined = true,
    )
  }
}
