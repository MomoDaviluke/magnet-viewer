package com.bitseed.magnetviewer.ui.magnet

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.bitseed.magnetviewer.core.PREVIEW_CACHE_HOLD
import com.bitseed.magnetviewer.theme.AppIcons
import com.bitseed.magnetviewer.theme.LocalPal
import com.bitseed.magnetviewer.ui.components.SurfaceCard
import kotlinx.coroutines.delay

private val modes = listOf("适应", "铺满", "拉伸")
private val shade = Color(0xB3000000)
private val capsule = RoundedCornerShape(20.dp)

@Composable
fun PreviewPane(session: StreamSession, state: MagnetUiState, actions: PlaybackActions, enter: () -> Unit) {
  SurfaceCard(highlighted = true, padding = 8.dp) {
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp))) {
      PlayerOverlay(session, state, actions, false, enter)
    }
    Text(
      if (state.cacheMode == PREVIEW_CACHE_HOLD) "停止预览后暂停缓存" else "停止预览后继续后台缓存",
      color = LocalPal.current.textMuted, style = MaterialTheme.typography.labelSmall,
      modifier = Modifier.padding(top = 6.dp),
    )
  }
}

@Composable
fun FullscreenPlayer(session: StreamSession, state: MagnetUiState, actions: PlaybackActions, exit: () -> Unit) {
  PlayerOverlay(session, state, actions, true, exit)
}

@Composable
private fun PlayerOverlay(
  session: StreamSession, state: MagnetUiState, actions: PlaybackActions, full: Boolean, fullscreen: () -> Unit,
) {
  val player = session.player
  var visible by remember(session) { mutableStateOf(true) }
  var locked by remember(session) { mutableStateOf(false) }
  var interaction by remember { mutableIntStateOf(0) }
  var feedback by remember(session) { mutableStateOf("") }
  var boost by remember(session) { mutableStateOf(false) }
  var position by remember(session) { mutableLongStateOf(0L) }
  var duration by remember(session) { mutableLongStateOf(0L) }
  var dragging by remember(session) { mutableStateOf<Long?>(null) }
  var lastScrub by remember(session) { mutableLongStateOf(-250L) }
  val speed = speedLabel(state.downloadRateKbps)
  val percent = (state.bufferPercent * 100).toInt()
  val shown = dragging ?: position

  fun seek(ms: Long) {
    if (duration <= 0) return
    val target = ms.coerceIn(0, duration)
    actions.seek(target.toFloat() / duration, target)
    interaction++
  }
  fun preview(ms: Long?) {
    dragging = ms
    val now = SystemClock.elapsedRealtime()
    if (ms != null && duration > 0 && shouldPrefetch(lastScrub, now)) {
      lastScrub = now
      actions.scrub(ms.toFloat() / duration)
    }
  }
  LaunchedEffect(session) {
    while (true) {
      position = player.currentPosition
      duration = player.duration.coerceAtLeast(0)
      delay(250)
    }
  }
  LaunchedEffect(visible, interaction, dragging != null, locked, session, session.selectionPanel) {
    if (visible && dragging == null && !locked && session.selectionPanel.isEmpty()) {
      delay(4000)
      visible = false
    }
  }
  LaunchedEffect(feedback, dragging != null) {
    if (feedback.isNotEmpty() && dragging == null) {
      delay(900)
      feedback = ""
    }
  }
  Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
    StreamPlayerSurface(session)
    if (!locked) {
      Box(Modifier.fillMaxSize().playerGestures(
        session, full, actions.toggle, { visible = !visible }, { feedback = it }, { boost = it }, ::preview, ::seek,
      ))
    }
    val hud = when {
      feedback.isNotEmpty() -> feedback
      state.cachePaused -> "缓存已暂停 · $percent%"
      session.error && session.attempt > 3 -> "流中断 · 重新缓冲播放"
      session.error -> "流缓冲中断，正在自动续播 (${session.attempt}/3)…"
      state.streamUrl.isEmpty() -> "正在缓冲 ${(state.gateProgress * 100).toInt()}%"
      session.isBuffering -> "正在缓冲"
      state.playerPaused -> pausedBufferLabel(state.bufferPercent, state.downloadRateKbps)
      else -> ""
    }
    val notice = !session.error && (session.countdown > 0 || session.resumedAt > 0 ||
      (session.unsupportedAudio && !session.dismissedAudio && !session.isBuffering))
    if (hud.isNotEmpty() && !locked && !notice) {
      val failed = session.error && session.attempt > 3 && !state.cachePaused
      val loading = !failed && feedback.isEmpty() && !state.cachePaused &&
        (session.error || session.isBuffering || state.streamUrl.isEmpty())
      Row(
        Modifier.background(shade, capsule).then(if (failed) Modifier.clickable { session.retry() } else Modifier)
          .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (loading) {
          CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
          Spacer(Modifier.width(10.dp))
        }
        Column {
          Label(hud)
          if (loading) Label("$speed · ${state.peerCount} Peer")
        }
      }
    }
    if (!locked && notice) {
      Row(Modifier.align(Alignment.Center).padding(bottom = if (!full && visible) 44.dp else 0.dp).background(Color(0xED12171D), capsule).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        PlaybackNotice(session, state, actions)
      }
    }
    if (boost && !locked) Label("2.0x 倍速播放中 >>>", Modifier.align(Alignment.TopCenter).padding(top = 48.dp)
      .background(shade, capsule).padding(8.dp))
    if (locked) {
      Label("解锁", Modifier.align(Alignment.CenterEnd).padding(12.dp).background(shade, capsule)
        .clickable { locked = false; visible = true }.padding(12.dp))
    } else {
      AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
        Row(
          Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(shade, Color.Transparent))),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Control(AppIcons.ArrowBack, "返回", if (full) fullscreen else actions.stop)
          Label(state.previewTitle, Modifier.weight(1f))
          Label("小窗", Modifier.clickable(enabled = state.streamUrl.isNotEmpty(), onClick = actions.pip).padding(5.dp))
          Label(speed, Modifier.background(shade, capsule).padding(5.dp))
          Label("${session.speed}x", Modifier.clickable { interaction++; actions.cycleSpeed() }.padding(7.dp))
          Label(modes[session.aspect], Modifier.clickable {
            interaction++
            session.aspect = (session.aspect + 1) % modes.size
            feedback = modes[session.aspect]
          }.padding(6.dp))
          if (full) Control(AppIcons.Stop, "停止预览", actions.stop)
          Control(AppIcons.OpenInNew, "外部播放") { interaction++; actions.external() }
          Control(if (full) AppIcons.FullscreenExit else AppIcons.Fullscreen, "切换全屏", fullscreen)
        }
      }
      AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.CenterEnd)) {
        Label("锁屏", Modifier.padding(end = 6.dp).background(shade, capsule).clickable { locked = true }.padding(9.dp))
      }
      AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
        Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, shade))).padding(horizontal = 6.dp)) {
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PlaybackOptions(session, state, actions) { interaction++ }
            Spacer(Modifier.weight(1f))
            Label(if (state.cachePaused) "继续缓存" else "暂停缓存", Modifier.clickable {
              interaction++
              if (state.cachePaused) actions.resumeCache() else actions.pauseCache()
            }.padding(5.dp))
          }
          SegmentedSeekBar(
            if (duration > 0) shown.toFloat() / duration else 0f, state.bufferedSegments, duration > 0,
            { preview((it * duration).toLong()) }, { dragging?.let(::seek); preview(null) },
          )
          Row(verticalAlignment = Alignment.CenterVertically) {
            Control(if (state.playerPaused) AppIcons.Play else AppIcons.Pause, "播放或暂停") { interaction++; actions.toggle() }
            Label("−10s", Modifier.clickable { seek(position - 10_000) }.padding(6.dp))
            Label("+15s", Modifier.clickable { seek(position + 15_000) }.padding(6.dp))
            Label("${timeLabel(shown)} / ${timeLabel(duration)}", Modifier.weight(1f))
            Control(if (full) AppIcons.FullscreenExit else AppIcons.Fullscreen, "切换全屏", fullscreen)
          }
        }
      }
    }
  }
}

