package com.bitseed.magnetviewer.ui.magnet

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import com.bitseed.magnetviewer.theme.AppIcons
import com.bitseed.magnetviewer.theme.LocalPal
import com.bitseed.magnetviewer.theme.LocalShapes
import com.bitseed.magnetviewer.ui.components.ActionPill
import com.bitseed.magnetviewer.ui.components.LiveStatusChip
import com.bitseed.magnetviewer.ui.components.StallBanner
import com.bitseed.magnetviewer.ui.components.SurfaceCard
import com.bitseed.magnetviewer.ui.components.TintedIconBadge

/** 独立任务详情与文件勾选页（由 Navigation 3 的 [com.bitseed.magnetviewer.TaskDetailRoute] 托管）。 */
@Composable
fun TaskDetailPage(
  state: MagnetUiState,
  exoPlayer: ExoPlayer,
  landscape: Boolean,
  playbackSpeed: Float,
  onCycleSpeed: () -> Unit,
  onBack: () -> Unit,
  onPreview: (Int) -> Unit,
  onOpenGallery: (Int) -> Unit,
  onPausePreview: () -> Unit,
  onResumePreview: () -> Unit,
  onStopPreview: () -> Unit,
  onSeek: (Float) -> Unit,
  onRetryPreview: () -> Unit,
  onEnterFullscreen: () -> Unit,
  onOpenExternalPlayer: () -> Unit,
  onToggleFileSelect: (String) -> Unit,
  onSelectAllFiles: () -> Unit,
  onSelectVideoFiles: () -> Unit,
  onClearFileSelection: () -> Unit,
  onPromoteSelected: (String) -> Unit,
  onExportFile: (Int) -> Unit,
  onShareFile: (Int) -> Unit,
  modifier: Modifier = Modifier,
) {
  val pal = LocalPal.current
  val shapes = LocalShapes.current
  val selectedCount = state.selectedFilePaths.size
  val hasVideos = state.files.any { it.isVideo }

  Column(modifier = modifier.fillMaxSize().background(pal.surfaceSunken)) {
    // ---- 顶栏 ----
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .background(pal.panel)
        .border(1.dp, pal.border)
        .padding(horizontal = 8.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(onClick = onBack) {
        Icon(AppIcons.ArrowBack, contentDescription = "返回任务列表", tint = pal.text)
      }
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = state.torrentName.ifBlank { if (state.busy) "正在解析资源…" else "任务详情" },
          style = MaterialTheme.typography.titleMedium,
          color = pal.text,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          if (state.totalSizeText.isNotBlank()) {
            Text(
              text = "${state.totalSizeText} · ${state.files.size} 个文件",
              style = MaterialTheme.typography.labelMedium,
              color = pal.textMuted,
            )
          }
          if (state.taskState.isNotBlank()) {
            LiveStatusChip(state = state.taskState)
          }
        }
      }
    }

    // ---- 内容区 ----
    LazyColumn(
      modifier = Modifier.weight(1f).fillMaxWidth(),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      if (state.busy) {
        item(key = "detail-busy") {
          SurfaceCard(highlighted = true) {
            Text("正在获取文件清单（不下载本体）…", style = MaterialTheme.typography.bodyLarge, color = pal.text, fontWeight = FontWeight.SemiBold)
            if (state.statusText.isNotBlank()) {
              Spacer(Modifier.height(4.dp))
              Text(state.statusText, style = MaterialTheme.typography.labelMedium, color = pal.textMuted)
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

      if (state.stallNote != null) {
        item(key = "detail-stall") { StallBanner(note = state.stallNote) }
      }

      if (state.errorText != null) {
        item(key = "detail-err") {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clip(shapes.shapeButton)
              .background(pal.dangerSoft)
              .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(AppIcons.Warning, contentDescription = null, tint = pal.danger, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(state.errorText, style = MaterialTheme.typography.bodySmall, color = pal.danger)
          }
        }
      }

      if (state.previewFailed) {
        item(key = "detail-preview-failed") {
          SurfaceCard(padding = 14.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(AppIcons.Warning, contentDescription = null, tint = pal.danger, modifier = Modifier.size(18.dp))
              Spacer(Modifier.width(8.dp))
              Text(state.previewNote.ifEmpty { "视频缓冲超时，请重试" }, style = MaterialTheme.typography.bodySmall, color = pal.danger, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            ActionPill(label = "重新缓冲播放", icon = AppIcons.Refresh, onClick = onRetryPreview, primary = true)
          }
        }
      }

      if (state.previewIndex >= 0 && !landscape) {
        item(key = "detail-player") {
          PreviewPane(
            player = exoPlayer,
            streamUrl = state.streamUrl,
            title = state.previewTitle,
            note = state.previewNote,
            bufferText = state.bufferText,
            bufferPercent = state.bufferPercent,
            paused = state.previewPaused,
            cacheMode = state.cacheMode,
            playbackSpeed = playbackSpeed,
            seekFraction = state.seekFraction,
            seekNote = state.seekNote,
            onCycleSpeed = onCycleSpeed,
            onSeek = onSeek,
            onPause = onPausePreview,
            onResume = onResumePreview,
            onStop = onStopPreview,
            onEnterFullscreen = onEnterFullscreen,
            onOpenExternal = onOpenExternalPlayer,
          )
        }
      }

      if (state.files.isNotEmpty()) {
        item(key = "file-toolbar") {
          Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = "文件清单（已选 $selectedCount/${state.files.size}）",
              style = MaterialTheme.typography.bodySmall,
              color = pal.textMuted,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onSelectAllFiles) {
              Text("全选", style = MaterialTheme.typography.labelMedium, color = pal.accent)
            }
            if (hasVideos) {
              TextButton(onClick = onSelectVideoFiles) {
                Text("仅视频", style = MaterialTheme.typography.labelMedium, color = pal.accent)
              }
            }
            if (selectedCount > 0) {
              TextButton(onClick = onClearFileSelection) {
                Text("清空", style = MaterialTheme.typography.labelMedium, color = pal.textMuted)
              }
            }
          }
        }

        items(state.files, key = { it.index }) { file ->
          FileRow(
            item = file,
            checked = file.path in state.selectedFilePaths,
            playing = file.index == state.previewIndex,
            paused = state.previewPaused,
            onToggleCheck = { onToggleFileSelect(file.path) },
            onClick = { if (file.isImage) onOpenGallery(file.index) else if (file.isVideo) onPreview(file.index) },
            onPause = onPausePreview,
            onResume = onResumePreview,
            onStop = onStopPreview,
            onExport = { onExportFile(file.index) },
            onShare = { onShareFile(file.index) },
          )
        }
      }
    }

    // ---- 吸底选择性下载操作栏（已由外层 Scaffold innerPadding 处理导航栏安全区，不再重复叠加） ----
    if (state.files.isNotEmpty() && state.infoHash.isNotBlank()) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .background(pal.panel)
          .border(1.dp, pal.border)
          .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = if (selectedCount > 0) "已勾选 $selectedCount 个文件" else "未勾选文件",
            style = MaterialTheme.typography.bodySmall,
            color = pal.text,
            fontWeight = FontWeight.SemiBold,
          )
          Text(
            text = "点击视频可直接边下边播，勾选后可后台完整保存",
            style = MaterialTheme.typography.labelMedium,
            color = pal.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        ActionPill(
          label = "下载已选 ($selectedCount)",
          icon = AppIcons.Download,
          onClick = { onPromoteSelected(state.infoHash) },
          enabled = selectedCount > 0,
          primary = true,
        )
      }
    }
  }
}

