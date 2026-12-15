package com.bitseed.magnetviewer.data

import java.io.File

/**
 * 解析历史持久化（对齐桌面 `core/config.py: RECENT_LIMIT = 15`，纯 JVM 可测）。
 *
 * - 内部互斥锁保护读-改-写，消除 `resolve()` 与 `onMetadataReady()` 并发覆写竞态；
 * - 忽略大小写匹配 `magnet:?`（支持 `MAGNET:?`），并兼容 40 位 hex 与 32 位 Base32 btih。
 */
data class HistoryItem(
  val source: String,
  val title: String,
  val timestampMs: Long = 0L,
)

object HistoryStore {
  const val FILE_NAME = ".recent_history.json"
  const val MAX_ITEMS = 15
  private const val MAX_SOURCE_LEN = 4096
  private val ioLock = Any()

  private val MAGNET_REGEX = Regex("magnet:\\?[^\\s<>\"']+", RegexOption.IGNORE_CASE)
  private val DN_REGEX = Regex("[?&]dn=([^&]+)", RegexOption.IGNORE_CASE)
  private val BTIH_REGEX = Regex("btih:([0-9a-zA-Z]{12,})", RegexOption.IGNORE_CASE)

  fun load(cacheRoot: File): List<HistoryItem> =
    synchronized(ioLock) { loadLocked(cacheRoot) }

  fun push(
    cacheRoot: File,
    source: String,
    title: String = "",
    nowMs: Long = System.currentTimeMillis(),
  ): List<HistoryItem> =
    synchronized(ioLock) {
      val clean = source.trim()
      if (clean.isEmpty() || clean.length > MAX_SOURCE_LEN) return loadLocked(cacheRoot)
      val existing = loadLocked(cacheRoot)
      val prevTitle = existing.firstOrNull { it.source == clean }?.title.orEmpty()
      val label = title.trim().ifEmpty { prevTitle }.ifEmpty { extractDisplayName(clean) }
      val cur = existing.filterNot { it.source == clean }
      val next = (listOf(HistoryItem(clean, label, nowMs)) + cur).take(MAX_ITEMS)
      saveLocked(cacheRoot, next)
      next
    }

  fun clear(cacheRoot: File) {
    synchronized(ioLock) {
      runCatching { File(cacheRoot, FILE_NAME).delete() }
    }
  }

  private fun loadLocked(cacheRoot: File): List<HistoryItem> {
    val file = File(cacheRoot, FILE_NAME)
    if (!file.isFile) return emptyList()
    return try {
      val arr = parseJv(file.readText(Charsets.UTF_8)).asArr() ?: return emptyList()
      arr.items.mapNotNull { entry ->
        val obj = entry.asObj() ?: return@mapNotNull null
        val src = obj.strOr("source").trim()
        if (src.isEmpty()) return@mapNotNull null
        val title = obj.strOr("title").trim().ifEmpty { extractDisplayName(src) }
        val ts = (obj.field("ts") as? Jv.Num)?.value?.toLong() ?: 0L
        HistoryItem(source = src, title = title, timestampMs = ts)
      }.take(MAX_ITEMS)
    } catch (_: Throwable) {
      emptyList()
    }
  }

  private fun saveLocked(cacheRoot: File, items: List<HistoryItem>) {
    val jv = Jv.Arr(
      items.map {
        Jv.Obj(
          linkedMapOf(
            "source" to Jv.Str(it.source),
            "title" to Jv.Str(it.title),
            "ts" to Jv.Num(it.timestampMs.toDouble()),
          ),
        )
      },
    )
    val bytes = jv.encode().toByteArray(Charsets.UTF_8)
    runCatching { atomicWriteBytes(File(cacheRoot, FILE_NAME), bytes) }
  }

  /** 从磁力链提取 `dn=` 显示名或简短 hash（兼容 hex 与 Base32），用于历史芯片展示。 */
  fun extractDisplayName(source: String): String {
    val trimmed = source.trim()
    val dn = DN_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
    if (!dn.isNullOrBlank()) {
      return runCatching { java.net.URLDecoder.decode(dn, "UTF-8") }.getOrDefault(dn)
    }
    val btih = BTIH_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
    if (!btih.isNullOrBlank()) return "磁力资源 ${btih.take(10).lowercase()}…"
    return trimmed.take(32)
  }

  /** 从任意剪贴板文本中抽取第一条 `magnet:?...` 链接（忽略大小写）。 */
  fun extractMagnetFromText(text: String?): String? {
    if (text.isNullOrBlank()) return null
    return MAGNET_REGEX.find(text)?.value?.trim()
  }
}