@Composable
internal fun Label(text: String, modifier: Modifier = Modifier) {
  Text(text, modifier, color = Color.White, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Control(icon: ImageVector, description: String, click: () -> Unit) {
  IconButton(onClick = click, modifier = Modifier.size(34.dp)) {
    Icon(icon, description, tint = Color.White, modifier = Modifier.size(19.dp))
  }
}

@Composable
@kotlin.OptIn(ExperimentalMaterial3Api::class)
private fun SegmentedSeekBar(
  fraction: Float, segments: List<Pair<Float, Float>>, enabled: Boolean, change: (Float) -> Unit, finish: () -> Unit,
) {
  val accent = LocalPal.current.accent
  Slider(
    value = fraction.coerceIn(0f, 1f), onValueChange = change, onValueChangeFinished = finish, enabled = enabled,
    modifier = Modifier.fillMaxWidth().height(30.dp).semantics { contentDescription = "预览跳转条" },
    thumb = { Box(Modifier.size(12.dp).background(accent, capsule)) },
    track = {
      Canvas(Modifier.fillMaxWidth().height(4.dp)) {
        fun line(a: Float, b: Float, color: Color) =
          drawLine(color, Offset(a * size.width, center.y), Offset(b * size.width, center.y), size.height)
        line(0f, 1f, Color.White.copy(alpha = 0.28f))
        segments.forEach { (a, b) -> line(a, b, Color(0xC080E9F0)) }
        line(0f, fraction.coerceIn(0f, 1f), accent)
      }
    },
  )
}

@OptIn(UnstableApi::class)
@Composable
internal fun StreamPlayerSurface(session: StreamSession) {
  AndroidView(
    modifier = Modifier.fillMaxSize(),
    factory = { context -> PlayerView(context).apply {
      useController = false
      setKeepContentOnPlayerReset(true)
    } },
    update = { view ->
      if (view.player !== session.player) view.player = session.player
      view.resizeMode = when (session.aspect) {
        1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
      }
    },
    onRelease = { it.player = null },
  )
}
