package com.bitseed.magnetviewer.ui.magnet

import kotlin.math.abs
import java.util.Locale

internal val PLAYBACK_SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)

internal fun MagnetUiState.togglePlayerPause() =
  if (previewIndex < 0) this else copy(playerPaused = !playerPaused)

internal fun byteTarget(size: Long, fraction: Float) =
  (size.toDouble() * fraction.coerceIn(0f, 1f)).toLong().coerceIn(0, (size - 1).coerceAtLeast(0))

internal fun retryDelayMs(attempt: Int): Long? =
  if (attempt in 1..3) 1000L shl (attempt - 1) else null

internal enum class DragMode { Seek, Brightness, Volume, Ignore }

internal fun dragMode(x: Float, dx: Float, dy: Float): DragMode = when {
  abs(dx) >= abs(dy) -> DragMode.Seek
  x < 1f / 3 -> DragMode.Brightness
  x > 2f / 3 -> DragMode.Volume
  else -> DragMode.Ignore
}

internal fun dragLevel(initial: Float, dy: Float) = (initial - dy).coerceIn(0f, 1f)

internal fun dragPosition(start: Long, duration: Long, dx: Float) =
  (start + (dx * minOf(120_000L, duration)).toLong()).coerceIn(0, duration.coerceAtLeast(0))

internal fun timeLabel(ms: Long): String {
  val s = ms.coerceAtLeast(0) / 1000
  return if (s >= 3600) String.format(Locale.ROOT, "%02d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
  else String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60)
}

internal fun speedLabel(kbps: Int) = if (kbps < 1024) "$kbps KB/s"
  else String.format(Locale.ROOT, "%.1f MB/s", kbps / 1024f)

internal fun pausedBufferLabel(progress: Float, kbps: Int) =
  "已暂停播放 · 后台缓冲中 ${(progress * 100).toInt()}% · ${speedLabel(kbps)}"

internal fun shouldPrefetch(last: Long, now: Long) = now - last >= 250
