package com.bitseed.magnetviewer.engine

internal data class UtpPolicy(val outgoing: Boolean, val incoming: Boolean)
internal fun utpPolicy(mode: String, proxy: Boolean) =
  UtpPolicy(mode != "tcp_only", mode != "tcp_only" && !proxy)

internal data class PeerSample(val ip: String, val client: String, val down: Int, val utp: Boolean)

internal fun peerAddress(endpoint: String): String =
  endpoint.removePrefix("tcp://").substringBeforeLast(':').removeSurrounding("[", "]")

internal fun peerSummary(samples: List<PeerSample>): String {
  val v6 = samples.count { ':' in it.ip }
  val utp = samples.count { it.utp }
  val v4 = samples.size - v6
  val tcp = samples.size - utp
  return "IPv6 $v6 / IPv4 $v4 · TCP $tcp / uTP $utp"
}

internal class AntiLeechFilter {
  private val signature = Regex(
    """(?i)(?:^|[\s/(-])(?:xunlei|xl00|thunder|baidu|offline downloader|qqdownload|xfplay|stellarplayer|cacao|gt0002|dt/torrent)(?![a-z])"""
  )
  private val denied = linkedSetOf<String>()
  val ips: Set<String> get() = denied

  fun update(samples: List<PeerSample>): Boolean {
    // 共享 NAT 或多任务时，优先保护同 IP 的正常连接。
    val safe = samples.filter { it.down >= 4096 || !signature.containsMatchIn(it.client) }.mapTo(hashSetOf()) { it.ip }
    val before = denied.toSet()
    denied.removeAll(safe)
    for (peer in samples) {
      if (peer.ip.isBlank() || peer.ip in safe) continue
      denied.add(peer.ip)
      if (denied.size > 512) denied.remove(denied.first())
    }
    return before != denied
  }

  fun clear() = denied.clear()
}
