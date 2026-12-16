package com.bitseed.magnetviewer.ui.magnet

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.bitseed.magnetviewer.IncomingLink
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitseed.magnetviewer.data.TrackerSubscriptionStore
import com.bitseed.magnetviewer.core.model.ParseResult
import com.bitseed.magnetviewer.core.model.TorrentFile
import com.bitseed.magnetviewer.core.model.humanSize
import com.bitseed.magnetviewer.core.states.STATE_DELETED
import com.bitseed.magnetviewer.core.states.STATE_DOWNLOADING
import com.bitseed.magnetviewer.core.states.STATE_FAILED
import com.bitseed.magnetviewer.core.states.STATE_META_FETCH
import com.bitseed.magnetviewer.core.states.STATE_PAUSED
import com.bitseed.magnetviewer.core.states.STATE_STOPPED
import com.bitseed.magnetviewer.data.AppLog
import com.bitseed.magnetviewer.data.AppSettings
import com.bitseed.magnetviewer.data.FileExport
import com.bitseed.magnetviewer.data.HistoryStore
import com.bitseed.magnetviewer.data.MagnetStorage
import com.bitseed.magnetviewer.data.PROXY_TYPE_NONE
import com.bitseed.magnetviewer.data.SettingsStore
import com.bitseed.magnetviewer.data.TaskRecord
import com.bitseed.magnetviewer.data.TorrentImportHelper
import com.bitseed.magnetviewer.data.normalizeInfoHash
import com.bitseed.magnetviewer.data.previewDirFor
import com.bitseed.magnetviewer.data.taskFromResult
import com.bitseed.magnetviewer.data.upsertTask
import com.bitseed.magnetviewer.engine.BtEngine
import com.bitseed.magnetviewer.engine.PARSE_ONLY_NO_SELECTION_NOTE
import com.bitseed.magnetviewer.engine.ProxyDecision
import com.bitseed.magnetviewer.engine.StallWatch
import com.bitseed.magnetviewer.engine.TaskSnapshot
import com.bitseed.magnetviewer.engine.decideEffectiveProxy
import com.bitseed.magnetviewer.service.DownloadService
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 主界面状态机协调器：
 * - 持有 UI 状态流 [state] 与任务管理主链（解析、多任务切换、暂停/继续、转正、移除、设置热更新、导出/分享）；
 * - 预览/流服务生命周期委托给 [PreviewController]；
 * - 图片画廊状态与按需切图委托给 [GalleryController]；
 * - 磁盘清单持久化、启动恢复与缓存配额委托给 [TaskPersistenceController]。
 */
class MagnetViewModel(private val appContext: Context, settingsStore: SettingsStore? = null) : ViewModel() {

  private val store: SettingsStore? =
    settingsStore ?: runCatching { SettingsStore.instance(appContext) }.getOrElse { e -> log("设置存储不可用：" + e.message); null }

  private val _state = MutableStateFlow(MagnetUiState())
  val state: StateFlow<MagnetUiState> = _state.asStateFlow()

  private var currentFiles: List<TorrentFile> = emptyList()
  @Volatile private var currentInfoHash: String = ""
  @Volatile private var currentSource: String = ""

  private var watchdog: Job? = null
  private var pollJob: Job? = null
  var settingsReady by mutableStateOf(false)
    private set
  private var importJob: Job? = null
  private var persistenceStarted = false
  private var settingsJob: Job? = null

  /** 下载停滞看门狗（C-01）：每秒采样已下载字节与 peer 数，产出 `stallNote`。 */
  private val stallWatch = StallWatch()

  /** 前台服务启停闸门：每次起服务自增代次，防止在途 `stopIfIdle` 与 `startForegroundService` 竞态。 */
  private val serviceGate = Any()
  private var serviceGeneration = 0
  private val toastSeq = AtomicLong(0L)

  private val engine: BtEngine =
    BtEngine(
      object : BtEngine.Listener {
        override fun onMetadataReady(infoHash: String, result: ParseResult, focused: Boolean, download: Boolean) {
          watchdog?.cancel()
          log("UI 收到元数据就绪：name=${result.name} 文件数=${result.files.size} infohash=${infoHash.take(12)}… focused=$focused")
          if (focused) {
            currentFiles = result.files
            currentInfoHash = infoHash
            val mapped = result.viewFiles.map { f -> MagnetFileItem(f.index, f.name, f.path, humanSize(f.size), f.isVideo, f.isImage) }
            val initialSel = FileSelectionLogic.initialSelection(persistence.get(infoHash)?.selected.orEmpty(), mapped)
            _state.update { st ->
              st.copy(
                busy = false,
                errorText = null,
                statusText = "元数据就绪（未下载本体）",
                torrentName = result.name,
                infoHash = infoHash,
                totalSizeText = humanSize(result.totalSize),
                files = mapped,
                selectedFilePaths = initialSel,
              )
            }
            val src = sourceFor(infoHash).ifBlank { currentSource }
            if (src.startsWith("magnet:?", ignoreCase = true)) {
              recordHistoryAsync(src, result.name)
            }
          } else {
            _state.update {
              it.copy(busy = false, statusText = "元数据就绪：${result.name}（任务列表已更新）")
            }
          }
          persistence.upsertRecordFromResult(infoHash, result, currentTaskState(infoHash), download = download)
          persistence.requestResume("元数据就绪")
          refreshTasksSoon()
        }

        override fun onMetadataError(message: String, infoHash: String) {
          watchdog?.cancel()
          log("UI 收到元数据错误：$message（任务=${infoHash.ifEmpty { "-" }}）")
          _state.update { it.copy(busy = false, statusText = "", errorText = message) }
          if (infoHash.isNotEmpty() && persistence.get(infoHash) != null) {
            persistence.markStateFor(infoHash, STATE_FAILED, "元数据阶段失败", error = message)
          }
        }

        override fun onStorageMove(infoHash: String, success: Boolean) {
          viewModelScope.launch {
            if (success) {
              previewController.storageMoved(infoHash)
              syncFromEngine()
              postToast("文件已保存到下载目录")
            } else postToast("搬运失败，继续使用原目录")
          }
        }

        override fun onStatus(message: String) {
          log("UI 状态：$message")
          _state.update { it.copy(statusText = message) }
        }

        override fun onTaskStateChanged(infoHash: String, state: String) {
          log("UI 收到任务状态变化：${infoHash.take(12)}… → $state")
          if (state == STATE_DELETED) {
            val isFocused = currentInfoHash == infoHash
            persistence.removeRecord(infoHash, "任务已移除")
            if (isFocused) currentInfoHash = ""
            _state.update { cur ->
              cur.copy(
                taskState = if (isFocused) "" else cur.taskState,
                persistedTaskCount = persistence.tasks.size,
              )
            }
            refreshTasksSoon()
            return
          }
          if (persistence.get(infoHash) == null) {
            refreshTasksSoon()
            return
          }
          persistence.markStateFor(infoHash, state, "状态变化 $state")
          refreshTasksSoon()
        }
      },
    )

