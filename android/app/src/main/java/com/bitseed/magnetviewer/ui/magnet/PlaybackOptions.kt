package com.bitseed.magnetviewer.ui.magnet

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import com.bitseed.magnetviewer.core.model.nextEpisode

@Composable
internal fun PlaybackOptions(session: StreamSession, state: MagnetUiState, actions: PlaybackActions, touch: () -> Unit) {
  val panel = session.selectionPanel
  val player = session.player
  val next = remember(session) { nextEpisode(state.episodes, state.previewIndex) }
  Label("音轨/字幕", Modifier.clickable { touch(); session.selectionPanel = "音轨/字幕" }.padding(6.dp))
  if (state.episodes.size >= 2) {
    Label("选集", Modifier.clickable { touch(); session.selectionPanel = "选集" }.padding(6.dp))
    Label("下一集", Modifier.clickable(enabled = next != null) {
      next?.let { actions.episode(it.index) }
    }.padding(6.dp))
  }
  if (panel.isEmpty()) return
  AlertDialog(
    onDismissRequest = { session.selectionPanel = "" },
    title = { Text(panel) },
    confirmButton = { TextButton(onClick = { session.selectionPanel = "" }) { Text("关闭") } },
    text = {
      LazyColumn(Modifier.heightIn(max = 360.dp)) {
        if (panel == "选集") {
          items(state.episodes, key = { it.index }) { episode ->
            Option(episode.name, state.previewIndex == episode.index) {
              session.selectionPanel = ""
              if (episode.index != state.previewIndex) actions.episode(episode.index)
            }
          }
        } else {
          for (type in listOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT)) {
            item { Text(if (type == C.TRACK_TYPE_AUDIO) "音轨" else "字幕", style = MaterialTheme.typography.titleSmall) }
            val groups = session.tracks.groups.filter { it.type == type }
            if (groups.isEmpty()) item { Text("暂无可用轨道", Modifier.padding(vertical = 8.dp)) }
            for (group in groups) {
              items(group.length) { i ->
                val format = group.getTrackFormat(i)
                val name = listOfNotNull(format.language, format.label, format.codecs ?: format.sampleMimeType)
                  .joinToString(" · ").ifBlank { "轨道 ${i + 1}" }
                val supported = group.isTrackSupported(i)
                Option(if (supported) name else "$name（不支持）", group.isTrackSelected(i), supported) {
                  player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(type, false)
                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i)).build()
                  session.selectionPanel = ""
                }
              }
            }
          }
          item {
            Option("关闭字幕", C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes) {
              player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
              session.selectionPanel = ""
            }
          }
        }
      }
    },
  )
}

@Composable
private fun Option(name: String, selected: Boolean, enabled: Boolean = true, click: () -> Unit) {
  Text(
    if (selected) "✓  $name" else name,
    modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = click).padding(vertical = 12.dp),
    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
  )
}

@Composable
internal fun PlaybackNotice(session: StreamSession, state: MagnetUiState, actions: PlaybackActions) {
  val next = remember(session) { nextEpisode(state.episodes, state.previewIndex) }
  when {
    session.countdown > 0 && next != null -> {
      Label("${session.countdown} 秒后播放下一集")
      Label("取消", Modifier.clickable { session.countdown = 0 }.padding(8.dp))
      Label("立即播放", Modifier.clickable { session.countdown = 0; actions.episode(next.index) }.padding(8.dp))
    }
    session.resumedAt > 0 -> {
      Label("已续播至 ${timeLabel(session.resumedAt)}")
      Label("从头播放", Modifier.clickable {
        session.resumedAt = 0
        actions.seek(0f, 0L)
      }.padding(8.dp))
    }
    session.unsupportedAudio && !session.dismissedAudio -> {
      Column {
        Label("当前音轨格式手机不支持（可能无声）")
        Row {
          Label("用外部播放器打开", Modifier.clickable(onClick = actions.external).padding(5.dp))
          Label("关闭", Modifier.clickable { session.dismissedAudio = true }.padding(5.dp))
        }
      }
    }
  }
}
