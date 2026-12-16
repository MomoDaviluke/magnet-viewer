package com.bitseed.magnetviewer.ui.magnet

import androidx.annotation.OptIn
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.delay

internal const val STREAM_CONNECT_TIMEOUT_MS = 5_000
internal const val STREAM_READ_TIMEOUT_MS = 25_000

class PlaybackActions(
  val toggle: () -> Unit,
  val pauseCache: () -> Unit,
  val resumeCache: () -> Unit,
  val stop: () -> Unit,
  val seek: (Float, Long) -> Unit,
  val scrub: (Float) -> Unit,
  val external: () -> Unit,
  val cycleSpeed: () -> Unit,
)

class StreamSession(val player: ExoPlayer) {
  var isBuffering by mutableStateOf(false)
  var attempt by mutableIntStateOf(0)
  var position by mutableLongStateOf(0L)
  var ready by mutableStateOf(false)
  var speed by mutableFloatStateOf(1f)
  var aspect by mutableIntStateOf(0)
  var error by mutableStateOf(false)
  var retryKey by mutableIntStateOf(0)
  fun retry() {
    attempt = 1
    retryKey++
  }
}

/** 会话跨横竖屏存活。换流立即取消旧流的恢复任务。 */
@Composable
@OptIn(UnstableApi::class)
internal fun rememberStreamExoPlayer(
  state: MagnetUiState,
  speed: Float,
  onStreamRecover: suspend () -> Unit,
): StreamSession {
  val ctx = LocalContext.current
  val player = remember {
    val http = DefaultHttpDataSource.Factory()
      .setConnectTimeoutMs(STREAM_CONNECT_TIMEOUT_MS)
      .setReadTimeoutMs(STREAM_READ_TIMEOUT_MS)
    ExoPlayer.Builder(ctx, DefaultRenderersFactory(ctx).setEnableDecoderFallback(true))
      .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 60_000, 1_500, 2_500).build())
      .setMediaSourceFactory(DefaultMediaSourceFactory(http))
      .build()
  }
  val url = state.streamUrl
  val session = remember(url, state.previewIndex) { StreamSession(player) }
  val paused by rememberUpdatedState(state.playerPaused)
  DisposableEffect(player) { onDispose { player.release() } }
  DisposableEffect(session) {
    val listener = object : Player.Listener {
      override fun onPlaybackStateChanged(playbackState: Int) {
        session.isBuffering = playbackState == Player.STATE_BUFFERING
        session.ready = playbackState == Player.STATE_READY
      }

      override fun onPlayerError(error: PlaybackException) {
        if (url.isEmpty()) return
        session.position = player.currentPosition.coerceAtLeast(0)
        session.error = true
        session.attempt++
        session.retryKey++
      }
    }
    player.stop()
    player.clearMediaItems()
    if (url.isNotEmpty()) {
      player.addListener(listener)
      player.setMediaItem(MediaItem.fromUri(url))
      player.prepare()
    }
    onDispose { player.removeListener(listener) }
  }
  LaunchedEffect(session, state.playerPaused) { player.playWhenReady = url.isNotEmpty() && !paused }
  LaunchedEffect(session, speed) {
    session.speed = speed
    player.setPlaybackSpeed(speed)
  }
  LaunchedEffect(session, state.seekSeq) {
    if (url.isNotEmpty() && state.seekSeq > 0) {
      session.position = state.seekMs
      player.seekTo(state.seekMs)
    }
  }
  LaunchedEffect(session, session.retryKey, state.cachePaused) {
    if (!session.error || state.cachePaused || url.isEmpty()) return@LaunchedEffect
    val wait = retryDelayMs(session.attempt) ?: return@LaunchedEffect
    onStreamRecover()
    delay(wait)
    session.error = false
    player.prepare()
    player.seekTo(session.position)
    player.playWhenReady = !paused
  }
  LaunchedEffect(session, session.ready) {
    if (session.ready) {
      delay(10_000) // 短暂 READY 后再次断流仍计入同一轮退避
      if (!session.error) session.attempt = 0
    }
  }
  return session
}
