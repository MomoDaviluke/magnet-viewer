package com.bitseed.magnetviewer.data

import com.bitseed.magnetviewer.core.states.mergeTrackers
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val LIMIT = 128 * 1024
private val mirrors = listOf(
  "https://cf.trackerslist.com/best.txt",
  "https://gcore.jsdelivr.net/gh/XIU2/TrackersListCollection@master/best.txt",
  "https://cdn.jsdelivr.net/gh/XIU2/TrackersListCollection@master/best.txt",
)

private fun validTracker(raw: String): Boolean = runCatching {
  val u = URI(raw)
  if (u.scheme !in listOf("udp", "http", "https") || u.userInfo != null || u.fragment != null) return false
  val host = u.host?.removeSurrounding("[", "]")?.trimEnd('.')?.lowercase() ?: return false
  if (u.port !in 1..65535 && (u.port != -1 || u.scheme == "udp" || u.authority.endsWith(":"))) return false
  if ('%' in host || host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) return false
  if (':' !in host) {
    val parts = host.split('.')
    if (!parts.all { it.matches(Regex("([0-9]+|0x[0-9a-f]+)")) }) return '.' in host
    if (parts.size != 4 || parts.any { it.toIntOrNull() !in 0..255 || it.toInt().toString() != it }) return false
  }
  val ip = InetAddress.getByName(host)
  val bytes = ip.address
  val first = bytes[0].toInt() and 255
  !ip.isAnyLocalAddress && !ip.isLoopbackAddress && !ip.isSiteLocalAddress &&
    !ip.isLinkLocalAddress && !ip.isMulticastAddress &&
    if (bytes.size == 16) first in 32..63
    else first in 1..223 && !(first == 100 && bytes[1].toInt() in 64..127)
}.getOrDefault(false)

internal fun parseSubscription(body: String): List<String> {
  val (udp, web) = body.lineSequence().map { it.trim() }.filter { it.length in 1..1024 }
    .distinct().filter(::validTracker).partition { it.startsWith("udp:") }
  return buildList<String> {
    for (i in 0 until maxOf(udp.size, web.size)) {
      web.getOrNull(i)?.let { add(it) }
      udp.getOrNull(i)?.let { add(it) }
      if (size >= 80) break
    }
  }.take(80)
}

internal fun subscribedTrackers(existing: Collection<String>?, enabled: Boolean, urls: List<String>) =
  (mergeTrackers(existing, enabled) + if (enabled) urls else emptyList()).distinct().take(90)

@Serializable
internal data class Subscription(val updated: Long = 0, val urls: List<String> = emptyList()) {
  fun fresh(now: Long) = urls.isNotEmpty() && now - updated in 0L until 86_400_000L
}

internal fun boundedBody(input: InputStream): String {
  val bytes = ByteArray(LIMIT + 1)
  var n = 0
  while (n <= LIMIT) {
    val read = input.read(bytes, n, bytes.size - n)
    if (read < 0) return String(bytes, 0, n, Charsets.UTF_8)
    n += read
  }
  error("订阅超过 128 KiB")
}

internal class TrackerSubscriptionStore(root: File) {
  private val file = File(root, ".trackers_cache.json")
  @Volatile private var connection: HttpURLConnection? = null

  fun cancel() = connection?.disconnect()

  fun load(): Subscription = runCatching {
    require(file.length() in 1L..LIMIT.toLong())
    val cache = Json.decodeFromString<Subscription>(file.readText())
    cache.copy(urls = parseSubscription(cache.urls.joinToString("\n")))
  }.getOrDefault(Subscription())

  private fun fetch(url: String, allowed: () -> Boolean): String {
    val c = URL(url).openConnection() as HttpURLConnection
    connection = c
    try {
      c.instanceFollowRedirects = false
      c.connectTimeout = 4000
      c.readTimeout = 4000
      check(allowed() && c.responseCode == 200)
      return c.inputStream.use(::boundedBody)
    } finally {
      connection = null
      c.disconnect()
    }
  }

  @Synchronized
  fun refresh(allowed: () -> Boolean, request: (String, () -> Boolean) -> String = ::fetch): Subscription? {
    for (url in mirrors) {
      if (!allowed()) return null
      val urls = runCatching { parseSubscription(request(url, allowed)) }.getOrNull()
      if (urls.isNullOrEmpty()) continue
      if (!allowed()) return null
      val cache = Subscription(System.currentTimeMillis(), urls)
      val temp = File.createTempFile(".trackers", ".tmp", file.parentFile)
      try {
        temp.writeText(Json.encodeToString(cache))
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
      } finally {
        temp.delete()
      }
      return cache
    }
    return null
  }
}