  private val persistence: TaskPersistenceController =
    TaskPersistenceController(
      appContext = appContext,
      scope = viewModelScope,
      engine = engine,
      state = _state,
      currentInfoHashProvider = { currentInfoHash },
      onSetCurrentFocus = { ih, files, src ->
        currentInfoHash = ih
        currentFiles = files
        if (!src.isNullOrEmpty()) currentSource = src
      },
      sourceFor = ::sourceFor,
      onSyncAfterRestore = ::syncFromEngine,
      log = ::log,
    )

  private val previewController: PreviewController =
    PreviewController(
      appContext = appContext,
      scope = viewModelScope,
      engine = engine,
      state = _state,
      currentFilesProvider = { currentFiles },
      onStartService = ::startServiceForTask,
      onStopServiceIfIdle = ::stopServiceIfIdleForGeneration,
      nextServiceGeneration = { synchronized(serviceGate) { ++serviceGeneration } },
      onPersistCurrentTask = { reason, st -> persistence.persistCurrentTask(reason, st) },
      onMarkState = { st, reason -> persistence.markState(st, reason) },
      onPostToast = ::postToast,
      log = ::log,
    )

  private val galleryController: GalleryController =
    GalleryController(
      scope = viewModelScope,
      engine = engine,
      state = _state,
      currentInfoHashProvider = { currentInfoHash },
      currentFilesProvider = { currentFiles },
      taskRecordProvider = { ih -> persistence.get(ih) },
      onStopVideoPreview = { previewController.stopPreviewInternal(wantStopService = false) },
      withPreviewLock = { block -> previewController.withPreviewLock(block) },
      onStartService = ::startServiceForTask,
      onPersistCurrentTask = { reason, st -> persistence.persistCurrentTask(reason, st) },
      log = ::log,
    )

  private fun currentTaskState(hash: String) = engine.taskState(hash) ?: STATE_PAUSED

  private val connectivity = runCatching { appContext.getSystemService(ConnectivityManager::class.java) }.getOrNull()
  private var networkJob: Job? = null
  private val callback = object : ConnectivityManager.NetworkCallback() {
    private var current = runCatching { connectivity?.activeNetwork }.getOrNull()

    override fun onAvailable(network: Network) {
      if (current == network) return
      current = network
      networkJob?.cancel()
      networkJob = viewModelScope.launch(Dispatchers.IO) {
        delay(1500)
        engine.onNetworkChanged()
      }
    }

    override fun onLost(network: Network) {
      if (current == network) {
        current = null
        networkJob?.cancel()
      }
    }
  }

  init {
    runCatching { connectivity?.registerDefaultNetworkCallback(callback) }
      .onFailure { log("无法监听默认网络变化") }
    startPolling()
    observeSettings()
    loadHistoryAsync()
  }

  private fun log(message: String) = AppLog.log(message)

  private fun postToast(message: String) {
    _state.update { it.copy(toastEvent = UiToast(toastSeq.incrementAndGet(), message)) }
  }

  // ---------------------------------------------------------------- 历史与轻量提示

  private fun loadHistoryAsync() {
    viewModelScope.launch {
      val items = withContext(Dispatchers.IO) {
        val root = persistence.cacheRootOrNull() ?: return@withContext emptyList()
        HistoryStore.load(root)
      }
      _state.update { it.copy(history = items) }
    }
  }

  private fun recordHistoryAsync(source: String, title: String = "") {
    viewModelScope.launch {
      val items = withContext(Dispatchers.IO) {
        val root = persistence.cacheRootOrNull() ?: return@withContext emptyList()
        HistoryStore.push(root, source, title)
      }
      _state.update { it.copy(history = items) }
    }
  }

  fun clearHistory() {
    viewModelScope.launch {
      withContext(Dispatchers.IO) {
        persistence.cacheRootOrNull()?.let { HistoryStore.clear(it) }
      }
      _state.update { it.copy(history = emptyList()) }
      postToast("已清空解析历史")
    }
  }