@Composable
private fun FileRow(
  item: MagnetFileItem,
  checked: Boolean,
  playing: Boolean,
  paused: Boolean,
  onToggleCheck: () -> Unit,
  onClick: () -> Unit,
  onPause: () -> Unit,
  onResume: () -> Unit,
  onStop: () -> Unit,
  onExport: () -> Unit,
  onShare: () -> Unit,
) {
  val pal = LocalPal.current
  val shapes = LocalShapes.current
  var moreOpen by remember { mutableStateOf(false) }

  val (icon, tint, bg) =
    when {
      item.isVideo -> Triple(AppIcons.Video, pal.accent, pal.bgSelected)
      item.isImage -> Triple(AppIcons.Image, pal.ok, pal.okSoft)
      else -> Triple(AppIcons.FileDoc, pal.textMuted, pal.altRow)
    }

  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(shapes.shapeButton)
      .background(if (playing) pal.bgSelected else pal.panel)
      .border(1.dp, if (playing) pal.accent.copy(alpha = 0.6f) else pal.border, shapes.shapeButton)
      .clickable(enabled = item.isVideo || item.isImage, onClick = onClick)
      .padding(start = 4.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Checkbox(
      checked = checked,
      onCheckedChange = { onToggleCheck() },
      colors = CheckboxDefaults.colors(
        checkedColor = pal.accent,
        uncheckedColor = pal.borderStrong,
        checkmarkColor = Color.White,
      ),
    )
    TintedIconBadge(icon = icon, tint = tint, background = bg, size = 36.dp, iconSize = 18.dp)
    Spacer(Modifier.width(10.dp))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = item.name,
        style = MaterialTheme.typography.bodyMedium,
        color = pal.text,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Spacer(Modifier.height(2.dp))
      Text(
        text = if (playing) "${item.sizeText} · ${if (paused) "已暂停预览" else "正在边下边播"}" else item.sizeText,
        style = MaterialTheme.typography.labelMedium,
        color = if (playing) pal.accent else pal.textMuted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
    Spacer(Modifier.width(4.dp))
    when {
      playing -> {
        IconButton(onClick = if (paused) onResume else onPause, modifier = Modifier.size(36.dp)) {
          Icon(if (paused) AppIcons.Play else AppIcons.Pause, contentDescription = if (paused) "继续" else "暂停", tint = pal.accent, modifier = Modifier.size(18.dp))
        }
        IconButton(onClick = onStop, modifier = Modifier.size(36.dp)) {
          Icon(AppIcons.Stop, contentDescription = "停止预览", tint = pal.danger, modifier = Modifier.size(16.dp))
        }
      }
      item.isVideo -> ActionPill(label = "播放", icon = AppIcons.Play, onClick = onClick)
      item.isImage -> ActionPill(label = "画廊", icon = AppIcons.Image, onClick = onClick)
    }
    Box {
      IconButton(onClick = { moreOpen = true }, modifier = Modifier.size(32.dp)) {
        Icon(AppIcons.MoreVert, contentDescription = "文件操作", tint = pal.textDim, modifier = Modifier.size(18.dp))
      }
      DropdownMenu(
        expanded = moreOpen,
        onDismissRequest = { moreOpen = false },
        containerColor = pal.panel,
      ) {
        DropdownMenuItem(
          text = { Text("导出到系统下载/相册", color = pal.text) },
          leadingIcon = { Icon(AppIcons.Export, contentDescription = null, tint = pal.accent, modifier = Modifier.size(18.dp)) },
          onClick = { moreOpen = false; onExport() },
        )
        DropdownMenuItem(
          text = { Text("分享给其他应用", color = pal.text) },
          leadingIcon = { Icon(AppIcons.Share, contentDescription = null, tint = pal.textMuted, modifier = Modifier.size(18.dp)) },
          onClick = { moreOpen = false; onShare() },
        )
      }
    }
  }
}
