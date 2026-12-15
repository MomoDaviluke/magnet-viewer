package com.bitseed.magnetviewer.core

import com.bitseed.magnetviewer.IncomingLinkBus
import com.bitseed.magnetviewer.core.model.PieceMap
import com.bitseed.magnetviewer.core.states.BOOTSTRAP_TRACKERS
import com.bitseed.magnetviewer.core.states.FALLBACK_TRACKERS
import com.bitseed.magnetviewer.core.states.mergeTrackers
import com.bitseed.magnetviewer.data.FileExport
import com.bitseed.magnetviewer.data.HistoryStore
import com.bitseed.magnetviewer.data.RestoreSource
import com.bitseed.magnetviewer.data.TaskRecord
import com.bitseed.magnetviewer.data.TorrentImportHelper
import com.bitseed.magnetviewer.data.planRestore
import com.bitseed.magnetviewer.stream.PieceSource
import com.bitseed.magnetviewer.stream.StreamServer
import com.bitseed.magnetviewer.ui.components.isActiveTaskState
import com.bitseed.magnetviewer.ui.components.statusLabelZh
import com.bitseed.magnetviewer.ui.magnet.FileSelectionLogic
import com.bitseed.magnetviewer.ui.magnet.MagnetFileItem
import java.io.ByteArrayInputStream
import java.io.File
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 翻新专项单元测试：Tracker 合并去重、解析历史与剪贴板抽取、导出 MIME、中文状态映射、流服务 Keep-Alive。 */
class OverhaulFeaturesTest {
  @Test fun incomingRequiresExplicitSingleConfirmation() {
    var queued = 0
    IncomingLinkBus.postMagnet("magnet:?a\n\u202eb")
    val first = IncomingLinkBus.pending.value!!
    assertEquals("magnet:?ab", first.summary())
    IncomingLinkBus.postMagnet("magnet:?replacement")
    assertEquals(first, IncomingLinkBus.pending.value)
    IncomingLinkBus.dismiss(first)
    assertFalse(IncomingLinkBus.confirm(first) { queued++; true })
    assertEquals(0, queued)
    IncomingLinkBus.postMagnet("magnet:?second")
    val next = IncomingLinkBus.pending.value!!
    assertTrue(IncomingLinkBus.confirm(next) { queued++; true })
    assertFalse(IncomingLinkBus.confirm(next) { queued++; true })
    assertEquals(1, queued)
  }

  @Test fun simultaneousImportsAndShareRoots() {
    val dir = Files.createTempDirectory("mv-import").toFile()
    val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
    try {
      val start = CountDownLatch(1)
      val jobs = (1..4).map { i ->
        pool.submit<File> {
          start.await()
          val result = TorrentImportHelper.copyBounded(dir, byteArrayOf(i.toByte()).inputStream(), nowMs = 42L)
          (result as TorrentImportHelper.CopyResult.Ok).file
        }
      }
      start.countDown()
      val files = jobs.map { it.get(5, TimeUnit.SECONDS) }
      assertEquals(4, files.distinct().size)
      assertEquals(listOf(1, 2, 3, 4), files.map { it.readBytes().single().toInt() })
      assertEquals(files.toSet(), files.first().parentFile!!.listFiles()!!.toSet())
      for (name in listOf("downloads", ".preview", "downloads-other", ".resume")) {
        val file = File(dir, "$name/a").apply { parentFile!!.mkdirs(); writeText("x") }
        assertEquals(name == "downloads" || name == ".preview", FileExport.shareableFile(dir, file) != null)
      }
      File(dir, ".tasks.json").writeText("[]")
      assertNull(FileExport.shareableFile(dir, File(dir, "downloads/../.tasks.json")))
      assertNull(FileExport.shareableFile(dir, files.first()))
    } finally {
      pool.shutdownNow()
      dir.deleteRecursively()
    }
  }


  @Test
  fun mergeTrackers_preservesMagnetTrackersAndAppendsPublic() {
    val deadCustom = "udp://old.dead.tracker:80/announce"
    val dup = BOOTSTRAP_TRACKERS.first()
    val merged = mergeTrackers(listOf(deadCustom, dup, "  "), extraTrackers = true)
    assertEquals(deadCustom, merged.first())
    assertTrue(merged.containsAll(BOOTSTRAP_TRACKERS))
    assertTrue(merged.containsAll(FALLBACK_TRACKERS))
    assertEquals(merged.size, merged.toSet().size)
    assertEquals(1 + BOOTSTRAP_TRACKERS.size + FALLBACK_TRACKERS.size, merged.size)
  }

