package com.bitseed.magnetviewer.ui.magnet

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitseed.magnetviewer.R
import com.bitseed.magnetviewer.theme.AppIcons
import com.bitseed.magnetviewer.theme.LocalPal
import com.bitseed.magnetviewer.theme.LocalShapes
import com.bitseed.magnetviewer.ui.components.StallBanner
import com.bitseed.magnetviewer.ui.components.SurfaceCard
import com.bitseed.magnetviewer.ui.components.TaskCard
import com.bitseed.magnetviewer.ui.components.TintedIconBadge
import com.bitseed.magnetviewer.ui.components.isActiveTaskState

/** 独立任务列表主页（由 Navigation 3 的 [com.bitseed.magnetviewer.Main] 路由托管）。 */
@Composable
fun TaskListPage(
  state: MagnetUiState,
  onOpenDetail: (String) -> Unit,
  onRetryTask: (String) -> Unit,
  onPauseTask: (String) -> Unit,
  onResumeTask: (String) -> Unit,
  onPromoteTask: (String) -> Unit,
  onRequestDelete: (String, String) -> Unit,
  onSetPriority: (String, Int) -> Unit,
  onOpenAddSheet: () -> Unit,
  onResolveSample: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val pal = LocalPal.current
  val shapes = LocalShapes.current
  val activeTasks = state.taskRows.filter { isActiveTaskState(it.state) }
  val activeRate = activeTasks.mapNotNull { it.rateText.takeIf(String::isNotBlank) }.firstOrNull()

  LazyColumn(
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 92.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    item(key = "home-header") {
      Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Brush.linearGradient(listOf(pal.accent, pal.accentEnd))),
          contentAlignment = Alignment.Center,
        ) {
          Icon(AppIcons.Magnet, contentDescription = null, tint = Color.White, modifier = Modifier.size(21.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.app_title),
            style = MaterialTheme.typography.titleLarge,
            color = pal.text,
            fontWeight = FontWeight.Bold,
          )
          Text(
            text = if (state.taskRows.isEmpty()) "极速解析 · 边下边播" else "共 ${state.taskRows.size} 个任务 · 点击任务查看文件",
            style = MaterialTheme.typography.labelMedium,
            color = pal.textMuted,
          )
        }
        if (activeRate != null) {
          Row(
            modifier = Modifier
              .clip(shapes.shapeChip)
              .background(pal.bgSelected)
              .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(AppIcons.Bolt, contentDescription = null, tint = pal.accent, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
            Text(activeRate, style = MaterialTheme.typography.labelMedium, color = pal.accent, fontWeight = FontWeight.SemiBold)
          }
        }
      }
    }

    if (state.busy) {
      item(key = "resolving-banner") {
        SurfaceCard(highlighted = true, padding = 14.dp) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            TintedIconBadge(icon = AppIcons.Bolt, tint = pal.accent, background = pal.bgSelected, size = 34.dp, iconSize = 18.dp)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
              Text("正在连接节点获取文件清单…", style = MaterialTheme.typography.bodyLarge, color = pal.text, fontWeight = FontWeight.SemiBold)
              if (state.statusText.isNotBlank()) {
                Text(state.statusText, style = MaterialTheme.typography.labelMedium, color = pal.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
              }
            }
          }
          Spacer(Modifier.height(10.dp))
          LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth().height(5.dp).clip(shapes.shapeChip),
            color = pal.accent,
            trackColor = pal.altRow,
          )
        }
      }
    }

    val showWarnStartup = !state.startupInfoOnly && state.restoreNote.isNotBlank()
    if (showWarnStartup) {
      item(key = "startup-warn") { StallBanner(note = state.restoreNote) }
    }
    if (state.stallNote != null) {
      item(key = "stall") { StallBanner(note = state.stallNote) }
    }
    if (state.errorText != null) {
      item(key = "error") {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clip(shapes.shapeButton)
            .background(pal.dangerSoft)
            .padding(horizontal = 14.dp, vertical = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(AppIcons.Warning, contentDescription = null, tint = pal.danger, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(10.dp))
          Text(state.errorText, style = MaterialTheme.typography.bodySmall, color = pal.danger, modifier = Modifier.weight(1f))
        }
      }
    }

    if (state.taskRows.isNotEmpty()) {
      items(state.taskRows, key = { it.infoHash }) { row ->
        TaskCard(
          row = row,
          onFocus = onOpenDetail,
          onRetry = onRetryTask,
          onPause = onPauseTask,
          onResume = onResumeTask,
          onPromote = onPromoteTask,
          onRemove = { onRequestDelete(it, row.name) },
          onPriority = onSetPriority,
        )
      }
    } else if (!state.busy) {
      item(key = "empty") {
        EmptyState(onSample = onResolveSample, onAddClick = onOpenAddSheet)
      }
    }
  }
}
