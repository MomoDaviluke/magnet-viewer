package com.bitseed.magnetviewer.data

import java.io.File

data class PlaybackProgress(val positionMs: Long, val durationMs: Long, val updatedAtMs: Long)

fun shouldResume(positionMs: Long, durationMs: Long): Boolean =
  positionMs >= 5_000 && (durationMs <= 0 || (positionMs < durationMs * 0.95 && durationMs - positionMs > 5_000))

object PlaybackProgressStore {
  private const val NAME = ".playback_pos.json"
  private const val LIMIT = 200
  private const val MAX_SAFE = 9_007_199_254_740_991L

  private fun key(hash: String, index: Int): String? =
    normalizeInfoHash(hash)?.takeIf { index >= 0 }?.let { "$it:$index" }

  private fun Jv.number(name: String): Long? {
    val n = (field(name) as? Jv.Num)?.value ?: return null
    return n.toLong().takeIf { it in 0..MAX_SAFE && it.toDouble() == n }
  }

  private fun read(root: File): Map<String, PlaybackProgress> {
    val file = File(root, NAME)
    if (!file.isFile || file.length() !in 1..131072L) return emptyMap()
    val entries = parseJv(file.readText()).asObj()?.fields ?: return emptyMap()
    return entries.mapNotNull { (id, obj) ->
      val index = id.substringAfter(':').toIntOrNull() ?: return@mapNotNull null
      if (key(id.substringBefore(':'), index) != id) return@mapNotNull null
      val pos = obj.number("positionMs") ?: return@mapNotNull null
      val duration = obj.number("durationMs") ?: return@mapNotNull null
      val updated = obj.number("updatedAtMs") ?: return@mapNotNull null
      if (!shouldResume(pos, duration)) return@mapNotNull null
      id to PlaybackProgress(pos, duration, updated)
    }.sortedByDescending { it.second.updatedAtMs }.take(LIMIT).toMap()
  }

  @Synchronized
  fun load(root: File, hash: String, index: Int): PlaybackProgress? =
    key(hash, index)?.let { read(root)[it] }

  @Synchronized
  fun save(root: File, hash: String, index: Int, positionMs: Long, durationMs: Long, now: Long = System.currentTimeMillis()) {
    val id = key(hash, index) ?: return
    if (now !in 0..MAX_SAFE || positionMs !in 0..MAX_SAFE || durationMs > MAX_SAFE) return
    val records = read(root).toMutableMap()
    if (shouldResume(positionMs, durationMs)) {
      records[id] = PlaybackProgress(positionMs, durationMs.coerceAtLeast(0), now)
    } else if (records.remove(id) == null) return
    if (records.size > LIMIT) records.remove(records.minBy { it.value.updatedAtMs }.key)
    val json = Jv.Obj(records.mapValues { (_, p) ->
      Jv.Obj(mapOf(
        "positionMs" to Jv.Num(p.positionMs.toDouble()),
        "durationMs" to Jv.Num(p.durationMs.toDouble()),
        "updatedAtMs" to Jv.Num(p.updatedAtMs.toDouble()),
      ))
    })
    atomicWriteBytes(File(root, NAME), json.encode().toByteArray())
  }
}
