package com.bitseed.magnetviewer.engine

import com.bitseed.magnetviewer.core.sched.*
import org.junit.Assert.*
import org.junit.Test

class NetworkAccelerationTest {
  private fun peer(client: String, down: Int = 0, ip: String = "1.1.1.1") =
    PeerSample(ip, client, down, false)

  @Test fun protectProductiveAndSharedAddresses() {
    val filter = AntiLeechFilter()
    for (name in listOf("Xunlei", "XL00", "Thunder", "Baidu", "Offline Downloader", "QQDownload",
      "Xfplay", "StellarPlayer", "cacao", "gt0002", "dt/torrent")) {
      assertTrue(filter.update(listOf(peer(name.lowercase(), 4095))))
      assertTrue(filter.update(listOf(peer(name, 4096))))
      assertTrue(filter.ips.isEmpty())
    }
    assertFalse(filter.update(listOf(peer("Thunder"), peer("qBittorrent"))))
    assertFalse(filter.update(listOf(peer("Thunderbird"), peer("Transmission"))))
  }

  @Test fun fifoAndDisable() {
    val filter = AntiLeechFilter()
    filter.update((0..512).map { peer("Xunlei", ip = "240e::$it") })
    assertEquals(512, filter.ips.size)
    assertFalse("240e::0" in filter.ips)
    filter.clear()
    assertTrue(filter.ips.isEmpty())
  }

  @Test fun endpointAndProtocolCounters() {
    val v6 = peerAddress("tcp://[240e::123]:443")
    val v4 = peerAddress("tcp://1.2.3.4:7890")
    assertEquals("240e::123", v6)
    assertEquals("1.2.3.4", v4)
    assertEquals("IPv6 1 / IPv4 1 · TCP 1 / uTP 1",
      peerSummary(listOf(peer("", ip = v4), PeerSample(v6, "", 0, true))))
  }

  @Test fun proxyAlwaysDisablesInbound() {
    assertEquals(UtpPolicy(true, true), utpPolicy("auto", false))
    assertEquals(UtpPolicy(true, false), utpPolicy("auto", true))
    for (proxy in listOf(true, false)) assertEquals(UtpPolicy(false, false), utpPolicy("tcp_only", proxy))
  }

  @Test fun tuning() {
    val ints = EngineTuning.ints
    assertEquals(listOf(250, 3000, 3000, 30, 8, 0), listOf("utp_target_delay", "utp_gain_factor",
      "utp_connect_timeout", "inactivity_timeout", "handshake_timeout", "mixed_mode_algorithm").map { ints[it] })
    assertEquals(true, EngineTuning.bools["strict_end_game_mode"])
    assertEquals(false, EngineTuning.bools["rate_limit_ip_overhead"])
    assertEquals(false, EngineTuning.bools["apply_ip_filter_to_trackers"])
  }

  @Test fun adaptiveWindowBounds() {
    fun pieces(started: Boolean, speed: Int) =
      windowPiecesForBudget(4 shl 20, adaptiveLookaheadBytes(started, speed))
    assertEquals(4, pieces(false, 9999))
    assertEquals(8, pieces(true, 2047))
    assertEquals(12, pieces(true, 2048))
    assertEquals(60, windowPiecesForBudget(1, Long.MAX_VALUE))
    assertEquals(4, windowPiecesForBudget(1, 0))
  }
}