  @Test
  fun historyStore_roundTrip_dedupesAndCaps() {
    val dir = Files.createTempDirectory("mv-hist-test").toFile()
    try {
      val m1 = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Movie+A"
      val m2 = "magnet:?xt=urn:btih:fedcba9876543210fedcba9876543210fedcba98&dn=Movie+B"
      HistoryStore.push(dir, m1, nowMs = 100L)
      HistoryStore.push(dir, m2, nowMs = 200L)
      HistoryStore.push(dir, m1, title = "自定义片名", nowMs = 300L)
      val loaded = HistoryStore.load(dir)
      assertEquals(2, loaded.size)
      assertEquals(m1, loaded[0].source)
      assertEquals("自定义片名", loaded[0].title)
      assertEquals("Movie B", loaded[1].title)

      HistoryStore.clear(dir)
      assertTrue(HistoryStore.load(dir).isEmpty())
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun historyStore_capsAt15_andHandlesCaseAndBase32() {
    val dir = Files.createTempDirectory("mv-hist-cap").toFile()
    try {
      for (i in 0 until 20) {
        val hex = i.toString(16).padStart(40, '0')
        HistoryStore.push(dir, "magnet:?xt=urn:btih:$hex&dn=Item$i", nowMs = 1000L + i)
      }
      val items = HistoryStore.load(dir)
      assertEquals(15, items.size)
      assertEquals("Item19", items.first().title)
      assertEquals("Item5", items.last().title)

      // 大小写不敏感提取 + Base32 btih 默认展示名
      val upper = "快看 MAGNET:?xt=urn:btih:MFRGGZDFMY2TQMBQGEZDGNBVGY3TQOJQ"
      val extracted = HistoryStore.extractMagnetFromText(upper)
      assertEquals("MAGNET:?xt=urn:btih:MFRGGZDFMY2TQMBQGEZDGNBVGY3TQOJQ", extracted)
      val pushed = HistoryStore.push(dir, extracted!!, nowMs = 2000L)
      assertEquals("磁力资源 mfrggzdfmy…", pushed.first().title)

      // 二次空 title 不覆盖已有清晰片名
      val m = "magnet:?xt=urn:btih:${"a".repeat(40)}"
      HistoryStore.push(dir, m, title = "高清片源", nowMs = 3000L)
      val after = HistoryStore.push(dir, m, title = "", nowMs = 4000L)
      assertEquals("高清片源", after.first().title)
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun torrentImportHelper_boundsSizeAndSweepsStale() {
    val dir = Files.createTempDirectory("mv-tor-imp").toFile()
    try {
      val now = 200_000_000L
      val resOk = TorrentImportHelper.copyBounded(dir, ByteArrayInputStream(ByteArray(128) { 1 }), maxBytes = 1024, nowMs = now)
      assertTrue(resOk is TorrentImportHelper.CopyResult.Ok)
      assertEquals(128L, (resOk as TorrentImportHelper.CopyResult.Ok).file.length())

      val resBig = TorrentImportHelper.copyBounded(dir, ByteArrayInputStream(ByteArray(2048) { 2 }), maxBytes = 1024, nowMs = now + 1)
      assertTrue(resBig is TorrentImportHelper.CopyResult.TooLarge)
      assertEquals(listOf(resOk.file), resOk.file.parentFile!!.listFiles()!!.toList())

      val resEmpty = TorrentImportHelper.copyBounded(dir, ByteArrayInputStream(ByteArray(0)), maxBytes = 1024, nowMs = now + 2)
      assertTrue(resEmpty is TorrentImportHelper.CopyResult.Failed)
      assertEquals(listOf(resOk.file), resOk.file.parentFile!!.listFiles()!!.toList())

      val broken = object : java.io.InputStream() {
        override fun read(): Int = throw java.io.IOException("中断")
      }
      assertTrue(TorrentImportHelper.copyBounded(dir, broken) is TorrentImportHelper.CopyResult.Failed)
      assertEquals(listOf(resOk.file), resOk.file.parentFile!!.listFiles()!!.toList())

      // sweepStale：24h+ 的孤儿 .torrent 清理，受保护活跃任务来源/新鲜文件/非 .torrent 均保留
      val tDir = File(dir, "sweep").apply { mkdirs() }
      val dayMs = 24L * 60 * 60 * 1000
      val stale = File(tDir, "old.torrent").apply { writeBytes(byteArrayOf(1)); setLastModified(now - dayMs - 5_000L) }
      val protectedActive = File(tDir, "active.torrent").apply { writeBytes(byteArrayOf(3)); setLastModified(now - dayMs - 5_000L) }
      val fresh = File(tDir, "fresh.torrent").apply { writeBytes(byteArrayOf(2)); setLastModified(now - 60_000L) }
      val keep = File(tDir, "keep.txt").apply { writeText("hi"); setLastModified(now - dayMs - 5_000L) }
      val removed = TorrentImportHelper.sweepStale(tDir, nowMs = now, protectedPaths = setOf(protectedActive.absolutePath))
      assertEquals(1, removed)
      assertFalse(stale.exists())
      assertTrue("活跃任务引用的 .torrent 绝不能被清扫", protectedActive.exists())
      assertTrue(fresh.exists())
      assertTrue(keep.exists())

      // RestorePlan 忽略大小写匹配 MAGNET:?
      val ih = "a".repeat(40)
      val upperPlan =
        planRestore(
          task = TaskRecord(infoHash = ih, name = "upper", source = "MAGNET:?xt=urn:btih:$ih"),
          cacheDir = dir,
          resumeBytesPresent = false,
          resumeDecoded = false,
        )
      assertTrue(upperPlan.valid)
      assertEquals(RestoreSource.MAGNET, upperPlan.source)
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun fileSelectionLogic_toggleSelectAllAndVideos() {
    val files =
      listOf(
        MagnetFileItem(0, "ep1.mp4", "dir/ep1.mp4", "100 B", isVideo = true),
        MagnetFileItem(1, "poster.jpg", "dir/poster.jpg", "20 B", isVideo = false, isImage = true),
        MagnetFileItem(2, "ep2.MKV", "dir/ep2.MKV", "200 B", isVideo = true),
      )
    val all = FileSelectionLogic.selectAll(files)
    assertEquals(setOf("dir/ep1.mp4", "dir/poster.jpg", "dir/ep2.MKV"), all)

    val toggled = FileSelectionLogic.toggle(all, "dir/poster.jpg")
    assertEquals(setOf("dir/ep1.mp4", "dir/ep2.MKV"), toggled)
    assertEquals(all, FileSelectionLogic.toggle(toggled, "dir/poster.jpg"))

    assertEquals(setOf("dir/ep1.mp4", "dir/ep2.MKV"), FileSelectionLogic.selectVideos(files))
    // 无视频文件时保持全选兜底，不返回空集
    val noVideos = listOf(
      MagnetFileItem(0, "a.jpg", "a.jpg", "10 B", isVideo = false, isImage = true),
      MagnetFileItem(1, "b.txt", "b.txt", "10 B", isVideo = false),
    )
    assertEquals(setOf("a.jpg", "b.txt"), FileSelectionLogic.selectVideos(noVideos))

    // initialSelection：过滤失效路径，空时兜底全选
    assertEquals(setOf("dir/ep1.mp4"), FileSelectionLogic.initialSelection(listOf("dir/ep1.mp4", "missing.mp4"), files))
    assertEquals(all, FileSelectionLogic.initialSelection(listOf("missing.mp4"), files))
  }

  @Test
  fun historyStore_extractMagnetFromText() {
    val text = "分享给你看：magnet:?xt=urn:btih:01c137287d6f0ed05a56742dae794f632c79ff3d&dn=demo 快下载"
    assertEquals(
      "magnet:?xt=urn:btih:01c137287d6f0ed05a56742dae794f632c79ff3d&dn=demo",
      HistoryStore.extractMagnetFromText(text),
    )
    assertNull(HistoryStore.extractMagnetFromText("https://example.com/no-magnet"))
  }

  @Test
  fun fileExport_mimeTypeAndUniqueFile() {
    assertEquals("video/x-matroska", FileExport.mimeTypeFor("demo.MKV"))
    assertEquals("image/png", FileExport.mimeTypeFor("cover.png"))
    val dir = Files.createTempDirectory("mv-exp-test").toFile()
    try {
      File(dir, "video.mp4").writeText("a")
      val next = FileExport.uniqueFile(dir, "video.mp4")
      assertEquals("video_1.mp4", next.name)
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun statusLabelZh_mapsAllEngineStatesToChinese() {
    assertEquals("下载中", statusLabelZh("DOWNLOADING"))
    assertEquals("解析中", statusLabelZh("META_FETCH"))
    assertEquals("已暂停", statusLabelZh("PAUSED"))
    assertEquals("已完成", statusLabelZh("COMPLETED"))
    assertEquals("失败", statusLabelZh("FAILED"))
    assertTrue(isActiveTaskState("DOWNLOADING"))
    assertFalse(isActiveTaskState("COMPLETED"))
  }

  @Test
  fun streamServer_supportsHttp11KeepAliveAcrossTwoRangeRequests() {
    val dir = Files.createTempDirectory("mv-ka-test").toFile()
    val payload = ByteArray(16 * 1024) { (it % 251).toByte() }
    val file = File(dir, "clip.mp4").apply { writeBytes(payload) }
    val readySource =
      object : PieceSource {
        override fun pieceMap(diskPath: String): PieceMap =
          PieceMap(pieceLength = 4096, offset = 0L, startPiece = 0, endPiece = 3, size = payload.size.toLong()) { true }
        override fun onDemand(diskPath: String, start: Long, endExcl: Long) {}
      }
    val srv = StreamServer(roots = listOf(dir), pieceSource = readySource).apply { start() }
    try {
      val url = srv.urlFor(file.name)
      val pathAndQuery = url.substringAfter("127.0.0.1:${srv.port}")
      Socket("127.0.0.1", srv.port).use { sock ->
        sock.soTimeout = 5000
        val out = sock.getOutputStream()
        val inp = sock.getInputStream().buffered()

        fun readOneResponse(): Pair<String, ByteArray> {
          val headBuf = StringBuilder()
          var prev = 0
          val rawHead = java.io.ByteArrayOutputStream()
          while (true) {
            val b = inp.read()
            if (b < 0) break
            rawHead.write(b)
            val s = rawHead.toString("ISO-8859-1")
            if (s.endsWith("\r\n\r\n")) {
              headBuf.append(s)
              break
            }
            prev = b
          }
          val head = headBuf.toString()
          val cl = Regex("(?i)Content-Length:\\s*(\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
          val body = ByteArray(cl)
          var read = 0
          while (read < cl) {
            val n = inp.read(body, read, cl - read)
            if (n <= 0) break
            read += n
          }
          return head to body
        }

        // 第 1 条请求：HTTP/1.1 不带 Connection: close → 服务端回 keep-alive 并保活连接
        out.write(
          ("GET $pathAndQuery HTTP/1.1\r\nHost: 127.0.0.1:${srv.port}\r\nRange: bytes=0-1023\r\n\r\n")
            .toByteArray(Charsets.ISO_8859_1),
        )
        out.flush()
        val (h1, b1) = readOneResponse()
        assertTrue("首条应返回 206：$h1", h1.startsWith("HTTP/1.1 206"))
        assertTrue("首条应声明 keep-alive：$h1", h1.contains("Connection: keep-alive", ignoreCase = true))
        assertEquals(1024, b1.size)

        // 第 2 条请求复用**同一条 TCP socket**
        out.write(
          ("GET $pathAndQuery HTTP/1.1\r\nHost: 127.0.0.1:${srv.port}\r\nRange: bytes=1024-2047\r\nConnection: close\r\n\r\n")
            .toByteArray(Charsets.ISO_8859_1),
        )
        out.flush()
        val (h2, b2) = readOneResponse()
        assertTrue("次条复用连接应返回 206：$h2", h2.startsWith("HTTP/1.1 206"))
        assertEquals(1024, b2.size)
        assertEquals(payload[1024], b2[0])
      }
    } finally {
      srv.close()
      dir.deleteRecursively()
    }
  }

  @Test
  fun streamServer_boundsKeepAlivePermits_unblocksOnClose_andRejectsOversizedLine() {
    val dir = Files.createTempDirectory("mv-ka-hardening").toFile()
    val payload = ByteArray(8 * 1024) { (it % 199).toByte() }
    val file = File(dir, "sample.mp4").apply { writeBytes(payload) }
    val readySource =
      object : PieceSource {
        override fun pieceMap(diskPath: String): PieceMap =
          PieceMap(pieceLength = 4096, offset = 0L, startPiece = 0, endPiece = 1, size = payload.size.toLong()) { true }
        override fun onDemand(diskPath: String, start: Long, endExcl: Long) {}
      }
    // maxConcurrency = 2 → keepAlivePermits = 1：第 1 条占住 keep-alive，第 2 条仍能服务并降级 Connection: close
    val srv = StreamServer(roots = listOf(dir), pieceSource = readySource, maxConcurrency = 2).apply { start() }
    try {
      val pathAndQuery = srv.urlFor(file.name).substringAfter("127.0.0.1:${srv.port}")
      fun readHead(inp: java.io.InputStream): String {
        val raw = java.io.ByteArrayOutputStream()
        while (true) {
          val b = inp.read()
          if (b < 0) break
          raw.write(b)
          val s = raw.toString("ISO-8859-1")
          if (s.endsWith("\r\n\r\n")) return s
        }
        return raw.toString("ISO-8859-1")
      }

      val holder = Socket("127.0.0.1", srv.port)
      try {
        holder.soTimeout = 5000
        holder.getOutputStream().write(
          ("HEAD $pathAndQuery HTTP/1.1\r\nHost: 127.0.0.1:${srv.port}\r\n\r\n").toByteArray(Charsets.ISO_8859_1),
        )
        holder.getOutputStream().flush()
        val h1 = readHead(holder.getInputStream())
        assertTrue("首条应拿到 keep-alive：$h1", h1.contains("Connection: keep-alive", ignoreCase = true))

        // 第 2 条并发连入：不应 503，应拿到 200 + Connection: close
        Socket("127.0.0.1", srv.port).use { second ->
          second.soTimeout = 5000
          second.getOutputStream().write(
            ("HEAD $pathAndQuery HTTP/1.1\r\nHost: 127.0.0.1:${srv.port}\r\n\r\n").toByteArray(Charsets.ISO_8859_1),
          )
          second.getOutputStream().flush()
          val h2 = readHead(second.getInputStream())
          assertTrue("超配额连接仍应返回 200：$h2", h2.startsWith("HTTP/1.1 200"))
          assertTrue("超配额连接应降级 Connection: close：$h2", h2.contains("Connection: close", ignoreCase = true))
        }

        // 超长请求行 → 414，不得截断放行
        Socket("127.0.0.1", srv.port).use { huge ->
          huge.soTimeout = 5000
          val longPath = "/" + "a".repeat(9000)
          huge.getOutputStream().write("GET $longPath HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
          huge.getOutputStream().flush()
          val hHuge = readHead(huge.getInputStream())
          assertTrue("超长请求行应回 414：$hHuge", hHuge.startsWith("HTTP/1.1 414"))
        }

        // 未收完请求头即 EOF → 干净断连（不得返回 403）
        Socket("127.0.0.1", srv.port).use { half ->
          half.soTimeout = 5000
          half.getOutputStream().write("GET $pathAndQuery HTTP/1.1\r\nX-Trunc: 1".toByteArray(Charsets.ISO_8859_1))
          half.getOutputStream().flush()
          half.shutdownOutput()
          assertEquals(-1, half.getInputStream().read())
        }

        // close() 应立即中断仍在 idle 等待的 holder socket，不必苦等 4s 超时
        val closedLatch = CountDownLatch(1)
        val t = Thread {
          try {
            holder.getInputStream().read()
          } catch (_: Exception) {
          } finally {
            closedLatch.countDown()
          }
        }.apply { isDaemon = true; start() }
        val t0 = System.currentTimeMillis()
        srv.close()
        assertTrue("srv.close() 应立即打断空闲 keep-alive 连接", closedLatch.await(1500, TimeUnit.MILLISECONDS))
        assertTrue("应在 1.5s 内唤醒而非等满 4s", System.currentTimeMillis() - t0 < 1500)
        t.join(500)
      } finally {
        runCatching { holder.close() }
      }
    } finally {
      srv.close()
      dir.deleteRecursively()
    }
  }
}
