package com.bitseed.magnetviewer.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import com.bitseed.magnetviewer.core.states.STATE_DOWNLOADING
import com.bitseed.magnetviewer.core.states.STATE_META_FETCH
import com.bitseed.magnetviewer.core.states.STATE_VALIDATE
import com.bitseed.magnetviewer.theme.AppIcons
import com.bitseed.magnetviewer.theme.LocalPal
import com.bitseed.magnetviewer.theme.LocalShapes
import com.bitseed.magnetviewer.ui.magnet.TaskRow

/**
 * 现代任务卡片（已清死参、修真实重试与统一 `isDownload` 口径）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskCard(
  row: TaskRow,
  onFocus: (String) -> Unit = {},
  onRetry: (String) -> Unit = onFocus,
  onPause: (String) -> Unit = {},
  onResume: (String) -> Unit = {},
  onPromote: (String) -> Unit = {},
  onRemove: (String) -> Unit = {},
  onPriority: (String, Int) -> Unit = { _, _ -> },
) {
  val pal = LocalPal.current
  val shapes = LocalShapes.current
  val upper = row.state.uppercase()
  val failed = TaskCardLogic.isFailed(row.state)
  val completed = upper == TaskCardLogic.COMPLETED
  val downloading = upper == STATE_DOWNLOADING || upper == STATE_META_FETCH || upper == STATE_VALIDATE
  val percentText = TaskCardLogic.percentText(row)
  var menuOpen by remember { mutableStateOf(false) }

  SurfaceCard(
    highlighted = row.focused,
    modifier = Modifier.clickable { onFocus(row.infoHash) },
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      TintedIconBadge(
        icon = if (completed) AppIcons.Check else if (failed) AppIcons.Warning else AppIcons.Magnet,
        tint = when {
          completed -> pal.ok
          failed -> pal.danger
          else -> pal.accent
        },
        background = when {
          completed -> pal.okSoft
          failed -> pal.dangerSoft
          else -> pal.bgSelected
        },
        size = 38.dp,
        iconSize = 19.dp,
      )
      Spacer(Modifier.width(12.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = row.name.ifBlank { "正在解析磁力资源…" },
          style = MaterialTheme.typography.titleMedium,
          color = pal.text,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(3.dp))
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          LiveStatusChip(state = row.state)
          if (row.rateText.isNotEmpty() && downloading) {
            Text(
              text = row.rateText,
              style = MaterialTheme.typography.labelMedium,
              color = pal.accent,
              fontWeight = FontWeight.SemiBold,
              maxLines = 1,
            )
          } else if (row.priority > 0) {
            Text(
              text = "优先级 P${row.priority}",
              style = MaterialTheme.typography.labelMedium,
              color = pal.textDim,
            )
          }
        }
      }
      IconButton(
        onClick = { menuOpen = true },
        modifier = Modifier.size(36.dp),
      ) {
        Icon(
          imageVector = AppIcons.MoreVert,
          contentDescription = "更多操作",
          tint = pal.textMuted,
          modifier = Modifier.size(20.dp),
        )
      }
    }

    Spacer(Modifier.height(14.dp))
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.Bottom,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      if (percentText.isNotEmpty()) {
        Text(
          text = percentText,
          style = MaterialTheme.typography.titleLarge,
          color = if (completed) pal.ok else pal.text,
          fontWeight = FontWeight.Bold,
        )
      } else {
        Text(
          text = if (upper == STATE_META_FETCH) "等待节点响应…" else "仅解析清单",
          style = MaterialTheme.typography.bodySmall,
          color = pal.textMuted,
        )
      }
      Text(
        text = "${row.downloadedText} / ${row.totalSizeText}",
        style = MaterialTheme.typography.bodySmall,
        color = pal.textMuted,
        maxLines = 1,
      )
    }

    if (percentText.isNotEmpty()) {
      Spacer(Modifier.height(8.dp))
      FluidProgressBar(
        fraction = row.progressPercent / 100f,
        completed = completed,
        failed = failed,
      )
    }

    AnimatedVisibility(visible = row.error.isNotEmpty()) {
      Column {
        Spacer(Modifier.height(10.dp))
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clip(shapes.shapeButton)
            .background(pal.dangerSoft)
            .padding(horizontal = 12.dp, vertical = 9.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(AppIcons.Warning, contentDescription = null, tint = pal.danger, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(8.dp))
          Text(
            text = row.error,
            style = MaterialTheme.typography.labelMedium,
            color = pal.danger,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }

    if (row.note.isNotEmpty()) {
      Spacer(Modifier.height(6.dp))
      Text(row.note, style = MaterialTheme.typography.labelMedium, color = pal.ok)
    }

    Spacer(Modifier.height(14.dp))
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (failed) {
        ActionPill(
          label = "重试解析",
          icon = AppIcons.Refresh,
          onClick = { onRetry(row.infoHash) },
          primary = false,
        )
      } else if (!completed) {
        if (downloading) {
          ActionPill(
            label = "暂停",
            icon = AppIcons.Pause,
            onClick = { onPause(row.infoHash) },
            outlined = true,
          )
        } else if (row.isDownload) {
          ActionPill(
            label = "继续",
            icon = AppIcons.Play,
            onClick = { onResume(row.infoHash) },
            outlined = true,
          )
        } else {
          ActionPill(
            label = "全部下载",
            icon = AppIcons.Download,
            onClick = { onPromote(row.infoHash) },
            outlined = true,
          )
        }
      }
      Spacer(Modifier.weight(1f))
      ActionPill(
        label = "查看文件",
        icon = AppIcons.ChevronRight,
        onClick = { onFocus(row.infoHash) },
        primary = false,
      )
    }
  }

  if (menuOpen) {
    ModalBottomSheet(
      onDismissRequest = { menuOpen = false },
      containerColor = pal.panel,
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 20.dp)
          .padding(bottom = 28.dp),
      ) {
        Text(
          text = row.name.ifBlank { "任务操作" },
          style = MaterialTheme.typography.titleMedium,
          color = pal.text,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Text(
          text = "${statusLabelZh(row.state)} · ${row.downloadedText} / ${row.totalSizeText}",
          style = MaterialTheme.typography.labelMedium,
          color = pal.textMuted,
        )
        Spacer(Modifier.height(16.dp))

        val prioEnabled = TaskCardLogic.priorityEnabled(row.state)
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text("下载优先级", style = MaterialTheme.typography.bodySmall, color = pal.textMuted, fontWeight = FontWeight.Medium)
          val note = TaskCardLogic.completionNote(row.state)
          if (note.isNotEmpty()) {
            Text(note, style = MaterialTheme.typography.labelMedium, color = pal.textDim)
          }
        }
        Spacer(Modifier.height(8.dp))
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          val labels = listOf("P0 标准", "P1 较高", "P2 优先", "P3 最高")
          for (p in 0..3) {
            val active = p == row.priority
            Box(
              modifier = Modifier
                .weight(1f)
                .heightIn(min = 42.dp)
                .clip(shapes.shapeButton)
                .background(if (active) pal.bgSelected else pal.altRow)
                .border(1.dp, if (active) pal.accent else pal.border, shapes.shapeButton)
                .clickable(enabled = prioEnabled) {
                  onPriority(row.infoHash, p)
                  menuOpen = false
                }
                .padding(horizontal = 6.dp, vertical = 8.dp),
              contentAlignment = Alignment.Center,
            ) {
              Text(
                text = labels[p],
                style = MaterialTheme.typography.labelMedium,
                color = when {
                  !prioEnabled -> pal.textDim
                  active -> pal.accent
                  else -> pal.text
                },
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
              )
            }
          }
        }

        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = pal.border)
        Spacer(Modifier.height(8.dp))

        if (failed) {
          SheetMenuRow(
            icon = AppIcons.Refresh,
            title = "重试解析",
            subtitle = "清理失败状态并重新连接节点解析",
            tint = pal.accent,
            onClick = {
              menuOpen = false
              onRetry(row.infoHash)
            },
          )
        } else if (!completed) {
          if (!row.isDownload) {
            SheetMenuRow(
              icon = AppIcons.Download,
              title = "转为完整下载任务",
              subtitle = "移动至下载目录并完整保存全部文件",
              tint = pal.accent,
              onClick = {
                menuOpen = false
                onPromote(row.infoHash)
              },
            )
          } else if (downloading) {
            SheetMenuRow(
              icon = AppIcons.Pause,
              title = "暂停任务",
              subtitle = "停止网络传输并保留已下载进度",
              tint = pal.text,
              onClick = {
                menuOpen = false
                onPause(row.infoHash)
              },
            )
          } else {
            SheetMenuRow(
              icon = AppIcons.Play,
              title = "继续下载",
              subtitle = "恢复连接节点继续传输",
              tint = pal.text,
              onClick = {
                menuOpen = false
                onResume(row.infoHash)
              },
            )
          }
        }
        SheetMenuRow(
          icon = AppIcons.Delete,
          title = "移除任务",
          subtitle = "可选择保留本地文件或连同数据一起删除",
          tint = pal.danger,
          onClick = {
            menuOpen = false
            onRemove(row.infoHash)
          },
        )
      }
    }
  }
}

@Composable
private fun SheetMenuRow(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  title: String,
  subtitle: String,
  tint: androidx.compose.ui.graphics.Color,
  onClick: () -> Unit,
) {
  val pal = LocalPal.current
  val shapes = LocalShapes.current
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(shapes.shapeButton)
      .clickable(onClick = onClick)
      .padding(horizontal = 8.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
    Spacer(Modifier.width(14.dp))
    Column(modifier = Modifier.weight(1f)) {
      Text(title, style = MaterialTheme.typography.bodyLarge, color = tint, fontWeight = FontWeight.Medium)
      Text(subtitle, style = MaterialTheme.typography.labelMedium, color = pal.textMuted)
    }
  }
}
