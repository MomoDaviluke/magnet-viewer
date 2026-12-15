package com.bitseed.magnetviewer.ui.magnet

import android.view.View
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.bitseed.magnetviewer.core.PREVIEW_CACHE_HOLD
import com.bitseed.magnetviewer.theme.AppIcons
import com.bitseed.magnetviewer.theme.LocalPal
import com.bitseed.magnetviewer.ui.components.ActionPill
import com.bitseed.magnetviewer.ui.components.FluidProgressBar
import com.bitseed.magnetviewer.ui.components.SurfaceCard
import com.bitseed.magnetviewer.ui.components.TaskCardLogic

internal const val STREAM_CONNECT_TIMEOUT_MS = 5_000
internal const val STREAM_READ_TIMEOUT_MS = 25_000
private const val SEEK_SLIDER_DESC = "预览跳转条"
internal val PLAYBACK_SPEEDS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

/**
 * 顶层共享 ExoPlayer 生命周期宿主（跨竖屏/横屏/画廊路由存活，不随切换中断）：
 * - 双向同步 `state.previewPaused` 与 `exoPlayer.playWhenReady`（修复暂停脱节）；
 * - 旋转横竖屏不销毁播放器，进度与缓冲无缝衔接。
 */
@Composable
fun rememberStreamExoPlayer(
  streamUrl: String,
  previewIndex: Int,
  previewPaused: Boolean,
  seekSeq: Int,
  seekFraction: Float,
  playbackSpeed: Float,
  onPausePreview: () -> Unit,
  onResumePreview: () -> Unit,
): ExoPlayer {
  val ctx = LocalContext.current
  val exoPlayer = remember {
    val http = DefaultHttpDataSource.Factory()
      .setConnectTimeoutMs(STREAM_CONNECT_TIMEOUT_MS)
      .setReadTimeoutMs(STREAM_READ_TIMEOUT_MS)
    ExoPlayer.Builder(ctx)
      .setMediaSourceFactory(DefaultMediaSourceFactory(http))
      .build()
  }
  val curPaused by rememberUpdatedState(previewPaused)
  val curStreamUrl by rememberUpdatedState(streamUrl)
  val curOnPause by rememberUpdatedState(onPausePreview)
  val curOnResume by rememberUpdatedState(onResumePreview)
  DisposableEffect(exoPlayer) {
    val listener =
      object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
          if (reason != Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) return
          if (curStreamUrl.isEmpty()) return
          if (!playWhenReady && !curPaused) curOnPause()
          else if (playWhenReady && curPaused) curOnResume()
        }
      }
    exoPlayer.addListener(listener)
    onDispose {
      exoPlayer.removeListener(listener)
      exoPlayer.release()
    }
  }

  LaunchedEffect(streamUrl) {
    if (streamUrl.isNotEmpty()) {
      exoPlayer.setMediaItem(MediaItem.fromUri(streamUrl))
      exoPlayer.prepare()
      exoPlayer.setPlaybackSpeed(playbackSpeed)
      exoPlayer.playWhenReady = !previewPaused
    }
  }
  LaunchedEffect(previewPaused) {
    if (streamUrl.isNotEmpty()) {
      exoPlayer.playWhenReady = !previewPaused
    }
  }
  LaunchedEffect(playbackSpeed) {
    exoPlayer.setPlaybackSpeed(playbackSpeed)
  }
  LaunchedEffect(previewIndex) {
    if (previewIndex < 0) {
      exoPlayer.stop()
      exoPlayer.clearMediaItems()
    }
  }
  LaunchedEffect(seekSeq) {
    if (seekSeq > 0) {
      val duration = exoPlayer.duration
      if (duration > 0 && duration != C.TIME_UNSET) {
        exoPlayer.seekTo((duration * seekFraction).toLong())
      }
    }
  }
  return exoPlayer
}

