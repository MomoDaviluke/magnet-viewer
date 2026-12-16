package com.bitseed.magnetviewer.engine

import com.bitseed.magnetviewer.core.states.*
import org.junit.Assert.*
import org.junit.Test

class MetadataRetryTest {
  @Test fun previewPreservesDownloadSelection() {
    val task = EngineTask("hash", 1, download = true, selected = listOf("a", "b"))
    task.selectPreview("c")
    assertEquals(listOf("a", "b"), task.selected)
    task.selected = emptyList()
    task.selectPreview("c")
    assertTrue(task.selected.isEmpty())
    assertEquals(STATE_DOWNLOADING, task.state)
  }

  @Test fun timeoutRestartsButManualPauseDoesNot() {
    val task = EngineTask("hash", 1, state = STATE_FAILED, error = "超时")
    assertTrue(task.restartMetadata(123))
    assertEquals(STATE_META_FETCH, task.state)
    assertEquals(123L, task.metaStartedMs)
    assertEquals("", task.error)
    task.state = STATE_PAUSED
    assertFalse(task.restartMetadata(456))
    assertEquals(STATE_PAUSED, task.state)
  }
}
