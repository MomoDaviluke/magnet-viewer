package com.bitseed.magnetviewer.core.model

private val language = Regex("""\.(chs|cht|zh|en|eng|sc|tc)$""", RegexOption.IGNORE_CASE)

fun subtitleMime(ext: String): String? = when (ext.lowercase()) {
  ".srt" -> "application/x-subrip"
  ".ass", ".ssa" -> "text/x-ssa"
  ".vtt" -> "text/vtt"
  else -> null
}

fun findMatchingSubtitles(target: TorrentFile, allFiles: List<TorrentFile>): List<TorrentFile> {
  if (!target.isVideo) return emptyList()
  val folder = target.path.substringBeforeLast('/', "")
  val stem = target.name.substringBeforeLast('.')
  return allFiles.filter {
    !it.isPad && it.size in 1..5L * 1024 * 1024 && subtitleMime(it.ext) != null &&
      it.path.substringBeforeLast('/', "") == folder
  }.sortedByDescending {
    it.name.substringBeforeLast('.').replace(language, "").equals(stem, ignoreCase = true)
  }.take(4)
}

private val parts = Regex("[0-9]+|[^0-9]+")

fun sortedVideoEpisodes(allFiles: List<TorrentFile>): List<TorrentFile> =
  allFiles.filter { it.isVideo && !it.isPad }.sortedWith { a, b ->
    val left = parts.findAll(a.path.lowercase()).iterator()
    val right = parts.findAll(b.path.lowercase()).iterator()
    while (left.hasNext() && right.hasNext()) {
      val x = left.next().value
      val y = right.next().value
      val cmp = if (x.first().isDigit() && y.first().isDigit()) {
        val m = x.trimStart('0')
        val n = y.trimStart('0')
        if (m.length != n.length) m.length.compareTo(n.length) else m.compareTo(n)
      } else x.compareTo(y)
      if (cmp != 0) return@sortedWith cmp
    }
    left.hasNext().compareTo(right.hasNext())
  }

fun nextEpisode(episodes: List<TorrentFile>, index: Int): TorrentFile? {
  val current = episodes.indexOfFirst { it.index == index }
  return if (current < 0) null else episodes.getOrNull(current + 1)
}
