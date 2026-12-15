package com.bitseed.magnetviewer.data

import android.Manifest
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.bitseed.magnetviewer.core.http.contentTypeFor
import java.io.File
import java.io.FileInputStream
import java.util.Locale

/**
 * 安卓产物导出、系统分享与外部播放器调用。
 *
 * - 复用 [contentTypeFor] 作为媒体 MIME 单一真相源，仅补充少量非媒体扩展名；
 * - API 29+ 走 MediaStore 免存储权限；API 28 校验 `WRITE_EXTERNAL_STORAGE` 并在写入后触发 `MediaScannerConnection`；
 * - [shareLocalFile] 附带 `ClipData` + `FLAG_GRANT_READ_URI_PERMISSION`，兼容 Android 10+ 系统分享面板授权。
 */
object FileExport {

  data class ExportResult(val ok: Boolean, val message: String)

  fun mimeTypeFor(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return when (ext) {
      "srt" -> "application/x-subrip"
      "ass", "ssa" -> "text/plain"
      "pdf" -> "application/pdf"
      "zip" -> "application/zip"
      "apk" -> "application/vnd.android.package-archive"
      else -> contentTypeFor(name)
    }
  }

  /** 将已下载的本地文件导出到系统公共目录（相册 / 视频库 / 下载目录）。 */
  fun exportToPublicStorage(context: Context, sourceFile: File, displayName: String = sourceFile.name): ExportResult {
    if (!sourceFile.isFile || sourceFile.length() <= 0L) {
      return ExportResult(false, "文件尚未下载完成，无法导出")
    }
    val safeName = displayName.replace('/', '_').replace('\\', '_').ifBlank { "export_file" }
    val mime = mimeTypeFor(safeName)
    val isImage = mime.startsWith("image/")
    val isVideo = mime.startsWith("video/")

    return try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = context.contentResolver
        val (collection, relDir, label) =
          when {
            isImage -> Triple(
              MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
              "${Environment.DIRECTORY_PICTURES}/MagnetViewer",
              "系统相册（Pictures/MagnetViewer）",
            )
            isVideo -> Triple(
              MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
              "${Environment.DIRECTORY_MOVIES}/MagnetViewer",
              "系统视频库（Movies/MagnetViewer）",
            )
            else -> Triple(
              MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
              "${Environment.DIRECTORY_DOWNLOADS}/MagnetViewer",
              "系统下载目录（Download/MagnetViewer）",
            )
          }
        val values =
          ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
          }
        val uri = resolver.insert(collection, values)
          ?: return ExportResult(false, "系统媒体库拒绝创建条目")
        try {
          resolver.openOutputStream(uri)?.use { out ->
            FileInputStream(sourceFile).use { inp -> inp.copyTo(out, 256 * 1024) }
          } ?: throw IllegalStateException("无法打开导出写入流")
          val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
          resolver.update(uri, done, null, null)
          ExportResult(true, "已导出至 $label")
        } catch (e: Throwable) {
          runCatching { resolver.delete(uri, null, null) }
          throw e
        }
      } else {
        val granted =
          ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
          return ExportResult(false, "请在系统应用设置中开启「存储空间」权限后再导出")
        }
        @Suppress("DEPRECATION")
        val base = Environment.getExternalStoragePublicDirectory(
          when {
            isImage -> Environment.DIRECTORY_PICTURES
            isVideo -> Environment.DIRECTORY_MOVIES
            else -> Environment.DIRECTORY_DOWNLOADS
          },
        )
        val outDir = File(base, "MagnetViewer").apply { mkdirs() }
        val dst = uniqueFile(outDir, safeName)
        FileInputStream(sourceFile).use { inp -> dst.outputStream().use { out -> inp.copyTo(out, 256 * 1024) } }
        MediaScannerConnection.scanFile(context.applicationContext, arrayOf(dst.absolutePath), arrayOf(mime), null)
        ExportResult(true, "已导出至 ${dst.path}")
      }
    } catch (e: Throwable) {
      AppLog.log("导出文件失败：${sourceFile.name} -> ${e.message}")
      ExportResult(false, "导出失败：${e.message ?: e.javaClass.simpleName}")
    }
  }

  /** 用外部播放器（VLC / MX Player / 系统播放器等）打开本地流 URL。 */
  fun openStreamExternally(context: Context, streamUrl: String, title: String): ExportResult {
    if (streamUrl.isBlank()) return ExportResult(false, "播放流尚未就绪，请稍候")
    return try {
      val intent =
        Intent(Intent.ACTION_VIEW).apply {
          setDataAndType(Uri.parse(streamUrl), "video/*")
          putExtra("title", title)
          putExtra(Intent.EXTRA_TITLE, title)
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
      val chooser = Intent.createChooser(intent, "选择外部播放器").apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(chooser)
      ExportResult(true, "已调起外部播放器")
    } catch (e: Throwable) {
      ExportResult(false, "未找到可用的外部播放器：${e.message ?: e.javaClass.simpleName}")
    }
  }

  /** 通过 FileProvider 分享已下载的本地文件（附带 ClipData 保证 Android 10+ Chooser 授权有效）。 */
  internal fun shareableFile(cacheRoot: File, file: File): File? {
    val canonical = file.canonicalFile
    val cache = cacheRoot.canonicalFile
    return canonical.takeIf {
      it.isFile && listOf("downloads", ".preview").any { dir ->
        it.toPath().startsWith(File(cache, dir).toPath())
      }
    }
  }

  fun shareLocalFile(context: Context, file: File): ExportResult {
    if (!file.isFile || file.length() <= 0L) {
      return ExportResult(false, "文件尚未下载完成，无法分享")
    }
    return try {
      val authority = "${context.packageName}.fileprovider"
      val safe = shareableFile(MagnetStorage.cacheRoot(context), file)
        ?: return ExportResult(false, "仅可分享下载或预览目录内的文件")
      val uri = FileProvider.getUriForFile(context, authority, safe)
      val mime = mimeTypeFor(file.name)
      val intent =
        Intent(Intent.ACTION_SEND).apply {
          type = mime
          putExtra(Intent.EXTRA_STREAM, uri)
          clipData = ClipData.newRawUri(file.name, uri)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
      val chooser = Intent.createChooser(intent, "分享文件：${file.name}").apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(chooser)
      ExportResult(true, "已打开系统分享")
    } catch (e: Throwable) {
      ExportResult(false, "分享失败：${e.message ?: e.javaClass.simpleName}")
    }
  }

  internal fun uniqueFile(dir: File, name: String): File {
    var candidate = File(dir, name)
    if (!candidate.exists()) return candidate
    val dot = name.lastIndexOf('.')
    val stem = if (dot > 0) name.substring(0, dot) else name
    val ext = if (dot > 0) name.substring(dot) else ""
    for (i in 1..999) {
      candidate = File(dir, "${stem}_$i$ext")
      if (!candidate.exists()) return candidate
    }
    return File(dir, "${stem}_${System.currentTimeMillis()}$ext")
  }
}
