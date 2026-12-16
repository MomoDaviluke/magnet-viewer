package com.bitseed.magnetviewer.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DhtNodeStoreTest {
  @get:Rule val temp = TemporaryFolder()

  @Test fun rejectsInvalidAndPrivateEndpointsAndBoundsStorage() {
    val store = DhtNodeStore(temp.root)
    store.save(listOf("localhost:1", "127.0.0.1:1", "10.0.0.1:1", "100.64.0.1:1",
      "192.168.0.1:1", "::1:1", "fc00::1:1", "8.8.8.8:0", "8.8.8.8:65536", "1.1.1.1:42", "1.1.1.1:42"))
    assertEquals(listOf("1.1.1.1" to 42), store.load())
    store.save((1..100).map { "8.8.8.8:$it" })
    assertEquals(64, store.load().size)
    temp.root.resolve(".dht_nodes.json").writeText("bad")
    assertTrue(store.load().isEmpty())
  }
}
