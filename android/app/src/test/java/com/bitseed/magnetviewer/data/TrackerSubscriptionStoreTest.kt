package com.bitseed.magnetviewer.data

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.bitseed.magnetviewer.core.states.trackersFor
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TrackerSubscriptionStoreTest {
  @get:Rule val root = TemporaryFolder()
  private val url = "https://tracker.example.org/announce"

  @Test fun androidOnlyPreferences() {
    val defaults = AppSettings.from(mutablePreferencesOf())
    assertTrue(defaults.antiLeech)
    assertEquals("auto", defaults.transportMode)
    assertEquals("auto", defaults.copy(transportMode = "bad").sanitized().transportMode)
    val saved = defaults.copy(transportMode = "tcp_only", antiLeech = false)
    assertEquals(saved, AppSettings.from(writeSettings(mutablePreferencesOf(), saved)))
    assertFalse(SettingsKeys.TRANSPORT in SettingsKeys.ALL || SettingsKeys.ANTI_LEECH in SettingsKeys.ALL)
  }

  @Test fun proxyAndOptOutNeverFetch() {
    assertTrue(AppSettings().canRefreshTrackers())
    assertFalse(AppSettings(extraTrackers = false).canRefreshTrackers())
    for (type in listOf("socks5", "http")) {
      assertFalse(AppSettings(proxyType = type, proxyHost = "example.org").canRefreshTrackers())
      assertFalse(AppSettings(proxyType = type).canRefreshTrackers())
    }
    var allowed = true
    var calls = 0
    val result = TrackerSubscriptionStore(root.root).refresh({ allowed }) { _, _ ->
      calls++
      allowed = false
      error("proxy switched")
    }
    assertNull(result)
    assertEquals(1, calls)
  }

  @Test fun sanitize() {
    val invalid = listOf("localhost", "host.local", "127.1", "2130706433", "0x7f000001", "127.0.0.1",
      "10.1.2.3", "172.31.0.1", "192.168.1.1", "169.254.169.254", "[::1]", "[fc00::1]", "[fe80::2]",
      "[::ffff:127.0.0.1]", "100.64.0.1", "user@foo.example", "example.org:65536")
    val body = invalid.joinToString("\n") { "http://$it/a" }
    assertEquals(listOf(url), parseSubscription("$body\n#comment\n\n ftp://foo.org\n$url\n $url "))
  }

  @Test fun balancedAndMerged() {
    val body = (1..100).joinToString("\n") { "udp://t$it.org:80/a" } + "\n" +
      (1..100).joinToString("\n") { "https://t$it.org/a" }
    val urls = parseSubscription(body)
    assertEquals(80, urls.size)
    assertEquals(40, urls.count { it.startsWith("udp:") })
    val merged = subscribedTrackers(listOf(url, url), true, urls)
    assertEquals(90, merged.size)
    assertEquals(listOf(url) + trackersFor(true), merged.take(1 + trackersFor(true).size))
    assertEquals(trackersFor(false), subscribedTrackers(null, false, urls))
  }

  @Test fun mirrorFallbackAtomicCacheAndPrivacy() {
    val store = TrackerSubscriptionStore(root.root)
    var calls = 0
    assertNull(store.refresh({ false }) { _, _ -> calls++; url })
    assertEquals(0, calls)
    val cache = store.refresh({ true }) { _, _ -> if (++calls == 1) error("timeout") else url }!!
    assertEquals(2, calls)
    assertEquals(cache, store.load())
    assertTrue(cache.fresh(cache.updated + 86_399_999))
    assertFalse(cache.fresh(cache.updated + 86_400_000))
    assertNull(store.refresh({ true }) { _, _ -> "bad" })
    assertEquals(cache, store.load())
    assertEquals(listOf(".trackers_cache.json"), root.root.list()!!.toList())
  }

  @Test fun responseLimit() {
    val limit = 128 * 1024
    assertEquals(limit, boundedBody(ByteArray(limit).inputStream()).length)
    assertTrue(runCatching { boundedBody(ByteArray(limit + 1).inputStream()) }.isFailure)
  }
}
