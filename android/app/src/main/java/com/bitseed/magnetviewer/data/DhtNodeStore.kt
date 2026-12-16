package com.bitseed.magnetviewer.data

import java.io.File
import java.net.Inet6Address
import java.net.InetAddress

internal class DhtNodeStore(root: File) {
  private val file = File(root, ".dht_nodes.json")

  // 只接受数字地址，绝不解析主机名。IPv6 仅接受全球单播。
  private fun parse(value: String): Pair<String, Int>? {
    val port = value.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    val ip = value.substringBeforeLast(':')
    if (':' in ip) {
      if (!ip.matches(Regex("[0-9a-fA-F:]{3,39}"))) return null
      val addr = runCatching { InetAddress.getByName(ip) }.getOrNull() as? Inet6Address ?: return null
      val bytes = addr.address
      if (bytes[0].toInt() !in 32..63 || addr.hostAddress.orEmpty().startsWith("2001:db8:")) return null
    } else {
      val parts = ip.split('.').map { part ->
        part.toIntOrNull()?.takeIf { it in 0..255 && it.toString() == part } ?: return null
      }
      if (parts.size != 4) return null
      val (a, b, c) = parts
      if (a in listOf(0, 10, 127) || a >= 224 || a == 100 && b in 64..127 ||
        a == 169 && b == 254 || a == 172 && b in 16..31 ||
        a == 192 && (b == 168 || b == 0 || b == 88 && c == 99) ||
        a == 198 && (b in 18..19 || b == 51 && c == 100) ||
        a == 203 && b == 0 && c == 113) return null
    }
    return ip to port
  }

  fun load(): List<Pair<String, Int>> {
    if (file.length() !in 1..8192) return emptyList()
    return parseJv(file.readText()).asArr()?.items.orEmpty()
      .mapNotNull { (it as? Jv.Str)?.value?.let(::parse) }.distinct().take(64)
  }

  fun save(nodes: List<String>) {
    val valid = nodes.mapNotNull(::parse).distinct().take(64)
    if (valid.isEmpty()) return
    val json = valid.joinToString(",", "[", "]") { (ip, port) -> "\"$ip:$port\"" }
    atomicWriteBytes(file, json.toByteArray())
  }
}
