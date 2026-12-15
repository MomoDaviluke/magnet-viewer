package com.bitseed.magnetviewer.ui.magnet

import com.bitseed.magnetviewer.core.model.TorrentFile
import com.bitseed.magnetviewer.core.model.humanSize
import com.bitseed.magnetviewer.core.states.STATE_DOWNLOADING
import com.bitseed.magnetviewer.data.TaskRecord
import com.bitseed.magnetviewer.engine.BtEngine
import com.bitseed.magnetviewer.engine.ImageDownloadState
import com.bitseed.magnetviewer.engine.deriveImageState
import com.bitseed.magnetviewer.ui.gallery.GalleryItem
import com.bitseed.magnetviewer.ui.gallery.clampIndex
import com.bitseed.magnetviewer.ui.gallery.galleryEntries
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 图片画廊子控制器（对齐桌面 `ui/gallery.py`，从 `MagnetViewModel` 拆出）：
 * - 管理缩略图网格 / 大图切换状态；
 * - 切到未下载图片时与 [PreviewController] 共用互斥锁串行切换引擎预览目标（`targetSwitchJob` 自动取消过期切图）；
 * - 单次 IO 批量刷盘状态，采用引擎读数 + 磁盘存在双判据避免稀疏预分配误报 READY。
 */
internal class GalleryController(
  private val scope: CoroutineScope,
  private val engine: BtEngine,
  private val state: MutableStateFlow<MagnetUiState>,
  private val currentInfoHashProvider: () -> String,
  private val currentFilesProvider: () -> List<TorrentFile>,
  private val taskRecordProvider: (String) -> TaskRecord?,
  private val onStopVideoPreview: () -> Unit,
  private val withPreviewLock: suspend (suspend () -> Unit) -> Unit,
  private val onStartService: () -> Unit,
  private val onPersistCurrentTask: (reason: String, state: String) -> Unit,
  private val log: (String) -> Unit,
) {

  private var targetSwitchJob: Job? = null

  /** 点文件清单里的图片行 → 打开画廊（缩略图网格，不自动下载任何图片）。 */
  fun openGallery(fileIndex: Int) {
    val entries = galleryEntries(currentFilesProvider())
    if (entries.isEmpty()) {
      state.update { it.copy(errorText = "该资源中没有图片文件（画廊支持 jpg/jpeg/png/gif/webp/bmp/svg）") }
      return
    }
    if (state.value.previewIndex >= 0) {
      onStopVideoPreview()
      state.update {
        it.copy(
          previewIndex = -1,
          previewTitle = "",
          previewNote = "",
          streamUrl = "",
          bufferText = "",
          bufferPercent = 0f,
          previewPaused = false,
        )
      }
      log("进画廊：已停掉视频预览（同一时刻只允许一个预览目标）")
    }
    val pos = entries.indexOfFirst { it.index == fileIndex }
    state.update {
      it.copy(
        gallery =
          it.gallery.copy(
            open = true,
            position = -1,
            items = emptyList(),
            note = "共 ${entries.size} 张图片 · 点缩略图看大图；翻到未下载的图片会自动把预览目标切到它（按需下载）",
          ),
        errorText = null,
      )
    }
    log("打开画廊：清单内图片 ${entries.size} 张（点开的那张在画廊第 ${pos + 1} 位）")
    refreshGallerySoon()
  }

  /** 网格里点某张缩略图或左右滑页 → 进大图；该图未下载则按需把预览目标切到它。 */
  fun galleryOpenImage(position: Int) {
    val items = state.value.gallery.items
    if (items.isEmpty()) return
    val p = clampIndex(position, items.size)
    state.update { it.copy(gallery = it.gallery.copy(position = p)) }
    ensureGalleryTarget(items[p])
  }

  fun galleryBackToGrid() {
    state.update { it.copy(gallery = it.gallery.copy(position = -1, note = "已返回缩略图网格")) }
  }

  fun closeGallery() {
    targetSwitchJob?.cancel()
    targetSwitchJob = null
    state.update { it.copy(gallery = it.gallery.copy(open = false)) }
    log("关闭画廊（预览目标保持不变：该文件继续按需缓存）")
  }

  fun refreshGallerySoon() {
    scope.launch {
      try {
        refreshGallery()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Throwable) {
        log("画廊刷新异常（已忽略）：" + (e.message ?: e.javaClass.simpleName))
      }
    }
  }

  private data class GallerySnapshot(
    val dir: File?,
    val target: Int,
    val items: List<GalleryItem>,
  )

  /** 单次切 IO 刷新画廊每张图的下载与落盘状态（轮询与切图后共用）。 */
  suspend fun refreshGallery() {
    val g = state.value.gallery
    if (!g.open) return
    val entries = galleryEntries(currentFilesProvider())
    if (entries.isEmpty()) {
      state.update { it.copy(gallery = it.gallery.copy(items = emptyList(), targetIndex = -1)) }
      return
    }
    val ih = currentInfoHashProvider()
    val fallbackSavePath = taskRecordProvider(ih)?.savePath?.takeIf { it.isNotEmpty() }
    val snap =
      withContext(Dispatchers.IO) {
        val dir = runCatching { engine.taskSaveDir(ih) }.getOrNull() ?: fallbackSavePath?.let { File(it) }
        val readings = runCatching { engine.fileReadings() }.getOrDefault(emptyList()).associateBy { it.index }
        val target = runCatching { engine.previewFileIndex() }.getOrDefault(-1)
        val items =
          entries.map { e ->
            val got = readings[e.index]?.downloadedBytes ?: 0L
            val disk = if (dir == null) null else File(dir, e.path.replace('/', File.separatorChar))
            // 必须用引擎读数达标 + 磁盘存在双判据，防稀疏预分配误报 READY
            val onDisk = disk != null && e.size > 0L && disk.isFile && got >= e.size
            val imgState = deriveImageState(got, e.size, onDisk)
            GalleryItem(
              index = e.index,
              name = e.name,
              path = e.path,
              size = e.size,
              sizeText = humanSize(e.size),
              diskPath = disk?.path ?: "",
              onDiskComplete = onDisk,
              downloadedBytes = got,
              state = imgState,
              isTarget = e.index == target,
            )
          }
        GallerySnapshot(dir = dir, target = target, items = items)
      }
    val items = snap.items
    val prev = if (g.position in g.items.indices) g.items[g.position] else null
    val cur = if (g.position in items.indices) items[g.position] else null
    val changed =
      items.size != g.items.size ||
        items.any { n ->
          val o = g.items.firstOrNull { it.index == n.index }
          o == null || o.state != n.state || o.downloadedBytes != n.downloadedBytes || o.diskPath != n.diskPath
        }
    if (changed) {
      log(
        "画廊刷新：根目录=${snap.dir?.path ?: "-"}（读盘 ${items.count { it.onDiskComplete }}/${items.size} 张已完整）" +
          items.joinToString("") { " | ${it.name}: ${it.state} ${it.downloadedBytes}/${it.size} disk=${it.diskPath.ifEmpty { "-" }}" },
      )
    }
    val note =
      if (cur != null && prev != null &&
        cur.state == ImageDownloadState.READY && prev.state != ImageDownloadState.READY
      ) {
        log("画廊：${cur.name} 下载完成 → 大图自动显示")
        "${cur.name} 已下载完成，大图自动显示"
      } else {
        g.note
      }
    state.update { it.copy(gallery = it.gallery.copy(items = items, targetIndex = snap.target, note = note)) }
  }

  fun close() {
    targetSwitchJob?.cancel()
    targetSwitchJob = null
  }

  private fun ensureGalleryTarget(item: GalleryItem) {
    if (item.state == ImageDownloadState.READY) {
      state.update {
        it.copy(
          gallery = it.gallery.copy(note = "已下载：${item.name}（直接解码本地图片，不重新下载）"),
          statusText = "画廊：${item.name} 已在本地，直接显示",
        )
      }
      return
    }
    targetSwitchJob?.cancel()
    targetSwitchJob =
      scope.launch {
        onStartService()
        val f = currentFilesProvider().firstOrNull { it.index == item.index }
        if (f == null) {
          state.update { it.copy(errorText = "画廊切换预览目标失败：清单里找不到 ${item.name}") }
          return@launch
        }
        var ok = false
        withPreviewLock {
          ok = withContext(Dispatchers.IO) { runCatching { engine.switchPreviewTarget(f) }.getOrDefault(false) }
        }
        if (!ok) {
          state.update { it.copy(errorText = "画廊切换预览目标失败：句柄不可用（任务可能已被移除）") }
          return@launch
        }
        log("画廊：预览目标已切到 ${item.name}（index=${item.index}，按需下载该文件）")
        onPersistCurrentTask("画廊切换预览目标", STATE_DOWNLOADING)
        state.update {
          it.copy(
            gallery = it.gallery.copy(note = "预览目标已切到 ${item.name}（按需下载中，完成后自动显示）", targetIndex = item.index),
            statusText = "画廊按需下载：${item.name}",
            errorText = null,
          )
        }
        refreshGallery()
      }
  }
}