  fun clearToast(consumedId: Long) {
    _state.update { cur ->
      if (cur.toastEvent?.id == consumedId) cur.copy(toastEvent = null) else cur
    }
  }

  // ---------------------------------------------------------------- 输入 / 磁力链与本地种子解析

  fun onInputChange(value: String) {
    _state.update { it.copy(input = value) }
  }

  /** 接收系统外部唤起（浏览器 magnet: 链接或本地 .torrent Uri）；返回是否合法启动解析。 */
  fun resolveConfirmedLink(link: IncomingLink): Boolean {
    if (!settingsReady || _state.value.busy || importJob?.isActive == true) return false
    val magnetUri = link.magnetUri
    val torrentUri = link.torrentUri
    if (!magnetUri.isNullOrBlank()) {
      onInputChange(magnetUri)
      return resolve()
    } else if (torrentUri != null) {
      resolveTorrentUri(torrentUri)
      return true
    }
    return false
  }

  /** 校验并启动磁力链解析；返回 true 表示校验通过已启动解析，false 表示输入非法（不关弹窗）。 */
  fun resolve(): Boolean {
    if (!settingsReady) {
      postToast("网络设置尚未就绪，请稍后重试")
      return false
    }
    val uri = _state.value.input.trim()
    if (!uri.startsWith("magnet:?", ignoreCase = true)) {
      _state.update { it.copy(errorText = "请输入合法磁力链接（以 magnet:? 开头）") }
      return false
    }
    log("点击解析：uri 长度=${uri.length}")
    recordHistoryAsync(uri)
    previewController.stopPreviewInternal(wantStopService = false)
    currentFiles = emptyList()
    currentSource = uri
    startServiceForTask()
    val timeoutSeconds = _state.value.settings.metadataTimeout
    _state.update {
      it.copy(
        busy = true,
        errorText = null,
        statusText = "正在通过 DHT 获取元数据（不下载本体）…",
        torrentName = "",
        infoHash = "",
        totalSizeText = "",
        files = emptyList(),
        selectedFilePaths = emptySet(),
        previewIndex = -1,
        previewTitle = "",
        previewNote = "",
        bufferPercent = 0f,
        bufferText = "",
        streamUrl = "",
        cachePaused = false,
        seekFraction = 0f,
        seekByte = 0L,
        seekNote = "",
      )
    }
    viewModelScope.launch {
      val root = withContext(Dispatchers.IO) { MagnetStorage.cacheRoot(appContext) }
      val dir = withContext(Dispatchers.IO) { engine.addMagnet(uri, root) }
      if (dir == null) return@launch
      syncFocusFromEngine()
      refreshTasksSoon()
      if (engine.taskResult(currentInfoHash) == null && engine.taskState(currentInfoHash) in setOf(STATE_PAUSED, STATE_STOPPED)) {
        _state.update { it.copy(busy = false, statusText = "任务已暂停，请在任务列表继续") }
        return@launch
      }
      persistence.enforceCacheLimit("解析后")
      persistence.refreshCacheUsage()
      watchdog?.cancel()
      watchdog =
        viewModelScope.launch {
          delay(timeoutSeconds * 1000L)
          if (_state.value.busy) {
            _state.update {
              it.copy(busy = false, statusText = "", errorText = "获取元数据超时（${timeoutSeconds}s）· ${engine.networkDiagnostics()}")
            }
          }
        }
    }
    return true
  }

  /** 解析本地 `.torrent` 文件（有界 8MB 拷贝 + 清扫孤儿临时文件，保留活跃任务来源）。 */
  fun resolveTorrentUri(uri: Uri) {
    if (!settingsReady || _state.value.busy || importJob?.isActive == true) {
      postToast("网络设置未就绪或正在解析，请稍后重试")
      return
    }
    previewController.stopPreviewInternal(wantStopService = false)
    currentFiles = emptyList()
    startServiceForTask()
    _state.update {
      it.copy(
        busy = true,
        errorText = null,
        statusText = "正在导入本地种子文件…",
        torrentName = "",
        infoHash = "",
        totalSizeText = "",
        files = emptyList(),
        selectedFilePaths = emptySet(),
        previewIndex = -1,
        streamUrl = "",
      )
    }
    importJob = viewModelScope.launch {
      val protectedSources = persistence.protectedSources()
      val result = withContext(Dispatchers.IO) {
        var pending: File? = null
        try {
          val root = MagnetStorage.cacheRoot(appContext)
          val copy = appContext.contentResolver.openInputStream(uri)?.use { input ->
            TorrentImportHelper.copyBounded(root, input, protectedPaths = protectedSources).also {
              if (it is TorrentImportHelper.CopyResult.Ok) pending = it.file
            }
          } ?: TorrentImportHelper.CopyResult.Failed("无法打开所选种子文件")
          if (copy is TorrentImportHelper.CopyResult.Ok) {
            if (!isActive) throw CancellationException()
            currentSource = copy.file.absolutePath
            if (engine.addTorrentFile(copy.file, root) == null) return@withContext null
            pending = null // 已由任务持有，用于恢复
          }
          copy
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          TorrentImportHelper.CopyResult.Failed(e.message ?: e.javaClass.simpleName)
        } finally {
          if (pending?.delete() == false) log("未能清理无效种子副本")
        }
      }
      if (result !is TorrentImportHelper.CopyResult.Ok) {
        _state.update {
          val error = when (result) {
            is TorrentImportHelper.CopyResult.TooLarge -> "种子文件超过 ${result.limitBytes / (1024 * 1024)}MB 上限"
            is TorrentImportHelper.CopyResult.Failed -> "读取种子文件失败：${result.reason}"
            else -> it.errorText
          }
          it.copy(busy = false, errorText = error)
        }
        return@launch
      }
      syncFocusFromEngine()
      refreshTasksSoon()
      persistence.enforceCacheLimit("解析本地种子后")
      persistence.refreshCacheUsage()
    }
  }

