package com.bitseed.magnetviewer.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlaybackProgressStoreTest {
  @get:Rule val tmp = TemporaryFolder()
  private val hash = "a".repeat(40)
  private val store = PlaybackProgressStore

  @Test fun boundaries() {
    assertFalse(shouldResume(4999, 0))
    assertTrue(shouldResume(5000, -1))
    assertTrue(shouldResume(5000, 10001))
    assertFalse(shouldResume(5000, 10000))
    assertFalse(shouldResume(190000, 200000))
    assertTrue(shouldResume(189999, 200000))
    assertFalse(shouldResume(Long.MAX_VALUE, 20_000))
  }

  @Test fun atomicRoundTripAndClearOnlyFinishedEpisode() {
    val dir = tmp.root
    store.save(dir, hash.uppercase(), 1, 6000, 60000, 123)
    store.save(dir, hash, 2, 12000, 60000, 124)
    assertEquals(PlaybackProgress(6000, 60000, 123), store.load(dir, hash, 1))
    store.save(dir, hash, 1, 56000, 60000)
    assertNull(store.load(dir, hash, 1))
    assertEquals(12000L, store.load(dir, hash, 2)?.positionMs)
    assertEquals(listOf(".playback_pos.json"), dir.list()!!.toList())
    store.save(dir, hash, 2, 0, 60000)
    assertNull(store.load(dir, hash, 2))
  }

  @Test fun evictionUsesTimeNotKeyOrder() {
    val dir = tmp.root
    val existing = (0 until 200).associate { i ->
      "$hash:$i" to Jv.Obj(mapOf("positionMs" to Jv.Num(5000.0), "durationMs" to Jv.Num(0.0),
        "updatedAtMs" to Jv.Num(200.0 - i)))
    }
    dir.resolve(".playback_pos.json").writeText(Jv.Obj(existing).encode())
    store.save(dir, hash, 200, 7000, 0, 201)
    assertNull(store.load(dir, hash, 199))
    assertNotNull(store.load(dir, hash, 200))
    assertEquals(200, parseJv(dir.resolve(".playback_pos.json").readText()).asObj()!!.fields.size)
  }

  @Test fun rejectsMalformedAndPreservesGoodSiblings() {
    val file = tmp.root.resolve(".playback_pos.json")
    for (text in listOf("{", "{}", "[]", " ".repeat(131073))) {
      file.writeText(text)
      assertNull(store.load(tmp.root, hash, 1))
    }
    for (bad in listOf("-1", "6000.5", "1e30", "null", "\"7000\"")) {
      file.writeText("""{"$hash:1":{"positionMs":$bad,"durationMs":0,"updatedAtMs":2},
        "$hash:2":{"positionMs":6000,"durationMs":0,"updatedAtMs":2}}""")
      assertNull(store.load(tmp.root, hash, 1))
      assertNotNull(store.load(tmp.root, hash, 2))
    }
    assertNull(store.load(tmp.root, "garbage", 1))
    assertNull(store.load(tmp.root, hash, -1))
  }
}
