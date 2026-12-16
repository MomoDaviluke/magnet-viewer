package com.bitseed.magnetviewer.ui.magnet

import android.app.Activity
import android.media.AudioManager
import android.provider.Settings
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun Modifier.playerGestures(
  session: StreamSession,
  fullscreen: Boolean,
  toggle: () -> Unit,
  tap: () -> Unit,
  feedback: (String) -> Unit,
  boost: (Boolean) -> Unit,
  preview: (Long?) -> Unit,
  seek: (Long) -> Unit,
): Modifier {
  val context = LocalContext.current
  val window = (context as? Activity)?.window
  val audio = remember(context) { context.getSystemService(AudioManager::class.java) }
  val player = session.player
  val currentSeek by rememberUpdatedState(seek)
  val currentPreview by rememberUpdatedState(preview)
  val currentToggle by rememberUpdatedState(toggle)
  DisposableEffect(window, fullscreen) {
    val original = window?.attributes?.screenBrightness
    onDispose {
      if (fullscreen && original != null) window.attributes = window.attributes.apply { screenBrightness = original }
    }
  }
  val taps = pointerInput(session, fullscreen) {
    var holding = false
    detectTapGestures(
      onTap = { tap() },
      onDoubleTap = {
        feedback(if (player.playWhenReady) "Ⅱ  暂停" else "▶  播放")
        currentToggle()
      },
      onLongPress = if (!fullscreen) null else ({
        holding = true
        player.setPlaybackSpeed(2f)
        boost(true)
      }),
      onPress = {
        try {
          tryAwaitRelease()
        } finally {
          if (holding) {
            holding = false
            player.setPlaybackSpeed(session.speed)
            boost(false)
          }
        }
      },
    )
  }
  if (!fullscreen) return taps
  return taps.pointerInput(session) {
    var mode: DragMode? = null
    var origin = Offset.Zero
    var delta = Offset.Zero
    var start = 0L
    var target = 0L
    var level = 0f
    val music = AudioManager.STREAM_MUSIC
    val max = audio.getStreamMaxVolume(music).coerceAtLeast(1)
    detectDragGestures(
      onDragStart = {
        origin = it
        delta = Offset.Zero
        mode = null
        start = player.currentPosition
      },
      onDragCancel = { currentPreview(null) },
      onDragEnd = {
        if (mode == DragMode.Seek && player.duration > 0) currentSeek(target)
        currentPreview(null)
      },
    ) { change, amount ->
      change.consume()
      delta += amount
      if (mode == null) {
        mode = dragMode(origin.x / size.width, delta.x, delta.y)
        level = if (mode == DragMode.Volume) audio.getStreamVolume(music).toFloat() / max
        else window?.attributes?.screenBrightness?.takeIf { it >= 0 } ?:
          (Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f)
      }
      val value = dragLevel(level, delta.y / size.height)
      when (mode) {
        DragMode.Seek -> if (player.duration > 0) {
          target = dragPosition(start, player.duration, delta.x / size.width)
          currentPreview(target)
          val diff = target - start
          feedback("${timeLabel(target)}  (${if (diff < 0) "−" else "+"}${timeLabel(abs(diff))})")
        }
        DragMode.Volume -> {
          val volume = (value * max).roundToInt()
          try {
            audio.setStreamVolume(music, volume, 0)
            feedback("🔊  音量 ${volume * 100 / max}%")
          } catch (_: SecurityException) {
            feedback("系统限制音量调整")
          }
        }
        DragMode.Brightness -> if (window != null) {
          window.attributes = window.attributes.apply { screenBrightness = value.coerceAtLeast(0.01f) }
          feedback("☀  亮度 ${(value * 100).roundToInt()}%")
        }
        else -> Unit
      }
    }
  }
}