  /** 对失败任务执行真正重试：先校验来源有效 → 再清理旧失败记录（保留数据）→ 重新解析。 */
  fun retryTask(infoHash: String): Boolean {
    val rec = persistence.get(infoHash)
    val src = rec?.source?.trim().orEmpty().ifBlank { sourceFor(infoHash) }
    if (src.isEmpty()) {
      postToast("无法重试：缺少原始资源链接")
      return false
    }
    val isMagnet = src.startsWith("magnet:?", ignoreCase = true)
    if (!isMagnet && !File(src).isFile) {
      postToast("原本地种子文件已不存在，请重新选择")
      return false
    }
    viewModelScope.launch {
      withContext(Dispatchers.IO) { runCatching { engine.removeTask(infoHash, deleteData = false) } }
      persistence.removeRecord(infoHash, "失败重试清理旧记录")
      if (isMagnet) {
        onInputChange(src)
        resolve()
      } else {
        val f = File(src)
        previewController.stopPreviewInternal(wantStopService = false)
        currentSource = f.absolutePath
        startServiceForTask()
        val root = withContext(Dispatchers.IO) { MagnetStorage.cacheRoot(appContext) }
        withContext(Dispatchers.IO) { engine.addTorrentFile(f, root) }
        syncFocusFromEngine()
        refreshTasksSoon()
      }
    }
    return true
  }

  // ---------------------------------------------------------------- 选择性下载与文件导出/分享

  fun toggleFileSelection(path: String) {
    _state.update { cur -> cur.copy(selectedFilePaths = FileSelectionLogic.toggle(cur.selectedFilePaths, path)) }
  }

  fun selectAllFiles() {
    _state.update { cur -> cur.copy(selectedFilePaths = FileSelectionLogic.selectAll(cur.files)) }
  }

  fun selectVideoFiles() {
    _state.update { cur -> cur.copy(selectedFilePaths = FileSelectionLogic.selectVideos(cur.files)) }
  }

  fun clearFileSelection() {
    _state.update { it.copy(selectedFilePaths = emptySet()) }
  }

  /** 将当前任务中已勾选的文件转为下载任务（复用 [promoteTask] 单一清理/迁目录主链）。 */
  fun promoteSelectedFiles(infoHash: String) {
    val selected = _state.value.selectedFilePaths.toList()
    if (selected.isEmpty()) {
      postToast("请至少勾选 1 个文件再开始下载")
      return
    }
    promoteTask(infoHash, selectedOverride = selected)
  }

  fun exportFile(fileIndex: Int) {
    val ih = currentInfoHash
    if (ih.isEmpty()) return
    viewModelScope.launch {
      val status = withContext(Dispatchers.IO) { engine.fileDiskStatus(ih, fileIndex) }
      if (status == null) {
        postToast("未找到对应文件记录")
        return@launch
      }
      val (diskFile, complete) = status
      if (!complete) {
        postToast("该文件尚未下载完成，请先下载完成后再导出")
        return@launch
      }
      postToast("正在导出 ${diskFile.name}…")
      val res = withContext(Dispatchers.IO) { FileExport.exportToPublicStorage(appContext, diskFile) }
      postToast(res.message)
    }
  }

  fun shareFile(fileIndex: Int) {
    val ih = currentInfoHash
    if (ih.isEmpty()) return
    viewModelScope.launch {
      val status = withContext(Dispatchers.IO) { engine.fileDiskStatus(ih, fileIndex) }
      if (status == null || !status.second) {
        postToast("请先等该文件下载完成后再分享")
        return@launch
      }
      val res = FileExport.shareLocalFile(appContext, status.first)
      if (!res.ok) postToast(res.message)
    }
  }

  // ---------------------------------------------------------------- 多任务操作

  fun focusTask(infoHash: String) {
    viewModelScope.launch {
      val switchingOther = currentInfoHash.isNotEmpty() && currentInfoHash != infoHash
      if (switchingOther) {
        previewController.stopPreviewInternal(wantStopService = false)
      }
      val ok = withContext(Dispatchers.IO) { runCatching { engine.focusTask(infoHash) }.getOrDefault(false) }
      if (!ok) {
        _state.update { it.copy(errorText = "切换任务失败：任务不存在（${infoHash.take(12)}…）") }
        return@launch
      }
      val res = withContext(Dispatchers.IO) { engine.taskResult(infoHash) }
      currentInfoHash = infoHash
      currentFiles = res?.files ?: persistence.get(infoHash)?.files ?: emptyList()
      val mappedItems =
        currentFiles.filter { !it.isPad }.map { f -> MagnetFileItem(f.index, f.name, f.path, humanSize(f.size), f.isVideo, f.isImage) }
      val initialSel = FileSelectionLogic.initialSelection(persistence.get(infoHash)?.selected.orEmpty(), mappedItems)
      _state.update { st ->
        st.copy(
          torrentName = res?.name ?: persistence.get(infoHash)?.name ?: infoHash,
          infoHash = infoHash,
          totalSizeText = humanSize(res?.totalSize ?: persistence.get(infoHash)?.totalSize ?: 0L),
          files = mappedItems,
          selectedFilePaths = initialSel,
          taskState = persistence.get(infoHash)?.state ?: st.taskState,
          previewIndex = -1,
          previewTitle = "",
          streamUrl = "",
          previewNote = "",
          errorText = null,
          statusText = "焦点任务：${res?.name ?: infoHash}",
          parseOnlyNote = null,
        )
      }
      syncFromEngine()
    }
  }

