package com.bitseed.magnetviewer.ui.magnet

import android.content.Context
import com.bitseed.magnetviewer.core.PREVIEW_CACHE_HOLD
import com.bitseed.magnetviewer.core.model.TorrentFile
import com.bitseed.magnetviewer.core.model.humanSize
import com.bitseed.magnetviewer.core.model.findMatchingSubtitles
import com.bitseed.magnetviewer.core.model.sortedVideoEpisodes
import com.bitseed.magnetviewer.core.model.subtitleMime
import com.bitseed.magnetviewer.data.MagnetStorage
import com.bitseed.magnetviewer.data.PlaybackProgressStore
import com.bitseed.magnetviewer.core.states.STATE_DOWNLOADING
import com.bitseed.magnetviewer.core.states.STATE_PAUSED
import com.bitseed.magnetviewer.data.FileExport
import com.bitseed.magnetviewer.engine.BtEngine
import com.bitseed.magnetviewer.engine.PROBE_BYTES
import com.bitseed.magnetviewer.engine.adaptiveGateContigBytes
import com.bitseed.magnetviewer.engine.hasFastStartMoov
import com.bitseed.magnetviewer.engine.gateReady
import com.bitseed.magnetviewer.engine.PREVIEW_GATE_TIMEOUT_MS
import com.bitseed.magnetviewer.engine.PollStatus
import com.bitseed.magnetviewer.engine.previewGateFailedStatus
import com.bitseed.magnetviewer.engine.previewGateTimeoutNote
import com.bitseed.magnetviewer.stream.StreamServer
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 视频/媒体预览子控制器（从 `MagnetViewModel` 拆出，单一职责）：
 * - 以 [engineMutex] 串行化全部预览引擎切换（`beginPreview`/`stopPreview`/`pause`/`resume`/`rearm` 及画廊切图），杜绝并发乱序；
 * - 管理 `StreamServer` 与绑定目录 [serverRoot]：目录变更自动重建、协程取消时绝不泄漏端口与线程、关服一律走 IO 线程；
 * - 负责每秒合并单次 IO 采集缓冲进度与状态行，仅在会话彻底停止时通知终止全局轮询。
 */
