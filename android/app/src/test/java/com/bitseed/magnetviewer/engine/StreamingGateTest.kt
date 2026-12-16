package com.bitseed.magnetviewer.engine

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class StreamingGateTest {
  private fun box(type: String, size: Int = 8, large: Long = 16) =
    ByteBuffer.allocate(if (size == 1) 16 else 8).apply {
      putInt(size)
      put(type.toByteArray())
      if (size == 1) putLong(large)
    }.array()

  @Test fun fastStartRecognizesOnlyTopLevelBeforeMedia() {
    assertTrue(hasFastStartMoov(box("ftyp") + box("moov", 300_000)))
    assertTrue(hasFastStartMoov(box("free", 1) + box("moov", 1, 1024)))
    assertFalse(hasFastStartMoov(box("mdat") + box("moov")))
    assertFalse(hasFastStartMoov(box("free", 16) + box("moov")))
    assertFalse(hasFastStartMoov(box("free", 0) + box("moov")))
  }

  @Test fun rejectsInvalidAndTruncatedBoxes() {
    for (bytes in listOf(
      byteArrayOf(), box("moov", 7), box("moov", 1, 15), box("free", -1) + box("moov"),
      box("moov", 1).copyOf(15), box("moov", 1, -1), box("free") + box("moov", 1, Long.MAX_VALUE),
    )) assertFalse(hasFastStartMoov(bytes))
  }

  @Test fun fastStartBypassesOnlyTailCheck() {
    assertFalse(gateReady(255, 256, true) { error("early tail query") })
    assertTrue(gateReady(256, 256, true) { error("faststart tail query") })
    assertFalse(gateReady(256, 256, false) { false })
    assertTrue(gateReady(256, 256, false) { true })
  }

  @Test fun adaptsAtTwoGiB() {
    assertEquals(999L, adaptiveGateContigBytes(999L))
    assertEquals(1L shl 20, adaptiveGateContigBytes((2L shl 30) - 1))
    assertEquals(2L shl 20, adaptiveGateContigBytes(2L shl 30))
  }

  @Test fun segmentRunsUseFileRelativeCoordinates() {
    assertEquals(listOf(0f to 0.25f, 0.5f to 1f), sampleSegments(9, 12) { it != 10 })
    assertTrue(sampleSegments(3, 2) { fail(); false }.isEmpty())
    assertTrue(sampleSegments(10, 12) { false }.isEmpty())
  }

  @Test fun samplingCostsAtMost256Probes() {
    var probes = 0
    assertEquals(listOf(0f to 1f), sampleSegments(0, Int.MAX_VALUE) { probes++; true })
    assertEquals(256, probes)
    assertEquals(listOf(0f to 1f / 512), sampleSegments(0, 511) { it == 0 })
  }
}