  fun pauseTask(infoHash: String) {
    viewModelScope.launch {
      val ok = withContext(Dispatchers.IO) { runCatching { engine.pauseTask(infoHash) }.getOrDefault(false) }
      persistence.markStateFor(infoHash, if (ok) STATE_PAUSED else null, "暂停任务", if (ok) "" else "暂停失败：句柄不可用")
      _state.update { it.copy(statusText = if (ok) "已暂停任务（${infoHash.take(12)}…）" else "暂停失败：句柄不可用") }
      syncFromEngine()
    }
  }

  fun resumeTask(infoHash: String) {
    viewModelScope.launch {
      startServiceForTask()
      val ok = withContext(Dispatchers.IO) { runCatching { engine.resumeTask(infoHash) }.getOrDefault(false) }
      val nextState = if (ok) withContext(Dispatchers.IO) { runCatching { engine.resumeStateFor(infoHash) }.getOrNull() } else null
      val parseOnly = nextState == STATE_PAUSED
      persistence.markStateFor(infoHash, nextState, "继续任务", if (ok) "" else "继续失败：句柄不可用")
      _state.update {
        it.copy(
          statusText =
            when {
              !ok -> "继续失败：句柄不可用"
              parseOnly -> PARSE_ONLY_NO_SELECTION_NOTE
              else -> "已继续任务（${infoHash.take(12)}…）"
            },
          parseOnlyNote = if (parseOnly) PARSE_ONLY_NO_SELECTION_NOTE else null,
        )
      }
      syncFromEngine()
    }
  }

  /** 转正（桌面 D10 + 选择性下载唯一主链）：迁目录、释放旧根 StreamServer、回写选中文件并启动下载。 */
  fun promoteTask(infoHash: String, selectedOverride: List<String>? = null) {
    viewModelScope.launch {
      startServiceForTask()
      _state.update { it.copy(statusText = "正在转正（搬运数据目录 → downloads/）…") }
      val selected = selectedOverride ?: persistence.get(infoHash)?.selected ?: emptyList()
      val ok =
        withContext(Dispatchers.IO) {
          previewController.withPreviewLock {
            runCatching { engine.promoteTask(infoHash, selected.ifEmpty { null }) }.getOrDefault(false)
          }
        }
      if (ok) {
        if (!selectedOverride.isNullOrEmpty()) {
          persistence.updateRecord(infoHash, "选择性下载写入") { existing ->
            existing.copy(selected = selectedOverride, download = true)
          }
        }
        val countHint = if (selectedOverride != null) "已开始下载所选的 ${selectedOverride.size} 个文件" else "已转为完整下载任务"
        _state.update { it.copy(statusText = countHint, parseOnlyNote = null) }
        postToast(countHint)
      } else {
        _state.update { it.copy(errorText = "转正失败（任务不存在或句柄不可用）") }
        postToast("启动下载失败：任务句柄不可用")
      }
      syncFromEngine()
    }
  }

  fun setTaskPriority(infoHash: String, priority: Int) {
    viewModelScope.launch {
      val ok = withContext(Dispatchers.IO) { runCatching { engine.setTaskPriority(infoHash, priority) }.getOrDefault(false) }
      _state.update {
        it.copy(statusText = if (ok) "优先级已设为 $priority（影响下载队列与并发）" else "优先级设置被拒绝（值域 0..3）")
      }
      syncFromEngine()
    }
  }

  fun removeTask(infoHash: String, deleteData: Boolean) {
    val record = persistence.get(infoHash)
    // 必须在 engine.removeTask 之前捕获 wasFocused（引擎内部会同步回调 onTaskStateChanged(STATE_DELETED) 清空 currentInfoHash）
    val wasFocused = currentInfoHash == infoHash
    viewModelScope.launch {
      val ok = withContext(Dispatchers.IO) { runCatching { engine.removeTask(infoHash, deleteData) }.getOrDefault(false) }
      if (!ok) {
        _state.update { it.copy(errorText = "移除失败：任务不在列表中（${infoHash.take(12)}…）") }
        return@launch
      }
      persistence.removeRecord(infoHash, "移除任务")
      if (wasFocused) {
        currentInfoHash = ""
        currentFiles = emptyList()
        previewController.resetOnTaskRemoved()
      }
      val (root, dir, kept) =
        withContext(Dispatchers.IO) {
          val r = persistence.cacheRootOrNull()
          val d = record?.savePath?.takeIf { it.isNotEmpty() }?.let { File(it) } ?: r?.let { previewDirFor(it, infoHash) }
          Triple(r, d, d != null && d.exists())
        }
      log(
        "移除任务：${infoHash.take(12)}…（删数据=$deleteData；目录 ${dir?.path}）" +
          if (deleteData) " → 目标目录已删除=${!kept}" else " → 目标目录保留=$kept",
      )
      _state.update { cur ->
        val base =
          if (wasFocused) {
            cur.copy(
              torrentName = "",
              infoHash = "",
              totalSizeText = "",
              files = emptyList(),
              selectedFilePaths = emptySet(),
              taskState = "",
              previewIndex = -1,
              previewTitle = "",
              streamUrl = "",
              previewNote = "",
              cachePaused = false,
              previewFailed = false,
            )
          } else {
            cur
          }
        base.copy(
          statusText =
            if (deleteData) "已移除任务并删除数据目录" else "已移除任务（数据保留${if (dir != null) "：" + dir.path else ""}）",
          persistedTaskCount = persistence.tasks.size,
        )
      }
      persistence.refreshCacheUsage(root)
      syncFromEngine()
    }
  }

