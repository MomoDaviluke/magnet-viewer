package com.bitseed.magnetviewer.ui.magnet

import androidx.annotation.OptIn
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import android.net.Uri
import java.io.File
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.media3.datasource.DefaultDataSource
import com.bitseed.magnetviewer.core.model.nextEpisode
import com.bitseed.magnetviewer.data.shouldResume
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
  val episode: (Int) -> Unit,
  val pip: () -> Unit,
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
  var ended by mutableStateOf(false)
  var countdown by mutableIntStateOf(0)
  var resumedAt by mutableLongStateOf(0)
  var unsupportedAudio by mutableStateOf(false)
  var dismissedAudio by mutableStateOf(false)
  var tracks by mutableStateOf(Tracks.EMPTY)
  var played = false
  var selectionPanel by mutableStateOf("")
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
  model: MagnetViewModel,
): StreamSession {
  val ctx = LocalContext.current
  val player = remember {
    val http = DefaultHttpDataSource.Factory()
      .setConnectTimeoutMs(STREAM_CONNECT_TIMEOUT_MS)
      .setReadTimeoutMs(STREAM_READ_TIMEOUT_MS)
    ExoPlayer.Builder(ctx, DefaultRenderersFactory(ctx).setEnableDecoderFallback(true))
      .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 60_000, 1_500, 2_500).build())
      .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(ctx, http)))
      .build()
  }
  val url = state.streamUrl
  val session = remember(state.playbackKey, url.isNotEmpty()) {
    StreamSession(player)
  }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val next = remember(session) { nextEpisode(state.episodes, state.previewIndex) }
  val latest by rememberUpdatedState(state)

  fun save() {
    if (!session.played || url.isEmpty()) return
    val position = if (session.ended) 0L else player.currentPosition
    model.saveProgress(state.infoHash, state.previewIndex, position, player.duration)
  }
  val paused by rememberUpdatedState(state.playerPaused)
  DisposableEffect(player) { onDispose { player.release() } }
  DisposableEffect(session) {
    val listener = object : Player.Listener {
      override fun onPlaybackStateChanged(playbackState: Int) {
        session.isBuffering = playbackState == Player.STATE_BUFFERING
        session.ready = playbackState == Player.STATE_READY
        session.ended = playbackState == Player.STATE_ENDED
        if (session.ended) save()
      }

      override fun onTracksChanged(tracks: Tracks) {
        session.tracks = tracks
        session.unsupportedAudio = hasUnsupportedAudioTrack(
          tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO && it.isSupported },
          tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.map { it.isSupported },
        )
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
    if (url.isNotEmpty()) player.addListener(listener)
    onDispose {
      save()
      player.removeListener(listener)
    }
  }
  DisposableEffect(session, lifecycle) {
    val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) save() }
    lifecycle.addObserver(observer)
    onDispose { lifecycle.removeObserver(observer) }
  }

  // 同一集只替换媒体源，保留毫秒位置、播放意图与续播消费状态。
  LaunchedEffect(session, url, state.subtitles) {
    if (url.isEmpty() || session.ended) return@LaunchedEffect
    val at = if (session.error) session.position else player.currentPosition.coerceAtLeast(0)
    val subtitles = state.subtitles.mapIndexed { i, sub ->
      MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(File(sub.path)))
        .setMimeType(sub.mime).setLabel(sub.label)
        .setSelectionFlags(if (i == 0) C.SELECTION_FLAG_DEFAULT else 0).build()
    }
    session.error = false
    session.attempt = 0
    val media = MediaItem.Builder().setUri(url).setSubtitleConfigurations(subtitles).build()
    player.setMediaItem(media, at)
    player.prepare()
    player.playWhenReady = !paused
  }
  LaunchedEffect(session, session.ready) {
    if (!session.ready || session.played) return@LaunchedEffect
    session.played = true
    val saved = state.resumePoint ?: return@LaunchedEffect
    if (state.seekSeq != 0 || !shouldResume(saved.positionMs, player.duration)) return@LaunchedEffect
    val fraction = resumeFraction(saved.positionMs, player.duration, saved.durationMs)
    if (fraction != null) model.previewSeek(fraction, saved.positionMs) else player.seekTo(saved.positionMs)
    session.resumedAt = saved.positionMs
  }
  LaunchedEffect(session, session.resumedAt) {
    delay(6_000)
    session.resumedAt = 0
  }
  LaunchedEffect(session) {
    if (url.isEmpty()) return@LaunchedEffect
    var warmed = false
    var ticks = 0
    while (true) {
      if (!warmed && next != null && !latest.cachePaused &&
        shouldPrewarm(player.currentPosition, player.duration, latest.bufferPercent)) {
        warmed = model.prewarm(state.playbackGeneration, next)
      }
      delay(1000)
      if (player.isPlaying && ++ticks >= 5) {
        save()
        ticks = 0
      }
    }
  }
  LaunchedEffect(session, session.ended) {
    session.countdown = 0
    if (session.ended && next != null) {
      session.countdown = 3
      while (session.countdown > 0) {
        delay(1000)
        if (session.countdown == 0) return@LaunchedEffect
        session.countdown--
      }
      model.preview(next.index)
    }
  }
  LaunchedEffect(session, state.playerPaused) {
    player.playWhenReady = url.isNotEmpty() && !paused
    if (paused) save()
  }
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
  LaunchedEffect(session, session.retryKey, state.cachePaused, url, state.subtitles) {
    if (!session.error || state.cachePaused || url.isEmpty()) return@LaunchedEffect
    val wait = retryDelayMs(session.attempt) ?: return@LaunchedEffect
    model.onStreamRecover()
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
