package com.bitseed.magnetviewer.ui.magnet

import android.content.Context
import com.bitseed.magnetviewer.core.model.ParseResult
import com.bitseed.magnetviewer.core.model.TorrentFile
import com.bitseed.magnetviewer.core.model.humanSize
import com.bitseed.magnetviewer.data.MagnetStorage
import com.bitseed.magnetviewer.data.PREVIEW_SUBDIR
import com.bitseed.magnetviewer.data.QuotaResult
import com.bitseed.magnetviewer.data.ResumeStore
import com.bitseed.magnetviewer.data.TaskRecord
import com.bitseed.magnetviewer.data.cacheUsage
import com.bitseed.magnetviewer.data.enforcePreviewLimit
import com.bitseed.magnetviewer.data.loadTasks
import com.bitseed.magnetviewer.data.purgePreviewDirs
import com.bitseed.magnetviewer.data.removeTask as removeTaskRecord
import com.bitseed.magnetviewer.data.saveTasksQuietly
import com.bitseed.magnetviewer.data.taskFromResult
import com.bitseed.magnetviewer.data.upsertTask
import com.bitseed.magnetviewer.engine.BtEngine
import com.bitseed.magnetviewer.engine.RestoreReport
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 任务清单持久化、启动恢复与缓存配额子控制器（从 `MagnetViewModel` 拆出，单一职责）：
 * - 持有内存清单镜像 [tasks]（`@Volatile` copy-on-write Map）与串行合并写协程（`Channel.CONFLATED`）；
 * - 负责启动磁盘恢复（清单先上屏 + 引擎按 fastresume 重建）与 `restoreDone` 配额安全门（B-01）；
 * - 负责缓存目录配额执行、立即清理缓存与目录字节统计。
 */