  fun removeCurrentTask(deleteUserData: Boolean = false) {
    val ih = currentInfoHash
    if (ih.isEmpty() || persistence.get(ih) == null) {
      _state.update { it.copy(errorText = "没有可移除的任务（清单为空）") }
      return
    }
    removeTask(ih, deleteUserData)
  }

  // ---------------------------------------------------------------- 设置与缓存清理

  fun saveSettings(s: AppSettings) {
    val v = s.sanitized()
    viewModelScope.launch {
      try {
        if (store != null) {
          // 落盘后 observeSettings() 自动收到变更并调用一次 applySettings(v)，避免重复探活与配额
          store.save(v)
        } else {
          applySettings(v)
        }
        _state.update {
          it.copy(
            settings = v,
            settingsNote =
              "已保存并生效：主题=${v.uiTheme} 限速=${v.downloadRateLimit}KB/s 超时=${v.metadataTimeout}s 缓存模式=${v.previewCacheMode} 代理=${v.proxyType}",
          )
        }
      } catch (e: Throwable) {
        log("保存设置失败：" + (e.message ?: e.javaClass.simpleName))
        _state.update { it.copy(settingsNote = "保存失败：" + (e.message ?: e.javaClass.simpleName)) }
      }
    }
  }

  fun clearCacheNow() = persistence.clearCacheNow()

  private val progressWriter = java.util.concurrent.Executors.newSingleThreadExecutor()

  fun saveProgress(hash: String, index: Int, position: Long, duration: Long) {
    if (index < 0 || progressWriter.isShutdown) return
    progressWriter.execute {
      runCatching {
        com.bitseed.magnetviewer.data.PlaybackProgressStore.save(
          MagnetStorage.cacheRoot(appContext), hash, index, position, duration,
        )
      }.onFailure { log("保存播放进度失败：${it.message}") }
    }
  }

  suspend fun prewarm(generation: Long, next: TorrentFile) = previewController.prewarm(generation, next)

  fun onAppStop() = persistence.onAppStop()

  fun onNotificationPermissionResult(granted: Boolean) {
    log("通知权限结果：granted=$granted")
    _state.update {
      it.copy(
        notificationsGranted = granted,
        statusText = if (granted) it.statusText else "通知权限被拒：后台任务照常运行，只是没有通知",
      )
    }
  }

  // ---------------------------------------------------------------- 委托：视频预览与图片画廊

  fun preview(fileIndex: Int) = previewController.preview(fileIndex)
  fun retryPreview() = previewController.retryPreview()
  fun pausePreview() = previewController.pausePreview()
  fun resumePreview() = previewController.resumePreview()
  fun stopPreview() = previewController.stopPreview()
  fun togglePlayback() = previewController.togglePlayback()
  fun previewScrub(fraction: Float) = previewController.previewScrub(fraction)
  suspend fun onStreamRecover() = previewController.onStreamRecover()

  fun previewSeek(fraction: Float, positionMs: Long) = previewController.previewSeek(fraction, positionMs)
  fun openCurrentInExternalPlayer() = previewController.openCurrentInExternalPlayer()

  fun openGallery(fileIndex: Int) = galleryController.openGallery(fileIndex)
  fun galleryOpenImage(position: Int) = galleryController.galleryOpenImage(position)
  fun galleryBackToGrid() = galleryController.galleryBackToGrid()
  fun closeGallery() = galleryController.closeGallery()

  // ---------------------------------------------------------------- 内部：引擎快照同步、设置流与轮询