/** 竖屏内嵌播放卡片。 */
@Composable
fun PreviewPane(
  player: ExoPlayer,
  streamUrl: String,
  title: String,
  note: String,
  bufferText: String,
  bufferPercent: Float,
  paused: Boolean,
  cacheMode: String,
  playbackSpeed: Float,
  seekFraction: Float,
  seekNote: String,
  onCycleSpeed: () -> Unit,
  onSeek: (Float) -> Unit,
  onPause: () -> Unit,
  onResume: () -> Unit,
  onStop: () -> Unit,
  onEnterFullscreen: () -> Unit,
  onOpenExternal: () -> Unit,
) {
  val pal = LocalPal.current
  SurfaceCard(highlighted = true, padding = 14.dp) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
        text = title,
        modifier = Modifier.weight(1f),
        style = MaterialTheme.typography.titleMedium,
        color = pal.text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      IconButton(onClick = onOpenExternal, modifier = Modifier.size(34.dp)) {
        Icon(AppIcons.OpenInNew, contentDescription = "外部播放器打开", tint = pal.textMuted, modifier = Modifier.size(18.dp))
      }
      IconButton(onClick = onEnterFullscreen, modifier = Modifier.size(34.dp)) {
        Icon(AppIcons.Fullscreen, contentDescription = "全屏播放", tint = pal.accent, modifier = Modifier.size(20.dp))
      }
    }
    Spacer(Modifier.height(8.dp))
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .aspectRatio(16f / 9f)
        .clip(RoundedCornerShape(14.dp))
        .background(Color.Black),
      contentAlignment = Alignment.Center,
    ) {
      StreamPlayerSurface(player = player)
      if (streamUrl.isEmpty()) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(16.dp)) {
          Text(note.ifEmpty { "正在高速缓冲首帧索引块…" }, style = MaterialTheme.typography.bodySmall, color = pal.videoPlaceholder)
          if (bufferPercent > 0f) {
            Spacer(Modifier.height(10.dp))
            FluidProgressBar(fraction = bufferPercent, modifier = Modifier.width(180.dp))
          }
        }
      }
    }
    Spacer(Modifier.height(10.dp))

    var local by remember { mutableFloatStateOf(seekFraction) }
    LaunchedEffect(seekFraction) { local = seekFraction }
    Slider(
      value = local,
      onValueChange = { local = it },
      onValueChangeFinished = { onSeek(local) },
      valueRange = 0f..1f,
      colors = SliderDefaults.colors(
        thumbColor = pal.accent,
        activeTrackColor = pal.accent,
        inactiveTrackColor = pal.altRow,
      ),
      modifier = Modifier.fillMaxWidth().semantics { contentDescription = SEEK_SLIDER_DESC },
    )
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text = if (bufferText.isNotEmpty()) bufferText else note.ifEmpty { "跳转 ${TaskCardLogic.percentOf(local)}%" },
        style = MaterialTheme.typography.labelMedium,
        color = pal.textMuted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      if (seekNote.isNotEmpty()) {
        Spacer(Modifier.width(8.dp))
        Text(seekNote, style = MaterialTheme.typography.labelMedium, color = pal.accent)
      }
    }
    Spacer(Modifier.height(10.dp))
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      ActionPill(label = "${playbackSpeed}x", onClick = onCycleSpeed, outlined = true)
      ActionPill(
        label = if (paused) "继续" else "暂停",
        icon = if (paused) AppIcons.Play else AppIcons.Pause,
        onClick = if (paused) onResume else onPause,
      )
      Spacer(Modifier.weight(1f))
      ActionPill(label = "停止预览", icon = AppIcons.Stop, onClick = onStop, danger = true)
    }
    Spacer(Modifier.height(6.dp))
    Text(
      text = if (cacheMode == PREVIEW_CACHE_HOLD) "停止预览后将暂停缓冲以节省流量" else "停止预览后将继续在后台缓存该视频",
      style = MaterialTheme.typography.labelMedium,
      color = pal.textDim,
    )
  }
}

/**
 * 横屏全屏沉浸播放器：
 * 顶栏显隐直接绑定 [PlayerView.setControllerVisibilityListener]（修复外层 clickable 被 PlayerView 吃掉导致顶栏永久失联的 P0 问题），
 * 点击画面即可同步呼出/收起底部 Media3 控制器与顶部操作条。
 */