internal class PreviewController(
  private val appContext: Context,
  private val scope: CoroutineScope,
  private val engine: BtEngine,
  private val state: MutableStateFlow<MagnetUiState>,
  private val currentFilesProvider: () -> List<TorrentFile>,
  private val onStartService: () -> Unit,
  private val onStopServiceIfIdle: (gen: Int) -> Unit,
  private val nextServiceGeneration: () -> Int,
  private val onPersistCurrentTask: (reason: String, state: String) -> Unit,
  private val onMarkState: (state: String, reason: String) -> Unit,
  private val onPostToast: (String) -> Unit,
  private val log: (String) -> Unit,
) {

  /** 串行化引擎预览目标操作与流服务启停，防止异步 `stopPreview` 覆盖紧随的 `beginPreview` / 画廊切图。 */
  private val engineMutex = Mutex()
  private val serverLock = Any()
  @Volatile private var server: StreamServer? = null
  @Volatile private var serverRoot: File? = null
  private var previewJob: Job? = null
  private var candidates = emptyList<TorrentFile>()

  private fun readySubtitles(srv: StreamServer, files: List<TorrentFile>): List<LocalSubtitle> {
    if (files.isEmpty()) return emptyList()
    val complete = engine.fileReadings().filter { it.complete }.mapTo(hashSetOf()) { it.index }
    return files.mapNotNull { file ->
      if (file.index !in complete) return@mapNotNull null
      val path = srv.resolvePath(java.net.URI(srv.urlFor(file.path)).rawPath) ?: return@mapNotNull null
      if (!File(path).isFile) return@mapNotNull null
      LocalSubtitle(path, file.name, subtitleMime(file.ext) ?: return@mapNotNull null)
    }
  }

  /** 最近一次尝试预览的文件下标（-1 = 没有）；[retryPreview] 用它重试同一文件（D-01）。 */
  @Volatile private var lastPreviewFileIndex: Int = -1

  /** 供 [GalleryController] 共享同一把互斥锁，保证停视频预览与画廊按需切图严格有序。 */
  suspend fun <T> withPreviewLock(block: suspend () -> T): T = engineMutex.withLock { block() }

  /** 点视频文件：取消旧门控 → 串行启动预览调度 → 绑定根目录流服务 → 门控达标后交给 Media3 播放。 */
  fun preview(fileIndex: Int) {
    val file = currentFilesProvider().firstOrNull { it.index == fileIndex } ?: return
    if (!file.isVideo) {
      state.update { it.copy(errorText = "本 demo 只支持视频预览：" + file.name) }
      return
    }
    previewJob?.cancel()
    val files = currentFilesProvider()
    val hash = state.value.infoHash
    previewJob =
      scope.launch {
        candidates = findMatchingSubtitles(file, files)
        val episodes = sortedVideoEpisodes(files)
        state.update {
          it.copy(
            previewIndex = file.index,
            playbackGeneration = it.playbackGeneration + 1,
            episodes = episodes,
            subtitles = emptyList(),
            resumePoint = null,
            previewTitle = file.name,
            previewFailed = false,
            previewNote = "正在预约索引块与头部数据…",
            bufferPercent = 0f,
            bufferText = "",
            streamUrl = "",
            errorText = null,
            cachePaused = false,
            playerPaused = false,
            bufferedSegments = emptyList(),
            gateProgress = 0f,
            seekSeq = 0,
            seekFraction = 0f,
            seekByte = 0L,
            seekNote = "",
          )
        }
        onStartService()
        val (srv, url) =
          engineMutex.withLock {
            val ok = withContext(Dispatchers.IO) { engine.beginPreview(file) }
            if (!ok) {
              state.update { it.copy(previewIndex = -1, previewNote = "", errorText = "预览启动失败（句柄不可用）") }
              return@launch
            }
            onPersistCurrentTask("预览开始", STATE_DOWNLOADING)
            val root = withContext(Dispatchers.IO) { engine.previewRoot() }
            if (root == null) {
              state.update { it.copy(previewIndex = -1, errorText = "预览目录不可用") }
              return@launch
            }
            val srv = ensureServerForRoot(root)
            srv to srv.urlFor(file.path)
          }

        val ready = withContext(Dispatchers.IO) {
          val threshold = adaptiveGateContigBytes(file.size)
          var fastStart: Boolean? = if (file.ext in setOf(".mp4", ".mov", ".m4v", ".3gp", ".3g2", ".mj2")) null else false
          var remaining = PREVIEW_GATE_TIMEOUT_MS
          while (isActive && remaining > 0) {
            if (!engine.cachePaused()) {
              engine.previewTick()
              val bytes = engine.bufferedBytes()
              if (fastStart == null && bytes >= PROBE_BYTES) {
                fastStart = runCatching {
                  val path = srv.resolvePath(java.net.URI(url).rawPath) ?: return@runCatching false
                  val head = ByteArray(PROBE_BYTES)
                  java.io.DataInputStream(File(path).inputStream()).use { it.readFully(head) }
                  hasFastStartMoov(head)
                }.getOrDefault(false)
              }
              currentCoroutineContext().ensureActive()
              if (gateReady(bytes, threshold, fastStart == true, engine::tailEntryReady)) return@withContext true
              val progress = bytes.toFloat() / threshold.coerceAtLeast(1)
              state.update { it.copy(gateProgress = progress.coerceIn(0f, 0.99f)) }
              remaining -= 300
            }
            delay(300)
          }
          false
        }
        if (!currentCoroutineContext().isActive) return@launch
        if (!ready) {
          val peers = withContext(Dispatchers.IO) { runCatching { engine.pollStatus() }.getOrNull()?.peers ?: 0 }
          lastPreviewFileIndex = file.index
          // 先更新失败态 UI，再清理引擎与流服务（不在协程内部自取消自身）
          state.update {
            it.copy(
              previewIndex = -1,
              previewFailed = true,
              streamUrl = "",
              previewNote = previewGateTimeoutNote(peers),
              statusText = previewGateFailedStatus(peers),
            )
          }
          log("预览门控超时：${previewGateTimeoutNote(peers)}（已复位预览状态，可重试）")
          stopEngineAndServerLocked(wantStopService = false)
          return@launch
        }
        engineMutex.withLock {
          val current = server ?: return@launch
          val filesToCheck = candidates
          val (subs, saved) = withContext(Dispatchers.IO) {
            val point = runCatching {
              PlaybackProgressStore.load(MagnetStorage.cacheRoot(appContext), hash, file.index)
            }.onFailure { log("读取播放进度失败：${it.message}") }.getOrNull()
            readySubtitles(current, filesToCheck) to point
          }
          state.update {
            it.copy(previewNote = "索引块就绪，开始播放", streamUrl = current.urlFor(file.path),
              previewFailed = false, subtitles = subs, resumePoint = saved)
          }
          withContext(Dispatchers.IO) { engine.setPlaybackStarted(true) }
        }
      }
  }

  /** 重试上一次失败的预览（D-01 + C23 rearmPreview）。 */
  fun retryPreview() {
    val idx = lastPreviewFileIndex
    if (idx < 0) {
      state.update { it.copy(errorText = "没有可重试的预览（上次预览的文件已不在清单里）") }
      return
    }
    log("重试预览：fileIndex=$idx")
    scope.launch {
      engineMutex.withLock {
        withContext(Dispatchers.IO) { engine.rearmPreview() }
      }
      preview(idx)
    }
  }

  fun togglePlayback() {
    state.update { it.togglePlayerPause() }
  }

  suspend fun onStreamRecover() = engineMutex.withLock {
    if (state.value.streamUrl.isNotEmpty() && !engine.cachePaused()) {
      withContext(Dispatchers.IO) { engine.rearmPreview() }
    }
  }

  fun previewScrub(fraction: Float) {
    val url = state.value.streamUrl
    scope.launch {
      engineMutex.withLock {
        if (url.isEmpty() || state.value.streamUrl != url || engine.cachePaused()) return@launch
        withContext(Dispatchers.IO) {
          val size = engine.previewFileSize()
          if (size > 0) engine.previewScrub(byteTarget(size, fraction))
        }
      }
    }
  }

  /** 暂停预览（冻结：缓冲读数不动；「继续」原地恢复）。 */
  fun pausePreview() {
    if (state.value.previewIndex < 0) {
      state.update { it.copy(errorText = "当前没有预览任务可暂停") }
      return
    }
    scope.launch {
      val (ok, mode) =
        engineMutex.withLock {
          withContext(Dispatchers.IO) { engine.pausePreview() to engine.previewCacheMode() }
        }
      state.update {
        it.copy(
          cachePaused = ok,
          cacheMode = mode,
          statusText =
            if (ok) "预览已暂停（hold 语义：deadline 已清 / 优先级 0 / pause；缓冲冻结）"
            else "暂停失败：没有可暂停的预览任务",
        )
      }
      if (ok) onMarkState(STATE_PAUSED, "预览暂停")
    }
  }

  /** 继续预览（重放优先级/auto_managed/resume + 重建窗口）。 */
  fun resumePreview() {
    scope.launch {
      val ok =
        engineMutex.withLock {
          withContext(Dispatchers.IO) { engine.resumePreview() }
        }
      state.update {
        it.copy(
          cachePaused = if (ok) false else it.cachePaused,
          statusText = if (ok) "预览已恢复（缓冲继续增长）" else "继续失败：没有可恢复的预览任务或句柄已失效",
        )
      }
      if (ok) onMarkState(STATE_DOWNLOADING, "预览继续")
    }
  }

  /** 停止预览（按 `previewCacheMode` 决定 hold 冻结或 convert 后台继续）。 */
  fun stopPreview() {
    val mode = engine.previewCacheMode()
    stopPreviewInternal(wantStopService = true)
    state.update {
      it.copy(
        previewIndex = -1,
        playerPaused = false,
        episodes = emptyList(),
        resumePoint = null,
        subtitles = emptyList(),
        bufferedSegments = emptyList(),
        previewFailed = false,
        previewTitle = "",
        previewNote = "",
        bufferPercent = 0f,
        bufferText = "",
        streamUrl = "",
        cachePaused = false,
        seekFraction = 0f,
        seekNote = "",
        cacheMode = mode,
        statusText =
          if (mode == PREVIEW_CACHE_HOLD) "已停止预览（hold 档：已冻结暂停，缓冲读数保留）"
          else "已停止预览（convert 档：只清预约，缓存按文件优先级继续）",
      )
    }
    onMarkState(if (mode == PREVIEW_CACHE_HOLD) STATE_PAUSED else STATE_DOWNLOADING, "停止预览")
  }

  /**
   * 停掉引擎里的预览任务并关掉本地流服务（串行加锁，所有 IO 均在 `Dispatchers.IO`）。
   * [wantStopService] = true 时才尝试通知前台服务无任务退场。
   */
  fun stopPreviewInternal(wantStopService: Boolean) {
    previewJob?.cancel()
    previewJob = null
    scope.launch { stopEngineAndServerLocked(wantStopService) }
  }

  suspend fun storageMoved(hash: String) {
    engineMutex.withLock {
      val st = state.value
      if (st.infoHash != hash || engine.infoHash() != hash || st.previewIndex < 0) return
      val file = st.episodes.firstOrNull { it.index == st.previewIndex } ?: return
      val root = engine.previewRoot() ?: return
      val srv = ensureServerForRoot(root)
      if (st.streamUrl.isEmpty()) return // 门控仍在运行，放行时使用最新服务
      val files = candidates
      val subs = withContext(Dispatchers.IO) { readySubtitles(srv, files) }
      state.update {
        it.replaceStream(st.playbackKey, srv.urlFor(file.path), subs)
      }
    }
  }

  suspend fun prewarm(generation: Long, next: TorrentFile): Boolean = engineMutex.withLock {
    val st = state.value
    if (st.playbackGeneration != generation || st.streamUrl.isEmpty() || st.infoHash != engine.infoHash()) return false
    withContext(Dispatchers.IO) { engine.prewarmNextEpisode(next) }
  }

  /** 任务被移除时调用：清理在途预览、旧流服务与残留重试下标。 */
  fun resetOnTaskRemoved() {
    lastPreviewFileIndex = -1
    previewJob?.cancel()
    previewJob = null
    scope.launch { closeServerOnIo() }
  }

  /** 拖动结束：比例 → 字节偏移，交给引擎 `previewSeek(byteOffset)`。 */
  fun previewSeek(fraction: Float, positionMs: Long) {
    val before = state.value
    scope.launch {
      engineMutex.withLock {
        if (before.streamUrl.isEmpty() || state.value.playbackKey != before.playbackKey) return@launch
        val size = engine.previewFileSize()
        if (size <= 0) return@launch
        val target = byteTarget(size, fraction)
        withContext(Dispatchers.IO) { engine.previewSeek(target) }
        if (state.value.playbackKey == before.playbackKey) state.update {
          it.copy(seekFraction = fraction, seekByte = target, seekSeq = it.seekSeq + 1, seekMs = positionMs)
        }
      }
    }
  }

  /** 调起外部播放器（MX Player / VLC / mpv 等）播放当前本地 HTTP 流 URL。 */
  fun openCurrentInExternalPlayer() {
    val st = state.value
    val res = FileExport.openStreamExternally(appContext, st.streamUrl, st.previewTitle.ifEmpty { "视频预览" })
    onPostToast(res.message)
  }

  private data class PollReading(
    val status: PollStatus,
    val percent: Double,
    val buffered: Long,
    val size: Long,
    val mode: String,
    val segments: List<Pair<Float, Float>>,
    val cachePaused: Boolean,
  )

  /**
   * 单次切 IO 采集预览缓冲与会话状态。
   * 仅当整个会话已停止（`sessionStopped`）返回 `true` 终止全局轮询；单任务句柄失效不杀其他任务轮询。
   */
  suspend fun pollTick(): Boolean {
    val before = state.value
    val index = before.previewIndex
    val srv = server
    val pending = candidates
    val subs = if (srv != null && before.streamUrl.isNotEmpty() && before.subtitles.size < pending.size) {
      withContext(Dispatchers.IO) { readySubtitles(srv, pending) }
    } else null
    val previewing = index >= 0
    val reading =
      withContext(Dispatchers.IO) {
        if (previewing) {
          engine.setPlaybackStarted(before.streamUrl.isNotEmpty(), before.downloadRateKbps)
          engine.previewTick()
        }
        PollReading(
          status = engine.pollStatus(),
          percent = engine.bufferProgress(),
          buffered = engine.bufferedBytes(),
          size = engine.previewFileSize(),
          mode = engine.previewCacheMode(),
          segments = if (previewing) engine.bufferedSegments() else emptyList(),
          cachePaused = previewing && engine.cachePaused(),
        )
      }
    val status = reading.status
    val line = status.line
    state.update { cur ->
      if (cur.previewIndex != index || cur.playbackGeneration != before.playbackGeneration) return@update cur
      val previewText =
        if (cur.previewIndex >= 0 && cur.playerPaused && !reading.cachePaused) {
          pausedBufferLabel(reading.percent.toFloat(), status.downloadRateKbps)
        } else if (cur.previewIndex >= 0) {
          String.format(
            Locale.ROOT,
            "缓冲 %.1f%%（%s / %s）%s",
            reading.percent * 100.0,
            humanSize(reading.buffered),
            humanSize(reading.size),
            if (reading.cachePaused) " · 已暂停缓存" else "",
          )
        } else {
          cur.bufferText
        }
      val statusText =
        when {
          cur.previewIndex >= 0 -> "预览中 · $line"
          cur.busy -> "正在通过 DHT 获取元数据（不下载本体）· $line"
          else -> if (line.isEmpty()) cur.statusText else line
        }
      cur.copy(
        statusText = statusText,
        bufferPercent = reading.percent.toFloat(),
        bufferText = previewText,
        cachePaused = reading.cachePaused,
        downloadRateKbps = status.downloadRateKbps,
        peerCount = status.peers,
        bufferedSegments = reading.segments,
        subtitles = if (cur.streamUrl == before.streamUrl && subs != null && subs.size > cur.subtitles.size) subs else cur.subtitles,
        cacheMode = reading.mode,
      )
    }
    if (status.sessionStopped) {
      val err = status.error ?: "引擎会话已停止，已结束轮询"
      log("轮询停止：$err")
      state.update { it.copy(busy = false, statusText = "", errorText = err) }
      return true
    }
    if (status.handleInvalid) {
      val err = status.error ?: "当前焦点任务句柄已失效"
      log("焦点句柄失效（保留其他任务轮询）：$err")
      state.update { it.copy(busy = false, previewIndex = -1, streamUrl = "", errorText = err) }
      return false
    }
    status.error?.let { err ->
      log("轮询报错（继续轮询）：$err")
      state.update { it.copy(errorText = err) }
    }
    return false
  }

  fun close() {
    previewJob?.cancel()
    previewJob = null
    val srv =
      synchronized(serverLock) {
        val old = server
        server = null
        serverRoot = null
        old
      }
    if (srv != null) {
      Thread({ runCatching { srv.close() } }, "stream-server-close").also { it.isDaemon = true }.start()
    }
  }

  /** 确保流服务与目标根目录绑定一致，且对协程取消免疫（绝不泄漏已启动的 `StreamServer`）。 */
  private suspend fun ensureServerForRoot(root: File): StreamServer {
    val existing =
      synchronized(serverLock) {
        if (server != null && serverRoot == root) server else null
      }
    if (existing != null) return existing
    return withContext(Dispatchers.IO) {
      val created = StreamServer(listOf(root), engine.pieceSource())
      try {
        created.start()
        if (!currentCoroutineContext().isActive) {
          runCatching { created.close() }
          throw CancellationException("预览已取消，已回收新建流服务")
        }
        val previous = synchronized(serverLock) {
          val old = server
          server = created
          serverRoot = root
          old
        }
        runCatching { previous?.close() }
        created
      } catch (e: Throwable) {
        runCatching { created.close() }
        throw e
      }
    }
  }

  private suspend fun stopEngineAndServerLocked(wantStopService: Boolean) {
    val gen = nextServiceGeneration()
    engineMutex.withLock {
      withContext(Dispatchers.IO) {
        runCatching { engine.stopPreview() }
        val srv =
          synchronized(serverLock) {
            val old = server
            server = null
            serverRoot = null
            old
          }
        srv?.let { runCatching { it.close() } }
      }
      if (wantStopService) onStopServiceIfIdle(gen)
    }
  }

  private suspend fun closeServerOnIo() {
    val srv =
      synchronized(serverLock) {
        val old = server
        server = null
        serverRoot = null
        old
      }
    if (srv != null) {
      withContext(NonCancellable + Dispatchers.IO) { runCatching { srv.close() } }
    }
  }
}
