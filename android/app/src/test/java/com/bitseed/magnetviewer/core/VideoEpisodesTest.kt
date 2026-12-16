package com.bitseed.magnetviewer.core

import com.bitseed.magnetviewer.core.model.*
import org.junit.Assert.*
import org.junit.Test

class VideoEpisodesTest {
  private fun file(i: Int, name: String, size: Long = 100) = TorrentFile(i, name, size, 0, 0, 1)

  @Test fun languageMatchesFirstThenSameDirectoryWithCap() {
    val target = file(0, "D/Ep.2.mp4")
    val subs = listOf(file(1, "D/extra.srt"), file(2, "D/ep.2.CHS.SRT"),
      file(3, "D/Ep.2.eng.aSs"), file(4, "Other/Ep.2.ssa"), file(5, "D/Ep.2.vtt"),
      file(6, "D/extra2.ssa"), file(7, "D/Ep.2.srt", 0), file(8, "D/Ep.2.srt", 5242881))
    assertEquals(listOf(2, 3, 5, 1), findMatchingSubtitles(target, subs).map { it.index })
    assertTrue(findMatchingSubtitles(target, listOf(file(1, "D/Ep.2.txt"))).isEmpty())
    assertEquals(1, findMatchingSubtitles(file(0, "x.mkv"), listOf(file(1, "x.ssa", 5242880))).size)
  }

  @Test fun mapsMime() {
    assertEquals("text/x-ssa", subtitleMime(".ASS"))
    assertEquals("text/x-ssa", subtitleMime(".ssa"))
    assertEquals("text/vtt", subtitleMime(".VTT"))
    assertEquals("application/x-subrip", subtitleMime(".srt"))
    assertNull(subtitleMime(".txt"))
  }

  @Test fun numericEpisodesAndEndOfList() {
    val files = listOf(file(2, "EP10.mkv"), file(4, "第10集.mp4"), file(1, "EP2.mkv"),
      file(3, "第2集.mp4"), file(8, ".pad/EP1.mkv"), file(9, "EP2.srt"))
    val episodes = sortedVideoEpisodes(files)
    assertEquals(listOf(1, 2, 3, 4), episodes.map { it.index })
    assertEquals(2, nextEpisode(episodes, 1)?.index)
    assertNull(nextEpisode(episodes, 4))
    assertNull(nextEpisode(episodes, 99))
  }
}