  private fun observeSettings() {
    val s = store ?: run {
      _state.update { it.copy(errorText = "无法读取网络设置，已暂停任务启动") }
      return
    }
    settingsJob?.cancel()
    settingsJob =
      viewModelScope.launch {
        try {
          s.settings.collect { v ->
            _state.update { it.copy(settings = v) }
            if (v.proxyType != PROXY_TYPE_NONE && v.proxyHost.isBlank()) {
              allowSubscription = false
              refreshJob?.cancel()
              withContext(Dispatchers.IO) { subscriptions?.cancel() }
              settingsReady = false
              _state.update { it.copy(errorText = "请先填写代理服务器地址或关闭代理") }
              return@collect
            }
            applySettings(v)
            settingsReady = true
            if (!persistenceStarted) {
              persistenceStarted = true
              persistence.start()
            }
            log("设置已下发引擎：代理=${v.proxyType}/${v.proxyHost}:${v.proxyPort} 限速=${v.downloadRateLimit}KB/s 超时=${v.metadataTimeout}s 缓存模式=${v.previewCacheMode} 主题=${v.uiTheme}")
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Throwable) {
          log("设置流异常：" + (e.message ?: e.javaClass.simpleName))
        }
      }
  }

  @Volatile private var allowSubscription = false
  private var subscriptions: TrackerSubscriptionStore? = null
  private var refreshJob: kotlinx.coroutines.Job? = null

  fun refreshTrackers() {
    if (!allowSubscription || refreshJob?.isActive == true) return
    val cache = subscriptions ?: return
    refreshJob = viewModelScope.launch(Dispatchers.IO) {
      val result = runCatching { cache.refresh({ isActive && allowSubscription }) }
        .onFailure { log("Tracker 更新失败：" + it.message) }.getOrNull()
      if (!isActive || !allowSubscription) return@launch
      if (result != null) engine.setSubscription(result)
      _state.update { it.copy(networkNote = engine.networkDiagnostics(),
        settingsNote = if (result == null) "更新失败，保留原订阅" else "公共 Tracker 已更新") }
    }
  }

  private suspend fun applySettings(s: AppSettings) {
    val v = s.sanitized()
    allowSubscription = v.canRefreshTrackers()
    if (!allowSubscription) refreshJob?.cancel()
    AppLog.syncFromSettings(v)
    // 先切换会话策略，再做可能超时的网络探活。
    val decision =
      withContext(Dispatchers.IO) {
        if (!allowSubscription) subscriptions?.cancel()
        engine.applyProxy(v.toProxyConfig(), v.transportMode)
        engine.applyAntiLeech(v.antiLeech)
        runCatching { decideEffectiveProxy(v.toProxyConfig()) }.getOrElse { e ->
          log("代理探活异常：保留代理（" + (e.message ?: e.javaClass.simpleName) + "）")
          ProxyDecision(
            effective = v.toProxyConfig(),
            note = "代理探活失败：保留代理（" + (e.message ?: e.javaClass.simpleName) + "）",
            ok = false,
          )
        }
      }
    val cached = withContext(Dispatchers.IO) {
      runCatching {
        val cache = subscriptions ?: TrackerSubscriptionStore(MagnetStorage.cacheRoot(appContext)).also { subscriptions = it }
        cache.load()
      }.getOrElse {
        log("Tracker 缓存不可用：" + it.message)
        com.bitseed.magnetviewer.data.Subscription()
      }
    }
    if (decision.note != null) log("代理状态：${decision.note}")
    withContext(Dispatchers.IO) {
      runCatching { engine.applyRateLimit(v.downloadRateLimit) }
      runCatching { engine.applyMetadataTimeout(v.metadataTimeout) }
      runCatching { engine.setPreviewCacheMode(v.previewCacheMode) }
      runCatching { engine.applyPortMapping(v.portMapping) }
      engine.setSubscription(cached, v.extraTrackers)
    }
    if (!cached.fresh(System.currentTimeMillis())) refreshTrackers()
    _state.update {
      it.copy(
        cacheMode = engine.previewCacheMode(),
        networkNote = engine.networkDiagnostics(),
        proxyNote = decision.note,
        statusText = if (decision.note != null) decision.note else it.statusText,
      )
    }
    persistence.enforceCacheLimit("设置变更（上限 ${v.cacheLimitMb} MB）")
    persistence.refreshCacheUsage()
  }

  private fun refreshTasksSoon() {
    viewModelScope.launch {
      try {
        syncFromEngine()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Throwable) {
        log("任务列表同步异常（已忽略）：" + (e.message ?: e.javaClass.simpleName))
      }
    }
  }

  private suspend fun syncFocusFromEngine() {
    val ih = withContext(Dispatchers.IO) { runCatching { engine.infoHash() }.getOrDefault("") }
    if (ih == currentInfoHash) return
    currentInfoHash = ih
    val res = if (ih.isEmpty()) null else withContext(Dispatchers.IO) { engine.taskResult(ih) }
    val rec = persistence.get(ih)
    currentFiles = res?.files ?: rec?.files ?: emptyList()
    val mapped =
      currentFiles.filter { !it.isPad }.map { f -> MagnetFileItem(f.index, f.name, f.path, humanSize(f.size), f.isVideo, f.isImage) }
    val sel = FileSelectionLogic.initialSelection(rec?.selected.orEmpty(), mapped)
    log("焦点对齐引擎：${ih.ifEmpty { "-" }}")
    _state.update { st ->
      st.copy(
        torrentName = res?.name ?: rec?.name ?: "",
        infoHash = ih,
        totalSizeText = humanSize(res?.totalSize ?: rec?.totalSize ?: 0L),
        files = mapped,
        selectedFilePaths = sel,
        taskState = rec?.state ?: "",
      )
    }
  }

  private suspend fun syncFromEngine() {
    syncFocusFromEngine()
    val snaps = withContext(Dispatchers.IO) { runCatching { engine.taskSnapshots() }.getOrElse { emptyList() } }
    if (snaps.isEmpty() && persistence.tasks.isEmpty()) {
      _state.update { it.copy(taskRows = emptyList()) }
      return
    }
    var next = persistence.tasks
    var changed = false
    for (s in snaps) {
      if (!isPersistableKey(s.infoHash)) continue
      val cur = next[s.infoHash]
      val res = if (s.hasMetadata) withContext(Dispatchers.IO) { engine.taskResult(s.infoHash) } else null
      if (cur == null) {
        val rec =
          try {
            if (res != null) {
              taskFromResult(
                res,
                source = sourceFor(s.infoHash),
                savePath = s.savePath,
                state = s.state,
                download = s.download,
                priority = s.priority,
                createdAt = nowSeconds(),
              )
            } else {
              TaskRecord(
                infoHash = s.infoHash,
                source = sourceFor(s.infoHash),
                name = s.name,
                state = s.state,
                priority = s.priority,
                savePath = s.savePath,
                download = s.download,
                createdAt = nowSeconds(),
              )
            }
          } catch (e: Throwable) {
            log("任务记录构造失败（${s.infoHash.take(12)}…）：" + (e.message ?: e.javaClass.simpleName))
            null
          }
        if (rec != null) {
          next = upsertTask(next, rec)
          changed = true
          log("任务记录新增（引擎快照）：${s.infoHash.take(12)}… ${s.name} state=${s.state}")
        }
      } else {
        val merged =
          if (cur.files.isEmpty() && res != null) {
            cur.copy(
              files = res.files,
              totalSize = res.totalSize,
              name = res.name.ifEmpty { cur.name },
              selected = cur.selected.ifEmpty { res.viewFiles.map { it.path } },
            )
          } else {
            cur
          }
        val updated =
          merged.copy(
            state = s.state,
            savePath = s.savePath.ifEmpty { merged.savePath },
            download = s.download,
            priority = s.priority,
            selected = if (s.selected.isNotEmpty()) s.selected else merged.selected,
            error = s.error.ifEmpty { merged.error },
          )
        if (updated != cur) {
          next = next + (s.infoHash to updated)
          changed = true
        }
      }
    }
    if (changed) persistence.replaceAll(next, "任务同步")

    val rows = snaps.filter { isPersistableKey(it.infoHash) }.map { rowOf(it) }
    val focusSnap = snaps.firstOrNull { it.infoHash == currentInfoHash }
    val downloading = focusSnap != null && (focusSnap.state == STATE_DOWNLOADING || focusSnap.state == STATE_META_FETCH)
    val stallNote =
      if (focusSnap == null) stallWatch.sample(active = false, downloadedBytes = 0L, peers = 0)
      else stallWatch.sample(downloading, focusSnap.downloadedBytes, focusSnap.peers, focusSnap.infoHash)
    if (stallNote != _state.value.stallNote) {
      log("下载停滞提示：" + (stallNote ?: "已恢复（字节继续增长）"))
    }
    _state.update { it.copy(taskRows = rows, persistedTaskCount = persistence.tasks.size, stallNote = stallNote) }
  }

  private fun isPersistableKey(ih: String): Boolean =
    runCatching { normalizeInfoHash(ih) != null }.getOrDefault(false)

  private fun sourceFor(infoHash: String): String {
    val known = persistence.get(infoHash)?.source?.takeIf { it.isNotEmpty() }
    if (known != null) return known
    if (infoHash == currentInfoHash && currentSource.isNotEmpty()) return currentSource
    return "magnet:?xt=urn:btih:$infoHash"
  }

  private fun rowOf(s: TaskSnapshot): TaskRow {
    val percentText = if (s.progressKnown) "${(s.progress * 100.0).roundToInt().coerceIn(0, 100)}%" else ""
    val note = if (!s.download && s.hasMetadata && s.selected.isEmpty()) PARSE_ONLY_NO_SELECTION_NOTE else ""
    return TaskRow(
      infoHash = s.infoHash,
      name = s.name,
      state = s.state,
      totalSizeText = humanSize(s.totalSize),
      downloadedText = humanSize(s.downloadedBytes),
      progressPercent = if (s.progressKnown) (s.progress * 100.0).roundToInt().coerceIn(0, 100) else 0,
      percentText = percentText,
      note = note,
      priority = s.priority,
      isDownload = s.download,
      savePath = s.savePath,
      focused = s.infoHash == currentInfoHash,
      expanded = false,
      files = emptyList(),
      error = s.error,
      rateText = if (s.rateKbps > 0) "${s.rateKbps} KB/s" else "",
    )
  }

  private fun startServiceForTask() {
    if (!engine.subscriptionFresh()) refreshTrackers()
    synchronized(serviceGate) {
      serviceGeneration++
      DownloadService.start(appContext)
    }
  }

  private fun stopServiceIfIdleForGeneration(gen: Int) {
    synchronized(serviceGate) {
      if (gen == serviceGeneration) DownloadService.stopIfIdle(appContext)
    }
  }

  private fun startPolling() {
    pollJob?.cancel()
    pollJob =
      viewModelScope.launch {
        var ticks = 0
        while (isActive) {
          try {
            ticks++
            withContext(Dispatchers.IO) { engine.pollNetwork() }
            _state.update { it.copy(networkNote = engine.networkDiagnostics()) }
            syncFromEngine()
            if (_state.value.gallery.open) galleryController.refreshGallery()
            if (ticks % CACHE_USAGE_EVERY_TICKS == 1) persistence.refreshCacheUsage()
            if (previewController.pollTick()) return@launch
          } catch (e: CancellationException) {
            throw e
          } catch (e: Throwable) {
            log("轮询异常：" + (e.message ?: e.javaClass.simpleName))
            _state.update { it.copy(errorText = "轮询异常：" + (e.message ?: e.javaClass.simpleName)) }
          }
          delay(1000L)
        }
      }
  }

  override fun onCleared() {
    progressWriter.shutdown()
    runCatching { connectivity?.unregisterNetworkCallback(callback) }
    networkJob?.cancel()
    pollJob?.cancel()
    watchdog?.cancel()
    settingsJob?.cancel()
    previewController.close()
    galleryController.close()
    persistence.close()
    val e = engine
    // SessionManager.stop() 阻塞在 native 销毁：绝不能放主线程
    Thread({ runCatching { e.shutdown() } }, "bt-engine-shutdown").also { it.isDaemon = true }.start()
    super.onCleared()
  }

  private fun nowSeconds(): Double = System.currentTimeMillis() / 1000.0

  private companion object {
    const val CACHE_USAGE_EVERY_TICKS = 5
  }
}
