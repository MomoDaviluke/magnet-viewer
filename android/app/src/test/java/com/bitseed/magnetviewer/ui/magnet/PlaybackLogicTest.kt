package com.bitseed.magnetviewer.ui.magnet

import org.junit.Assert.*
import org.junit.Test

class PlaybackLogicTest {
  @Test fun playbackTogglePreservesBothCacheModes() {
    for (frozen in listOf(false, true)) {
      val state = MagnetUiState(previewIndex = 1, cachePaused = frozen)
      assertEquals(state.copy(playerPaused = true), state.togglePlayerPause())
      assertEquals(state, state.togglePlayerPause().togglePlayerPause())
    }
    val idle = MagnetUiState()
    assertSame(idle, idle.togglePlayerPause())
  }

  @Test fun prefetchThrottleAndPausedStatus() {
    assertTrue(shouldPrefetch(-250, 0))
    assertFalse(shouldPrefetch(10, 259))
    assertTrue(shouldPrefetch(10, 260))
    assertEquals("已暂停播放 · 后台缓冲中 50% · 2.5 MB/s", pausedBufferLabel(0.5f, 2560))
  }

  @Test fun retriesAreBounded() {
    assertEquals(listOf(null, 1000L, 2000L, 4000L, null), (0..4).map(::retryDelayMs))
  }

  @Test fun dragAxisAndThirds() {
    assertEquals(DragMode.Seek, dragMode(0.9f, -10f, 1f))
    assertEquals(DragMode.Volume, dragMode(0.9f, 1f, -10f))
    assertEquals(DragMode.Ignore, dragMode(0.5f, 1f, -10f))
    assertEquals(DragMode.Brightness, dragMode(0.1f, 1f, 10f))
    assertEquals(1f, dragLevel(0.9f, -1f), 0f)
    assertEquals(0f, dragLevel(0.1f, 1f), 0f)
  }

  @Test fun targetsClampAndKeepPrecision() {
    assertEquals(60_001L, dragPosition(1, 500_000, 0.5f))
    assertEquals(0L, dragPosition(10, 100, -1f))
    assertEquals(100L, dragPosition(10, 100, 1f))
    assertEquals(4_999_999_999L, byteTarget(5_000_000_000L, 1f))
    assertEquals("01:02:03", timeLabel(3_723_000))
    assertEquals("00:18", timeLabel(18_000))
    assertEquals(listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f), PLAYBACK_SPEEDS)
  }
}