internal class TaskPersistenceController(
  private val appContext: Context,
  private val scope: CoroutineScope,
  private val engine: BtEngine,
  private val state: MutableStateFlow<MagnetUiState>,
  private val currentInfoHashProvider: () -> String,
  private val onSetCurrentFocus: (infoHash: String, files: List<TorrentFile>, source: String?) -> Unit,
  private val sourceFor: (infoHash: String) -> String,
  private val onSyncAfterRestore: suspend () -> Unit,
  private val log: (String) -> Unit,
) {

  /** 内存清单（`.tasks.json` 的镜像；每次变更后异步落盘）。 */
  @Volatile var tasks: Map<String, TaskRecord> = emptyMap()
    private set

  /** 缓存根 `<filesDir>/magnet/cache`（首次 IO 时惰性解析）。 */
  @Volatile private var cacheRoot: File? = null

  /** 启动恢复完成守卫（B-01）：未完成前任何自动配额均不执行删除，防误删活跃任务数据。 */
  @Volatile private var restoreDone: Boolean = false

  /** 落盘请求合并队列：单写者串行消费，永远只写最新快照。 */
  private val persistRequests = Channel<Pair<Map<String, TaskRecord>, String>>(Channel.CONFLATED)
  private var persistWorker: Job? = null

  fun start() {
    startPersistWorker()
    restoreFromDisk()
  }

  fun get(infoHash: String): TaskRecord? = tasks[infoHash]

  fun protectedSources(): Set<String> =
    tasks.values.map { it.source }.filter { it.isNotBlank() }.toSet()

  fun replaceAll(next: Map<String, TaskRecord>, reason: String) {
    tasks = next
    persistTasks(reason)
  }

  fun updateRecord(infoHash: String, reason: String, transform: (TaskRecord) -> TaskRecord) {
    val cur = tasks[infoHash] ?: return
    tasks = tasks + (infoHash to transform(cur))
    persistTasks(reason)
  }

  fun removeRecord(infoHash: String, reason: String) {
    tasks = removeTaskRecord(tasks, infoHash)
    persistTasks(reason)
  }

  /** 缓存根（惰性解析；不可用时返回 null 并记日志）。 */
  fun cacheRootOrNull(): File? {
    cacheRoot?.let { return it }
    val r = runCatching { MagnetStorage.cacheRoot(appContext) }.getOrNull()
    if (r == null) log("缓存根不可用：持久化被跳过") else cacheRoot = r
    return r
  }

  /** 异步落盘任务清单（只告警不阻断主流程）。 */
  fun persistTasks(reason: String) {
    persistRequests.trySend(tasks to reason)
  }

  /** 用引擎当前解析结果构造/更新任务记录并落盘（预览开始 / 画廊切图等触发点）。 */
  fun persistCurrentTask(reason: String, newState: String, error: String = "") {
    val result = engine.result()
    if (result == null) {
      log("清单落盘跳过（$reason）：当前没有解析结果")
      return
    }
    val ih = result.infoHash.ifEmpty { engine.infoHash() }
    if (ih.isEmpty()) {
      log("清单落盘跳过（$reason）：info_hash 为空")
      return
    }
    val dir = engine.previewRoot()
    val fresh =
      try {
        taskFromResult(
          result = result,
          source = sourceFor(ih),
          savePath = dir?.path ?: "",
          state = newState,
          download = true,
          error = error,
          createdAt = nowSeconds(),
        )
      } catch (e: Throwable) {
        log("清单记录构造失败（$reason）：" + (e.message ?: e.javaClass.simpleName))
        return
      }
    val prev = tasks[ih]
    val merged =
      if (prev == null) {
        fresh
      } else {
        fresh.copy(
          createdAt = prev.createdAt ?: fresh.createdAt,
          finishedAt = prev.finishedAt ?: fresh.finishedAt,
          priority = prev.priority,
          retries = prev.retries,
          selected = if (prev.selected.isNotEmpty()) prev.selected else fresh.selected,
        )
      }
    tasks = upsertTask(tasks, merged)
    onSetCurrentFocus(ih, result.files, null)
    state.update { it.copy(taskState = merged.state, persistedTaskCount = tasks.size) }
    persistTasks(reason)
  }

  /** 用解析结果写入/更新指定任务的记录（保留既有创建时间、优先级、重试计数与勾选文件）。 */
  fun upsertRecordFromResult(
    infoHash: String,
    result: ParseResult,
    newState: String,
    error: String = "",
    download: Boolean = true,
  ) {
    val savePath = engine.taskSaveDir(infoHash)?.path ?: tasks[infoHash]?.savePath ?: ""
    val prev = tasks[infoHash]
    val fresh =
      try {
        taskFromResult(
          result = result,
          source = sourceFor(infoHash),
          savePath = savePath,
          state = newState,
          download = download,
          error = error,
          createdAt = prev?.createdAt ?: nowSeconds(),
        )
      } catch (e: Throwable) {
        log("清单记录构造失败（${infoHash.take(12)}…）：" + (e.message ?: e.javaClass.simpleName))
        return
      }
    val merged =
      if (prev == null) {
        fresh
      } else {
        fresh.copy(
          priority = prev.priority,
          retries = prev.retries,
          finishedAt = prev.finishedAt,
          selected = if (prev.selected.isNotEmpty()) prev.selected else fresh.selected,
        )
      }
    tasks = upsertTask(tasks, merged)
    if (infoHash == currentInfoHashProvider()) {
      state.update { it.copy(taskState = merged.state, persistedTaskCount = tasks.size) }
    }
    persistTasks("元数据就绪")
  }

  /** 只改当前任务的状态并落盘（预览暂停/继续/停止等）。 */
  fun markState(newState: String, reason: String, error: String = "") {
    val ih = currentInfoHashProvider()
    val cur = tasks[ih]
    if (cur == null) {
      log("状态更新跳过（$reason）：清单里没有 ${ih.take(12)}…")
      return
    }
    tasks = tasks + (ih to cur.copy(state = newState, error = error))
    state.update { it.copy(taskState = newState) }
    log("任务状态更新（$reason）：${ih.take(12)}… → $newState")
    persistTasks(reason)
  }

  /** 改指定任务记录的状态并落盘（逐任务版）。 */
  fun markStateFor(infoHash: String, newState: String?, reason: String, error: String = "") {
    val cur = tasks[infoHash] ?: return
    if (newState == null) {
      if (error.isNotEmpty()) {
        tasks = tasks + (infoHash to cur.copy(error = error))
        state.update { it.copy(errorText = error) }
        persistTasks(reason)
      }
      return
    }
    tasks = tasks + (infoHash to cur.copy(state = newState, error = error))
    if (infoHash == currentInfoHashProvider()) state.update { it.copy(taskState = newState) }
    log("任务状态更新（$reason）：${infoHash.take(12)}… → $newState")
    persistTasks(reason)
  }

  /** 请求引擎写 fastresume（异步、失败只告警）。 */
  fun requestResume(reason: String) {
    scope.launch {
      withContext(Dispatchers.IO) { runCatching { engine.requestResumeData(reason) } }
    }
  }

  /** App 进入后台/被停止（Activity `onStop`）：清单与 fastresume 各落一次盘。 */
  fun onAppStop() {
    log("App onStop：落盘任务清单（${tasks.size} 个任务）+ 请求 fastresume")
    persistTasks("App onStop")
    requestResume("App onStop")
  }

  /** 缓存配额执行：超限时按 LRU 清理 `.preview` 下非保护目录（全量磁盘扫描与配额均在 IO 线程，守 B-01）。 */
  fun enforceCacheLimit(reason: String, fromRestore: Boolean = false) {
    if (!fromRestore && !restoreDone) {
      log("启动恢复未完成，跳过配额删除（$reason）")
      state.update { it.copy(cacheNote = "启动恢复未完成，跳过配额删除（$reason）") }
      return
    }
    scope.launch {
      val limit = state.value.settings.cacheLimitMb
      val outcome =
        withContext(Dispatchers.IO) {
          val root = cacheRootOrNull() ?: return@withContext null
          val res =
            runCatching {
              enforcePreviewLimit(
                File(root, PREVIEW_SUBDIR),
                limit,
                keepProvider = { engine.activeTaskDirs() },
                warn = { w -> log("配额：$w") },
                pendingRestore = !restoreDone,
              )
            }.getOrElse { e ->
              log("配额执行异常（已忽略）：" + (e.message ?: e.javaClass.simpleName))
              QuotaResult()
            }
          val usage = runCatching { usageText(root) }.getOrDefault("")
          res to usage
        } ?: return@launch
      val (res, usage) = outcome
      log("缓存配额（$reason）：${res.summary()}")
      state.update {
        it.copy(
          cacheNote = "配额（$reason）：${res.summary()}",
          cacheUsageText = usage,
        )
      }
    }
  }

  /** 设置页「立即清理缓存」：清理 `.preview` 下全部非保护目录（全量 IO 放后台线程）。 */
  fun clearCacheNow() {
    scope.launch {
      val outcome =
        withContext(Dispatchers.IO) {
          val root = cacheRootOrNull() ?: return@withContext null
          val res =
            runCatching {
              purgePreviewDirs(
                File(root, PREVIEW_SUBDIR),
                keepProvider = { engine.activeTaskDirs() },
                warn = { w -> log("清理缓存：$w") },
                pendingRestore = !restoreDone,
              )
            }.getOrElse { e ->
              log("清理缓存异常：" + (e.message ?: e.javaClass.simpleName))
              QuotaResult()
            }
          val usage = runCatching { usageText(root) }.getOrDefault("")
          res to usage
        }
      if (outcome == null) {
        state.update { it.copy(cacheNote = "清理失败：缓存根不可用") }
        return@launch
      }
      val (res, usage) = outcome
      log("立即清理缓存：${res.summary()}")
      state.update {
        it.copy(cacheNote = "立即清理：${res.summary()}", cacheUsageText = usage)
      }
      persistTasks("清理缓存")
    }
  }

  fun refreshCacheUsage(root: File? = null) {
    scope.launch {
      val text =
        withContext(Dispatchers.IO) {
          val r = root ?: cacheRootOrNull() ?: return@withContext null
          runCatching { usageText(r) }.getOrDefault("")
        } ?: return@launch
      state.update { it.copy(cacheUsageText = text) }
    }
  }

  fun close() {
    persistWorker?.cancel()
    persistWorker = null
    persistRequests.close()
  }

  private fun startPersistWorker() {
    persistWorker?.cancel()
    persistWorker =
      scope.launch {
        for ((snapshot, reason) in persistRequests) {
          try {
            writeSnapshot(snapshot, reason)
          } catch (e: CancellationException) {
            throw e
          } catch (e: Throwable) {
            log("落盘协程异常（$reason，已忽略）：" + (e.message ?: e.javaClass.simpleName))
          }
        }
      }
  }

  private suspend fun writeSnapshot(snapshot: Map<String, TaskRecord>, reason: String) {
    val f =
      withContext(Dispatchers.IO) {
        val root = cacheRootOrNull() ?: return@withContext null
        saveTasksQuietly(root, snapshot) { w -> log("持久化告警（$reason）：$w") }
      }
    if (f == null) {
      log("任务清单落盘失败（$reason，已忽略，不影响任务）")
      state.update { it.copy(persistNote = "清单落盘失败（$reason，已忽略）") }
      return
    }
    val bytes = withContext(Dispatchers.IO) { f.length() }
    log("任务清单已落盘（$reason）：${snapshot.size} 个任务 → ${f.path}（$bytes 字节）")
    state.update {
      it.copy(persistNote = "清单已落盘（$reason）：${snapshot.size} 个任务 / $bytes 字节", persistedTaskCount = snapshot.size)
    }
  }

  private fun restoreFromDisk() {
    scope.launch {
      val root = withContext(Dispatchers.IO) { cacheRootOrNull() }
      if (root == null) {
        restoreDone = true
        state.update { it.copy(restoreNote = "启动恢复跳过：缓存根不可用", startupInfoOnly = false) }
        return@launch
      }
      val loaded = withContext(Dispatchers.IO) { loadTasks(root) { w -> log("清单读取告警：$w") } }
      tasks = loaded
      val present = withContext(Dispatchers.IO) { ResumeStore.presentKeys(root, loaded.keys) }
      log("启动：读 .tasks.json → ${loaded.size} 个任务（${root.path}）；fastresume 命中 ${present.size}/${loaded.size}")
      if (loaded.isEmpty()) {
        restoreDone = true
        state.update {
          it.copy(
            persistedTaskCount = 0,
            restoreNote = "启动：磁盘上没有任务清单（首次启动）",
            startupInfoOnly = true,
          )
        }
        return@launch
      }
      val first = loaded.values.first()
      showRecordOnScreen(first)
      state.update {
        it.copy(
          persistedTaskCount = loaded.size,
          restoreNote = "启动：读到 ${loaded.size} 个任务，fastresume 命中 ${present.size}（清单来自磁盘）",
          startupInfoOnly = true,
        )
      }
      val report =
        withContext(Dispatchers.IO) {
          runCatching { engine.restoreTasks(root, loaded.values.toList()) }
            .getOrElse { e ->
              log("引擎恢复异常（清单仍在屏上）：" + (e.message ?: e.javaClass.simpleName))
              null
            }
        }
      if (report == null) {
        restoreDone = false
        state.update {
          it.copy(
            restoreNote = it.restoreNote + " · 引擎恢复未完成（已跳过配额删除，详见日志）",
            startupInfoOnly = false,
          )
        }
        return@launch
      }
      restoreDone = true
      log("启动恢复结果：" + report.summary())
      var next = tasks
      for (t in report.tasks) {
        val cur = next[t.infoHash] ?: continue
        next = next + (t.infoHash to cur.copy(state = t.state, error = t.error.ifEmpty { cur.error }))
      }
      tasks = next
      val curIh = currentInfoHashProvider()
      val shown = report.tasks.firstOrNull { it.infoHash == curIh } ?: report.tasks.firstOrNull()
      val engResult = engine.result()
      val engIh = engine.infoHash()
      if (engResult != null && engIh == curIh) {
        onSetCurrentFocus(curIh, engResult.files, null)
        val mapped = engResult.viewFiles.map { f -> MagnetFileItem(f.index, f.name, f.path, humanSize(f.size), f.isVideo, f.isImage) }
        val sel = FileSelectionLogic.initialSelection(tasks[curIh]?.selected.orEmpty(), mapped)
        state.update { st ->
          st.copy(
            errorText = null,
            torrentName = engResult.name,
            totalSizeText = humanSize(engResult.totalSize),
            files = mapped,
            selectedFilePaths = sel,
          )
        }
      }
      state.update {
        it.copy(
          busy = false,
          restoreNote = compactRestoreNote(report),
          startupInfoOnly = true,
          taskState = shown?.state ?: it.taskState,
          persistedTaskCount = tasks.size,
        )
      }
      if (shown != null && shown.error.isNotEmpty()) state.update { it.copy(errorText = shown.error) }
      persistTasks("启动恢复")
      try {
        onSyncAfterRestore()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Throwable) {
        log("启动恢复后任务列表同步异常（已忽略）：" + (e.message ?: e.javaClass.simpleName))
      }
      refreshCacheUsage(root)
      enforceCacheLimit("启动恢复", fromRestore = true)
    }
  }

  private fun showRecordOnScreen(record: TaskRecord) {
    val viewFiles = record.viewFiles
    val mapped = viewFiles.map { f -> MagnetFileItem(f.index, f.name, f.path, humanSize(f.size), f.isVideo, f.isImage) }
    val initialSel = FileSelectionLogic.initialSelection(record.selected, mapped)
    onSetCurrentFocus(record.infoHash, record.files, record.source.takeIf { it.isNotEmpty() })
    state.update { st ->
      st.copy(
        busy = false,
        errorText = record.error.ifEmpty { null },
        statusText = "清单来自磁盘（重启后无需重新粘贴磁力链）",
        torrentName = record.name,
        infoHash = record.infoHash,
        totalSizeText = humanSize(record.totalSize),
        taskState = record.state,
        files = mapped,
        selectedFilePaths = initialSel,
      )
    }
    log(
      "启动恢复：清单已上屏（磁盘）name=${record.name} 文件数=${viewFiles.size} " +
        "总大小=${record.totalSize} state=${record.state} ih=${record.infoHash.take(12)}…",
    )
  }

  private fun compactRestoreNote(report: RestoreReport): String =
    "启动恢复：${report.restored}/${report.total} 个任务（resume 命中 ${report.resumeHits}，" +
      "暂停 ${report.paused}，续传 ${report.downloading}）"

  private fun usageText(root: File): String = cacheUsage(root).text()

  private fun nowSeconds(): Double = System.currentTimeMillis() / 1000.0
}