@Composable
fun FullscreenPlayer(
  player: ExoPlayer,
  streamUrl: String,
  title: String,
  note: String,
  bufferText: String,
  paused: Boolean,
  playbackSpeed: Float,
  onCycleSpeed: () -> Unit,
  onOpenExternal: () -> Unit,
  onExit: () -> Unit,
  onPause: () -> Unit,
  onResume: () -> Unit,
  onStop: () -> Unit,
) {
  val pal = LocalPal.current
  var controllerVisible by remember { mutableStateOf(true) }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(Color.Black),
  ) {
    StreamPlayerSurface(
      player = player,
      onControllerVisibilityChanged = { visible -> controllerVisible = visible },
    )
    if (streamUrl.isEmpty()) {
      Text(
        text = note.ifEmpty { "正在高速缓冲首帧索引块…" },
        modifier = Modifier.align(Alignment.Center),
        style = MaterialTheme.typography.bodyMedium,
        color = pal.videoPlaceholder,
      )
    }
    AnimatedVisibility(
      visible = controllerVisible || streamUrl.isEmpty(),
      enter = fadeIn(),
      exit = fadeOut(),
      modifier = Modifier.align(Alignment.TopStart),
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .statusBarsPadding()
          .background(Brush.verticalGradient(listOf(Color(0xC0000000), Color.Transparent)))
          .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(onClick = onExit) {
          Icon(AppIcons.ArrowBack, contentDescription = "退出全屏", tint = Color.White)
        }
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          if (bufferText.isNotEmpty()) {
            Text(bufferText, style = MaterialTheme.typography.labelMedium, color = Color(0xCCFFFFFF), maxLines = 1)
          }
        }
        TextButton(onClick = onCycleSpeed) {
          Text("${playbackSpeed}x", color = Color.White, fontWeight = FontWeight.SemiBold)
        }
        IconButton(onClick = onOpenExternal) {
          Icon(AppIcons.OpenInNew, contentDescription = "外部播放器", tint = Color.White, modifier = Modifier.size(20.dp))
        }
        IconButton(onClick = if (paused) onResume else onPause) {
          Icon(if (paused) AppIcons.Play else AppIcons.Pause, contentDescription = if (paused) "继续" else "暂停", tint = Color.White, modifier = Modifier.size(20.dp))
        }
        IconButton(onClick = onStop) {
          Icon(AppIcons.Stop, contentDescription = "退出播放", tint = Color(0xFFF87171), modifier = Modifier.size(20.dp))
        }
        IconButton(onClick = onExit) {
          Icon(AppIcons.FullscreenExit, contentDescription = "退出全屏", tint = Color.White, modifier = Modifier.size(20.dp))
        }
      }
    }
  }
}

/**
 * 共享 ExoPlayer 渲染面：
 * - [onRelease] 显式解绑 `view.player = null`，防止竖屏/横屏切换时旧 PlayerView 悬空占用 Surface；
 * - [onControllerVisibilityChanged] 将原生控制器显隐实时同步给 Compose 顶栏。
 */
@OptIn(UnstableApi::class)
@Composable
fun StreamPlayerSurface(
  player: ExoPlayer,
  onControllerVisibilityChanged: ((Boolean) -> Unit)? = null,
) {
  AndroidView(
    modifier = Modifier.fillMaxSize(),
    factory = { ctx ->
      PlayerView(ctx).apply {
        this.player = player
        useController = true
        controllerShowTimeoutMs = 4000
        setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
        if (onControllerVisibilityChanged != null) {
          setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
              onControllerVisibilityChanged(visibility == View.VISIBLE)
            },
          )
        }
      }
    },
    update = { view ->
      if (view.player !== player) view.player = player
    },
    onRelease = { view ->
      view.setControllerVisibilityListener(null as PlayerView.ControllerVisibilityListener?)
      view.player = null
    },
  )
}
