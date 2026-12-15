package com.bitseed.magnetviewer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitseed.magnetviewer.theme.AppIcons
import com.bitseed.magnetviewer.theme.LocalPal
import com.bitseed.magnetviewer.theme.LocalShapes

/**
 * 删除确认底部 Sheet（保持 [DeleteConfirmLogic.ORDER] 固定顺序与默认安全档「保留数据」）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeleteConfirmSheet(
  taskName: String,
  onConfirm: (deleteData: Boolean?) -> Unit,
  onDismiss: () -> Unit,
) {
  val pal = LocalPal.current
  val shapes = LocalShapes.current
  var choice by remember { mutableStateOf<DeleteConfirmLogic.Choice?>(DeleteConfirmLogic.Choice.KEEP) }

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    containerColor = pal.panel,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 20.dp)
        .padding(bottom = 28.dp),
    ) {
      Text("移除任务", style = MaterialTheme.typography.titleMedium, color = pal.text)
      Spacer(Modifier.height(4.dp))
      Text(
        text = taskName,
        style = MaterialTheme.typography.bodySmall,
        color = pal.textMuted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Spacer(Modifier.height(18.dp))
      val ordered = DeleteConfirmLogic.ORDER
      ordered.forEachIndexed { i, c ->
        val dangerous = DeleteConfirmLogic.isDangerous(c)
        val selected = choice == c
        val label = if (c == DeleteConfirmLogic.Choice.KEEP) "仅移出列表（保留已下载数据）" else "彻底移除并删除本地数据"
        val sub = if (c == DeleteConfirmLogic.Choice.KEEP) "文件仍保留在磁盘中，随时可重新解析复用" else "此操作不可恢复，将释放该任务占用的存储空间"
        val bg = if (dangerous) pal.dangerSoft else pal.altRow
        val fg = if (dangerous) pal.danger else pal.text
        val borderColor = when {
          selected && dangerous -> pal.danger
          selected -> pal.accent
          else -> pal.border
        }
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clip(shapes.shapeButton)
            .background(bg)
            .border(if (selected) 1.5.dp else 1.dp, borderColor, shapes.shapeButton)
            .clickable { choice = c }
            .padding(horizontal = 14.dp, vertical = 14.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = fg, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text(sub, style = MaterialTheme.typography.labelMedium, color = if (dangerous) pal.danger.copy(alpha = 0.8f) else pal.textMuted)
          }
          if (selected) {
            Spacer(Modifier.width(10.dp))
            Icon(AppIcons.Check, contentDescription = null, tint = if (dangerous) pal.danger else pal.accent, modifier = Modifier.size(18.dp))
          }
        }
        if (i < ordered.size - 1) Spacer(Modifier.height(DeleteConfirmLogic.GAP_DP.dp))
      }
      Spacer(Modifier.height(20.dp))
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        ActionPill(
          label = "取消",
          onClick = { onConfirm(null); onDismiss() },
          outlined = true,
          modifier = Modifier.weight(1f),
        )
        val isDangerChoice = choice == DeleteConfirmLogic.Choice.DELETE
        ActionPill(
          label = "确认移除",
          icon = AppIcons.Delete,
          onClick = { onConfirm(DeleteConfirmLogic.confirm(choice)); onDismiss() },
          primary = !isDangerChoice,
          danger = isDangerChoice,
          modifier = Modifier.weight(1f),
        )
      }
    }
  }
}
