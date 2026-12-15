package com.bitseed.magnetviewer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitseed.magnetviewer.theme.AppIcons
import com.bitseed.magnetviewer.theme.LocalPal
import com.bitseed.magnetviewer.theme.LocalShapes

/** 下载停滞提示横幅（柔和琥珀底 + 矢量警告图标）。 */
@Composable
fun StallBanner(note: String?) {
  if (note.isNullOrEmpty()) return
  val pal = LocalPal.current
  val shapes = LocalShapes.current
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(shapes.shapeButton)
      .background(pal.warnSoft)
      .border(1.dp, pal.warn.copy(alpha = 0.35f), shapes.shapeButton)
      .padding(horizontal = 14.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
      imageVector = AppIcons.Warning,
      contentDescription = null,
      tint = pal.warn,
      modifier = Modifier.size(18.dp),
    )
    Spacer(Modifier.width(10.dp))
    Text(
      text = note,
      style = MaterialTheme.typography.bodySmall,
      color = pal.text,
      fontWeight = FontWeight.Medium,
      maxLines = 2,
    )
  }
}
