package com.bitseed.magnetviewer.data

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * 本地 `.torrent` 文件安全导入助手（纯 JVM 可测）：
 * - 强制体积上限（默认 8MB，与 `BtEngine.MAX_METADATA_SIZE` 对齐），防止误选大文件拷爆内部存储；
 * - 每次导入前自动清扫 `.torrents/` 下超过 24 小时的孤儿临时种子文件，防止目录无限增长。
 */
object TorrentImportHelper {

  const val SUBDIR = ".torrents"
  const val MAX_TORRENT_BYTES: Long = 8L * 1024 * 1024
  private const val STALE_MS: Long = 24L * 60 * 60 * 1000

  sealed interface CopyResult {
    data class Ok(val file: File) : CopyResult
    data class TooLarge(val limitBytes: Long) : CopyResult
    data class Failed(val reason: String) : CopyResult
  }

  fun copyBounded(
    cacheRoot: File,
    input: InputStream,
    maxBytes: Long = MAX_TORRENT_BYTES,
    nowMs: Long = System.currentTimeMillis(),
    protectedPaths: Set<String> = emptySet(),
  ): CopyResult {
    val dir = File(cacheRoot, SUBDIR).apply { mkdirs() }
    sweepStale(dir, nowMs = nowMs, protectedPaths = protectedPaths)
    val id = UUID.randomUUID()
    val tmp = File(dir, "import_$id.part")
    val dst = File(dir, "import_$id.torrent")
    return try {
      var total = 0L
      var exceeded = false
      val buf = ByteArray(32 * 1024)
      tmp.outputStream().use { out ->
        while (true) {
          val n = input.read(buf)
          if (n <= 0) break
          total += n
          if (total > maxBytes) {
            exceeded = true
            break
          }
          out.write(buf, 0, n)
        }
      }
      if (exceeded) {
        CopyResult.TooLarge(maxBytes)
      } else if (total <= 0L) {
        CopyResult.Failed("所选种子文件为空")
      } else {
        Files.move(tmp.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE)
        CopyResult.Ok(dst)
      }
    } catch (e: Exception) {
      CopyResult.Failed(e.message ?: e.javaClass.simpleName)
    } finally {
      tmp.delete()
    }
  }

  /** 清理超过 24 小时的孤儿 `.torrent` 导入副本（跳过仍在任务清单中被引用的活跃/历史任务来源）。 */
  fun sweepStale(
    torrentsDir: File,
    nowMs: Long = System.currentTimeMillis(),
    protectedPaths: Set<String> = emptySet(),
  ): Int {
    val children = torrentsDir.listFiles() ?: return 0
    val normalizedProtected =
      protectedPaths
        .asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .flatMap { p ->
          val f = File(p)
          sequenceOf(p, f.absolutePath, runCatching { f.canonicalPath }.getOrNull()).filterNotNull()
        }
        .toSet()
    var removed = 0
    for (f in children) {
      if (!f.isFile) continue
      val abandoned = f.name.startsWith("import_") && f.name.endsWith(".part")
      if (!abandoned && !f.name.endsWith(".torrent")) continue
      if (nowMs - f.lastModified() <= STALE_MS) continue
      val canon = runCatching { f.canonicalPath }.getOrNull()
      if (f.absolutePath in normalizedProtected || (canon != null && canon in normalizedProtected)) continue
      if (runCatching { f.delete() }.getOrDefault(false)) removed++
    }
    return removed
  }
}
