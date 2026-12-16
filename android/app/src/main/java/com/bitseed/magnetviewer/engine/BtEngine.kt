package com.bitseed.magnetviewer.engine

import com.bitseed.magnetviewer.data.DhtNodeStore
import org.libtorrent4j.alerts.*
import com.bitseed.magnetviewer.core.PREVIEW_CACHE_CONVERT
import com.bitseed.magnetviewer.core.PREVIEW_CACHE_HOLD
import com.bitseed.magnetviewer.core.model.ParseResult
import com.bitseed.magnetviewer.core.model.PieceMap
import com.bitseed.magnetviewer.core.model.TorrentFile
import com.bitseed.magnetviewer.core.model.findMatchingSubtitles
import com.bitseed.magnetviewer.core.model.safeRelPath
import com.bitseed.magnetviewer.core.normalizePreviewCacheMode
import com.bitseed.magnetviewer.core.states.METADATA_TIMEOUT_SECONDS
import com.bitseed.magnetviewer.data.Subscription
import com.bitseed.magnetviewer.data.subscribedTrackers
import org.libtorrent4j.swig.address
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.ip_filter
import org.libtorrent4j.swig.peer_info
import com.bitseed.magnetviewer.core.states.trackersFor
import com.bitseed.magnetviewer.core.states.STATE_COMPLETED
import com.bitseed.magnetviewer.data.AppLog
import com.bitseed.magnetviewer.data.cleanupEmptySourceDir
import com.bitseed.magnetviewer.data.sweepTmpFiles
import com.bitseed.magnetviewer.core.states.STATE_DELETED
import com.bitseed.magnetviewer.core.states.STATE_DOWNLOADING
import com.bitseed.magnetviewer.core.states.STATE_FAILED
import com.bitseed.magnetviewer.core.states.STATE_META_FETCH
import com.bitseed.magnetviewer.core.states.STATE_STOPPED
import com.bitseed.magnetviewer.core.states.STATE_PAUSED
import com.bitseed.magnetviewer.core.states.STATE_QUEUED
import com.bitseed.magnetviewer.core.states.STATE_READY
import com.bitseed.magnetviewer.core.states.STATE_VALIDATE
import com.bitseed.magnetviewer.data.RestorePlan
import com.bitseed.magnetviewer.data.RestoreSource
import com.bitseed.magnetviewer.data.RemoveOutcome
import com.bitseed.magnetviewer.data.ResumeStore
import com.bitseed.magnetviewer.data.TaskRecord
import com.bitseed.magnetviewer.data.applyRemoveTask
import com.bitseed.magnetviewer.data.clampTaskPriority
import com.bitseed.magnetviewer.data.downloadedBytes
import com.bitseed.magnetviewer.data.isResumeKey
import com.bitseed.magnetviewer.data.isValidTaskPriority
import com.bitseed.magnetviewer.data.isWithin
import com.bitseed.magnetviewer.data.ltPriority
import com.bitseed.magnetviewer.data.planPromote
import com.bitseed.magnetviewer.data.planRemoveTask
import com.bitseed.magnetviewer.data.planRestore
import com.bitseed.magnetviewer.data.previewDirFor
import com.bitseed.magnetviewer.data.priorityQueueOrder
import com.bitseed.magnetviewer.data.MetaCache
import com.bitseed.magnetviewer.data.promoteDirFor
import com.bitseed.magnetviewer.data.stateAfterRestore
import com.bitseed.magnetviewer.stream.PieceSource
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AlertListener
import org.libtorrent4j.ErrorCode
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.alerts.AddTorrentAlert
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.MetadataFailedAlert
import org.libtorrent4j.alerts.MetadataReceivedAlert
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.alerts.SaveResumeDataFailedAlert
import org.libtorrent4j.alerts.StorageMovedAlert
import org.libtorrent4j.alerts.StorageMovedFailedAlert
import org.libtorrent4j.alerts.TorrentErrorAlert

/**
 * 启动恢复的单个任务结果（宿主据此把内存清单校正到真实状态）。
 */
data class RestoredTask(
  val infoHash: String,
  val name: String,
  val state: String,
  /** 是否命中 fastresume（续传数据可用）。 */
  val resumeUsed: Boolean = false,
  /** 磁盘上是否有 fastresume 文件。 */
  val resumePresent: Boolean = false,
  /** fastresume 存在但解不开（损坏，已静默全新加入）。 */
  val resumeBroken: Boolean = false,
  val files: Int = 0,
  val totalSize: Long = 0L,
  val error: String = "",
  val note: String = "",
)

/**
 * 一次启动恢复的总账（**恢复路径要能在日志里看清**：读了多少、命中多少、暂停/续传各几个）。
 */
data class RestoreReport(
  val total: Int = 0,
  val restored: Int = 0,
  val failed: Int = 0,
  val resumeHits: Int = 0,
  val resumeMissing: Int = 0,
  val resumeBroken: Int = 0,
  val paused: Int = 0,
  val downloading: Int = 0,
  val waitingMetadata: Int = 0,
  val tasks: List<RestoredTask> = emptyList(),
  val errorText: String = "",
) {
  /** 一句话总结（写日志 + 上 UI 都用它）。 */
  fun summary(): String =
    "恢复 $total 个任务：成功 $restored / 失败 $failed；resume 命中 $resumeHits，" +
      "缺失 $resumeMissing，损坏 $resumeBroken；暂停 $paused，续传 $downloading，待元数据 $waitingMetadata"
}

/**
 * 一次轮询的状态快照（宿主只碰普通类型）。句柄/会话失效时由宿主停止轮询并显示 [error]。
 */
data class PollStatus(
  val downloadRateKbps: Int = 0,
  val line: String = "",
  /** 当前 peer 数（开播门控超时时用它区分「源较慢」与「可能无做种」，见 previewGateTimeoutNote）。 */
  val peers: Int = 0,
  /** 句柄已失效（isValid=false）：必须停止轮询。 */
  val handleInvalid: Boolean = false,
  /** 会话已停止：必须停止轮询。 */
  val sessionStopped: Boolean = false,
  val error: String? = null,
)

/**
 * 一个任务的**快照**（引擎 → UI；全是普通类型，句柄不出本包）。
 *
 * 与桌面 `core/taskops.py: tasks()` 的字段对齐（`info_hash/name/state/total_size/progress/
 * down_rate/priority/save_path/error/selected_files/seed/download`），另加本 demo 需要的
 * [files]（清单条数）与 [hasMetadata]。
 */
data class TaskSnapshot(
  val infoHash: String,
  val name: String,
  val state: String,
  val totalSize: Long,
  /** **已下载字节**（`handle.fileProgress()` 求和 = 显示口径；与磁盘占用是两回事）。 */
  val downloadedBytes: Long = 0L,
  val rateKbps: Int = 0,
  val peers: Int = 0,
  val priority: Int = 0,
  /** 是否下载型任务（转正后/续传任务为 true；只解析看清单的为 false）。 */
  val download: Boolean = false,
  val savePath: String = "",
  val error: String = "",
  val files: Int = 0,
  val selected: List<String> = emptyList(),
  val hasMetadata: Boolean = false,
  val seed: Boolean = false,
  /** **选中文件字节**（百分比的分子/分母口径；见 [selectedBytes]）。0 = 没有选中文件。 */
  val selectedBytes: Long = 0L,
) {
  /**
   * 进度 0..1 = **已下载 / 选中字节**（不是 / 总大小）。
   *
   * 没有选中文件（仅解析任务 / 优先级全 0）时分母不成立 → 0.0，配合 [progressKnown]
   * 让 UI 不显示百分比 —— 修掉 QA C-02 的「已下载 0 B（100%）」。
   */
  val progress: Double
    get() = progressOf(downloadedBytes, selectedBytes) ?: 0.0

  /** 百分比是否可知（选中字节 > 0）。false 时 UI 应显示「未选择文件」而不是 0%/100%。 */
  val progressKnown: Boolean
    get() = selectedBytes > 0L
}

/**
 * 引擎里的一个任务（**所有 libtorrent4j 对象都关在本包内**）。
 *
 * 句柄纪律与焦点任务的 `currentHandle` 一致：只放 [reacquireHandle] / `addTorrent` 拿到的
 * **自有副本**，每次调用前先 `isValid()`。
 */
internal class EngineTask(
  val infoHash: String,
  /** 创建序（列表顺序 / 优先级稳定排序都用它）。 */
  val order: Int,
  var source: String = "",
  var saveDir: File? = null,
  var state: String = STATE_QUEUED,
  var priority: Int = 0,
  /** 是否下载型任务（转正 / 续传 / 预览开始过）。 */
  var download: Boolean = false,
  var selected: List<String> = emptyList(),
  var error: String = "",
) {
  @Volatile var handle: TorrentHandle? = null
  @Volatile var result: ParseResult? = null

  /** 元数据获取起表（毫秒；0 = 不在等待元数据）。每任务独立计时 → 多任务各自超时。 */
  @Volatile var metaStartedMs: Long = 0L

  fun selectPreview(path: String) {
    // 正式下载临时预览其他文件时，保留原选集（含空列表表示全选）。
    if (!download || saveDir?.parentFile?.name == ".preview") selected = listOf(path)
    download = true
    state = STATE_DOWNLOADING
    error = ""
  }

  fun restartMetadata(now: Long): Boolean {
    if (result != null || state == STATE_PAUSED || state == STATE_STOPPED) return false
    state = STATE_META_FETCH
    error = ""
    metaStartedMs = now
    return true
  }
  val name: String get() = result?.name ?: infoHash
  val totalSize: Long get() = result?.totalSize ?: 0L
}

/**
 * 一个 info_hash 的会话持有者：磁力链解析（DHT 拿元数据，**不下载本体**）+
 * 单文件预览调度 + 流服务的分块可用性来源。
 *
 * 约束：**所有 libtorrent4j 调用都在本包内**，UI/Compose 只碰 [BtEngine] 的
 * 普通类型（String/Long/Boolean/ParseResult）。
 *
 * **句柄纪律（本文件的核心不变量）**：
 * 1. 任何 `TorrentHandle.xxx()` 之前先 `isValid()`——`status()` 等 swig 调用对失效句柄
 *    会原生 SIGSEGV，`try/catch` 接不住（见 [HandleAccess]）。句柄类的调用统一走
 *    [TorrentHandleOps]（它在每次调用前再守一道）。
 * 2. **绝不缓存告警里拿到的句柄**：`TorrentAlert.handle()` 返回的是 `swigCMemOwn=false`
 *    的**非持有视图**（指针指向告警对象内部的 `torrent_handle` 成员）；告警一旦被释放
 *    （GC/delete），这个句柄就是悬垂指针，下次 `status()` 直接崩。
 *    正确做法：在告警回调内读信息，然后按 info_hash 从会话**重新取一个自有副本**
 *    （`SessionManager.find` → `find_torrent`，swig 侧 `new torrent_handle(ptr, true)`）。
 * 3. 引擎把「我在干什么」发布到 [EngineHub]（前台服务据此驻留/更新通知/持唤醒锁），
 *    并实现 [EngineControl] 接收服务侧的通知动作（暂停/继续/停止/超时）。
 */
class BtEngine(private val listener: Listener) : EngineControl {

  /** 引擎 → 宿主（ViewModel）的事件回调；回调可能来自 libtorrent 告警线程。 */
  interface Listener {
    fun onStorageMove(infoHash: String, success: Boolean) {}

    /**
     * 元数据就绪：清单已解析（「只解析」任务会按 upload_mode + 暂停收回，不下载本体）。
     *
     * [focused] = 这条任务是否是当前焦点任务（多任务：宿主据此决定要不要更新中间的清单区）。
     * 默认 true 保持旧调用点语义不变。
     */
    /**
     * [download] = 该任务此刻是不是**下载型**（引擎真值：仅解析任务为 false，重启只恢复
     * 清单不续传本体）。宿主写记录时要用它，别用「全选」的显示默认值 —— 那是 J-01 的
     * 残留来源（记录说 download=true，引擎其实是 false）。
     */
    fun onMetadataReady(infoHash: String, result: ParseResult, focused: Boolean = true, download: Boolean = true)

    /**
     * 元数据阶段失败（含 add 失败 / DHT 失败 / 超时）。
     *
     * [infoHash] = 出错的任务（多任务：不能把「某个任务的超时」记到当前焦点头上；
     * 空串 = 无归属，宿主按焦点处理）。
     */
    fun onMetadataError(message: String, infoHash: String = "")

    /** 一般性状态文本（中文，UI 直接显示）。 */
    fun onStatus(message: String)

    /**
     * 任务状态变化（**清单落盘的触发点之一**，桌面「状态切换即写 .tasks.json」的落点）。
     *
     * 默认空实现：只有关心持久化的宿主（ViewModel）需要覆写。
     */
    fun onTaskStateChanged(infoHash: String, state: String) {}
  }

  @Volatile private var ipv4 = 0
  @Volatile private var ipv6 = 0
  @Volatile private var failedAt = 0L
  @Volatile private var dhtCount = 0
  @Volatile private var replies = 0
  @Volatile private var errors = 0
  @Volatile private var trackerError = ""
  @Volatile private var peers = 0
  private var fallback = false
  private var nextStats = 0L
  private var nextSnapshot = 0L
  private var lastSummary = ""
  private var warmed = false
  private var closing = false

  @Volatile private var subscription = Subscription()
  @Volatile private var transportMode = "auto"
  @Volatile private var breakdown = "等待采样"
  @Volatile private var blocked = 0
  @Volatile private var antiLeech = true
  private val filter = AntiLeechFilter()
  private var filterDirty = false
  private var lastSample: Long? = null

  internal fun subscriptionFresh() = subscription.fresh(System.currentTimeMillis())

  private fun merged(existing: Collection<String>?, enabled: Boolean) =
    subscribedTrackers(existing, enabled, subscription.urls)

  @Synchronized
  internal fun setSubscription(value: Subscription, enabled: Boolean = lastExtraTrackers) {
    if (value.updated >= subscription.updated) subscription = value
    applyExtraTrackers(enabled)
  }

  @Synchronized
  fun applyAntiLeech(enabled: Boolean) {
    antiLeech = enabled
    if (!enabled) {
      filter.clear()
      filterDirty = true
      if (isRunning()) installFilter()
    }
  }

  private fun installFilter() {
    runCatching {
      val rules = ip_filter()
      var count = 0
      for (ip in filter.ips) {
        val ec = error_code()
        val addr = address.from_string(ip, ec)
        if (ec.value() != 0) continue
        rules.add_rule(addr, addr, 1L)
        count++
      }
      manager.swig().set_ip_filter(rules)
      blocked = count
      filterDirty = false
    }.onFailure { log("应用 IP 过滤失败：" + it.message) }
  }

  private fun samplePeers(now: Long) {
    if (lastSample?.let { now - it < 10_000_000_000L } == true) return
    lastSample = now
    val handles = synchronized(taskLock) {
      taskMap.values.filter { it.state == STATE_DOWNLOADING || (it.handle === currentHandle && previewFile != null) }.mapNotNull { it.handle }
    }
    val mask = peer_info.utp_socket.to_int()
    val samples = handles.flatMap { h ->
      runCatching {
        h.peerInfo().map { PeerSample(peerAddress(it.ip()), it.client(), it.downSpeed(), it.flags() and mask != 0) }
      }.getOrDefault(emptyList())
    }
    breakdown = peerSummary(samples)
    if (antiLeech && filter.update(samples)) filterDirty = true
    if (filterDirty) installFilter()
  }

  fun networkDiagnostics(): String {
    val protocol = if (transportMode == "tcp_only") "纯TCP" else "TCP+uTP"
    val cache = subscription
    val time = if (cache.updated > 0) java.text.DateFormat.getDateTimeInstance(
      java.text.DateFormat.SHORT, java.text.DateFormat.SHORT
    ).format(java.util.Date(cache.updated)) else "未更新"
    val count = cache.urls.size
    val bans = if (antiLeech) "$blocked 个 IP" else "已关闭"
    val dht = if (sessionProxy(lastProxy).forceProxy) "代理关闭发现" else dhtCount.toString()
    return "监听 IPv4 ${ipv4.takeIf { it > 0 } ?: "-"} / IPv6 ${ipv6.takeIf { it > 0 } ?: "-"} · DHT $dht · Tracker 成功 $replies 失败 $errors $trackerError · Peer $peers\n协议 $protocol · 订阅 Tracker $count 条（$time）\nPeer 细分 $breakdown · 反吸血 $bans"
  }

  // 在 IO 轮询线程执行，不在 JNI 告警回调中重入会话或写文件。
  @Synchronized
  fun pollNetwork() {
    if (closing || !started || !isRunning()) return
    val now = System.nanoTime()
    try {
      runCatching { samplePeers(now) }.onFailure { log("Peer 采样失败：" + it.message) }
      if (!fallback && ipv4 == 0 && failedAt != 0L && now - failedAt > 1_500_000_000L) {
        fallback = true
        manager.applySettings(SettingsPack().apply { listenInterfaces("0.0.0.0:0") })
        log("监听失败，回退 IPv4 随机端口")
      }
      val direct = !sessionProxy(lastProxy).forceProxy
      val root = cacheRoot
      val session = SessionHandle(manager.swig())
      if (direct && !warmed && root != null) {
        warmed = true
        val nodes = DhtNodeStore(root).load()
        nodes.forEach { (ip, port) -> session.addDhtNode(org.libtorrent4j.Pair(ip, port)) }
        log("DHT 预热 ${nodes.size} 个节点")
      }
      if (now >= nextStats) {
        nextStats = now + 15_000_000_000L
        if (direct) session.postDhtStats()
        val summary = networkDiagnostics()
        if (summary != lastSummary) log(summary)
        lastSummary = summary
      }
      if (direct && root != null && now >= nextSnapshot) {
        nextSnapshot = now + 120_000_000_000L
        // session_state 只取 DHT，保持原生快照存活直到所有端点都已复制。
        val snapshot = manager.swig().session_state(SessionHandle.SAVE_DHT_STATE)
        val state = snapshot.getDht_state()
        val entries = listOf(state.getNodes(), state.getNodes6()).flatMap { endpoints ->
          (0 until minOf(64, endpoints.size)).map { index ->
            val endpoint = org.libtorrent4j.UdpEndpoint(endpoints[index])
            "${endpoint.address()}:${endpoint.port()}"
          }
        }
        java.lang.ref.Reference.reachabilityFence(snapshot)
        DhtNodeStore(root).save(entries)
      }
    } catch (e: Exception) {
      log("网络诊断失败：${e.javaClass.simpleName}")
    }
  }

  @Synchronized
  fun onNetworkChanged() {
    if (closing || !started || !isRunning()) return
    val direct = !sessionProxy(lastProxy).forceProxy
    val tasks = synchronized(taskLock) {
      taskMap.values.filter { it.state == STATE_META_FETCH || it.state == STATE_DOWNLOADING }
    }
    runCatching { SessionHandle(manager.swig()).reopenNetworkSockets() }
      .onFailure { log("网络切换后重开套接字失败") }
    var count = 0
    for (t in tasks) {
      val h = t.handle ?: continue
      if (!isHandleUsable(h)) continue
      runCatching {
        h.forceReannounce()
        if (direct) h.forceDHTAnnounce()
        count++
      }.onFailure { log("网络切换后重新通告失败") }
    }
    log("默认网络变化，重新通告 $count 个任务，DHT=$direct")
  }

  private val manager = SessionManager()
  private val scheduler = PreviewScheduler { log -> this.log("调度：" + log) }

  @Volatile private var started = false
  @Volatile private var currentHandle: TorrentHandle? = null
  @Volatile private var currentResult: ParseResult? = null
  @Volatile private var currentInfoHash: String = ""
  @Volatile private var saveDir: File? = null
  @Volatile private var previewFile: TorrentFile? = null

  /** 缓存根（`<filesDir>/magnet/cache`）：fastresume 落盘与恢复都从这里推路径。 */
  @Volatile private var cacheRoot: File? = null

  // ---- 任务注册表（多任务：桌面 `core/registry.py` 的最小对应物）----
  /**
   * 全任务注册表：键 = v1 info_hash（与 `.tasks.json` / `.resume/<ih>.fastresume` 同一套键）。
   *
   * 为什么要有它：单任务焦点（`currentHandle` 等）只够跑一次预览，而「解析新磁力链不覆盖
   * 已有任务 / 同 hash 复用 / 逐任务暂停继续移除」必须按 info_hash 各自记账。句柄纪律不变：
   * 每个任务只存**自有副本**，任何调用前先 `isValid()`。
   */
  private val taskLock = Any()
  private val taskMap = LinkedHashMap<String, EngineTask>()

  /** 哈希别名 → 主键（混合种子自报 v2 截断哈希时用它把告警路由回正确任务）。 */
  private val taskAliases = HashMap<String, String>()

  /** 搬运告警确认前保留原目录，仅对同一任务实例接管。 */
  private data class PendingMove(val task: EngineTask, val source: File?, val target: File)
  private val pendingMoves = java.util.concurrent.ConcurrentHashMap<String, PendingMove>()

  private fun finishMove(handle: TorrentHandle?, success: Boolean): File? {
    val key = taskKeyOfAlertHandle(handle)
    val move = pendingMoves.remove(key) ?: return null
    synchronized(taskLock) {
      if (taskOf(key) !== move.task) return null
      if (success) {
        move.task.saveDir = move.target
        if (currentInfoHash == key) saveDir = move.target
      }
    }
    listener.onStorageMove(key, success)
    return move.source
  }

  // plan/11 第 4 项（taskSeq 撞号）：原为普通 var，`tempTaskKey()`（未同步）与
  // `registerTask/taskForUpdate`（taskLock 内）并发自增会撞号 ⇒ 改原子计数器。
  private val taskSeq = java.util.concurrent.atomic.AtomicInteger(0)

  // plan/11 §6.4 必修 3：元数据缓存的**落盘执行器**（单线程串行、daemon）。
  // 元数据到达回调 onMetadataReceived 整体在引擎监视器锁（@Synchronized）内，
  // 而 MetaCache.writeQuietly 是 fsync 级写盘——fsync 期间所有告警回调都得排队。
  // 现改为「锁内只做 info 段提取 + 编码（纯内存，几 KB）→ 落盘投递到本执行器」。
  // 串行保证多条元数据间的写序；写本身幂等，进程死亡丢一条可重建，daemon 随进程退。
  private val metaCacheWriter = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
    Thread(r, "meta-cache-writer").apply { isDaemon = true }
  }

  /**
   * 「恢复续传」的 info_hash 集合：这些任务的元数据到达后**不要**按解析语义暂停
   * （它们是恢复出来的下载任务，清单已从磁盘展示过，元数据一到就该继续下）。
   */
  private val continuationHashes: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

  /**
   * 「先拉元数据、拿到后暂停回去」的 info_hash 集合：恢复出来的**暂停**任务若没带元数据
   * （fastresume 没写 info-dict），会被临时放开去拉元数据；元数据到达时按本集合暂停回原状态。
   */
  private val pauseAfterMetadataHashes: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

  // ---- 热更新配置（applyProxy / applyRateLimit / applyMetadataTimeout / setPreviewCacheMode）----
  @Volatile private var lastProxy: ProxyConfig? = null
  @Volatile private var lastRateLimitKbps: Int = 0
  @Volatile private var metadataTimeoutSeconds: Int = METADATA_TIMEOUT_SECONDS

  /**
   * 端口映射开关（诊断 D-2026-09-18）：会话启动时决定 `enable_upnp`/`enable_natpmp`，
   * 运行中经 [applyPortMapping] 热更新。默认 true = 桌面 `DEFAULTS["port_mapping"]` 同款
   * （2026-10-13 性能实测裁决：关闭时连不上 NAT 后的 peer，是下载速率第一瓶颈）。
   */
  @Volatile private var lastPortMapping: Boolean = true

  /**
   * 兜底 tracker 开关（诊断 D-2026-09-18）：**加种时**决定合并 7 条还是 14 条
   * （见 [merged]），运行中经 [applyExtraTrackers] 追加到现有句柄。
   * 默认 true：与桌面及 SettingsStore 同步提升，国内宽带/移动网络下默认启用 HTTP/HTTPS 通道。
   */
  @Volatile private var lastExtraTrackers: Boolean = true

  /** 上次由 PIECE_FINISHED 事件触发调度滚窗的时刻（毫秒，节流 ≥150ms 防高频抖动）。 */
  @Volatile private var lastPieceTickMs: Long = 0L

  /** 异步滚窗执行器（独立 daemon 线程）：绝不在 libtorrent alert 线程直接回查 JNI 阻塞关键告警。 */
  private val pieceTickScheduled = java.util.concurrent.atomic.AtomicBoolean(false)
  private val pieceTickExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
    Thread(r, "preview-piece-tick").apply { isDaemon = true }
  }

  /** 预览缓存模式：`convert`（默认，桌面 config 默认值）/ `hold`；只由 setPreviewCacheMode 改。 */
  @Volatile private var cacheMode: String = PREVIEW_CACHE_CONVERT

  /** 上次 fastresume 周期脏写时刻（毫秒；C41，对齐桌面 session.py `last_resume_sweep`）。 */
  @Volatile private var lastResumeSweepMs = 0L

  // ---- 元数据阶段（解析）状态：超时判定用 ----
  @Volatile private var metaFetching = false
  @Volatile private var metaFetchStartMs = 0L
  @Volatile private var metaTimeoutFired = false

  init {
    // 前台服务通过 EngineHub 找到本引擎（进程级控制面，见 EngineActivity.kt）
    EngineHub.attach(this)
  }

  /**
   * 统一日志（tag = MagnetViewer）：下一次出问题能靠 `logcat | grep MagnetViewer` 定位。
   *
   * **走 [AppLog]**（设置页「运行日志」的真开关，修 I-02）：关闭后本引擎一行都不产出。
   */
  private fun log(message: String) = AppLog.log(message)

  private val alertListener =
    object : AlertListener {
      override fun types(): IntArray =
        intArrayOf(
          AlertType.LISTEN_SUCCEEDED.swig(),
          AlertType.LISTEN_FAILED.swig(),
          AlertType.DHT_BOOTSTRAP.swig(),
          AlertType.DHT_STATS.swig(),
          AlertType.TRACKER_REPLY.swig(),
          AlertType.TRACKER_ERROR.swig(),
          AlertType.FILE_ERROR.swig(),
          AlertType.METADATA_RECEIVED.swig(),
          AlertType.METADATA_FAILED.swig(),
          AlertType.ADD_TORRENT.swig(),
          AlertType.TORRENT_ERROR.swig(),
          AlertType.ALERTS_DROPPED.swig(),
          // fastresume：save_resume_data 是异步请求，落盘时机在告警里（桌面 core/resume.py 同款）
          AlertType.SAVE_RESUME_DATA.swig(),
          AlertType.SAVE_RESUME_DATA_FAILED.swig(),
          // 转正（moveStorage）的回执：搬运完成/失败都要能在日志里看见
          AlertType.STORAGE_MOVED.swig(),
          AlertType.STORAGE_MOVED_FAILED.swig(),
          // 高速边下边播：分块落盘即节流推进调度窗口（不必干等 700ms UI 轮询）
          AlertType.PIECE_FINISHED.swig(),
        )

      override fun alert(alert: Alert<*>?) {
        val a = alert ?: return
        try {
          onAlert(a)
        } catch (e: Throwable) {
          val msg = "告警处理异常：" + (e.message ?: e.javaClass.simpleName)
          log(msg)
          listener.onStatus(msg)
        }
      }
    }

  // ---------------------------------------------------------------- 会话生命周期

  /**
   * 下发吞吐调参（性能专项 P-2；表见 [EngineTuning]）。
   *
   * 用 `setInteger/setBoolean(settings_pack.*.swigValue(), v)` 的通用入口——这些键
   * 在 libtorrent4j 的 `SettingsPack` 上**没有**专用 setter（NOTES-libtorrent4j §6.8）。
   *
   * 两条纪律：
   * 1. 未知键名**记日志而不是静默跳过**——拼错的键 libtorrent 会当没看见，静默丢弃
   *    等于这轮优化白做，事后也没法从日志里发现；
   * 2. 单独 try 包住每项：一项不接受（版本差异）不能让整个会话起不来。
   *
   * 无需自带同步：仅 [ensureStarted] 体内两处调用，天然处于其监视器锁内
   * （原 @Synchronized 曾错位挂在本函数上，见下）。
   */
  private fun applyTuning(settings: SettingsPack) {
    for ((name, value) in EngineTuning.ints) {
      val key = intTypeOf(name)
      if (key == null) {
        log("吞吐调参跳过（未知 int 键）：$name")
        continue
      }
      try {
        settings.setInteger(key.swigValue(), value)
      } catch (e: Throwable) {
        log("吞吐调参下发失败：$name=$value（" + (e.message ?: e.javaClass.simpleName) + "）")
      }
    }
    for ((name, value) in EngineTuning.bools) {
      val key = boolTypeOf(name)
      if (key == null) {
        log("吞吐调参跳过（未知 bool 键）：$name")
        continue
      }
      try {
        settings.setBoolean(key.swigValue(), value)
      } catch (e: Throwable) {
        log("吞吐调参下发失败：$name=$value（" + (e.message ?: e.javaClass.simpleName) + "）")
      }
    }
    log(EngineTuning.summary())
  }

  /** 键名 → swig `settings_pack.int_types`（未知名返回 null，由调用方记日志）。 */
  private fun intTypeOf(name: String): org.libtorrent4j.swig.settings_pack.int_types? =
    when (name) {
      "in_enc_policy" -> org.libtorrent4j.swig.settings_pack.int_types.in_enc_policy
      "out_enc_policy" -> org.libtorrent4j.swig.settings_pack.int_types.out_enc_policy
      "allowed_enc_level" -> org.libtorrent4j.swig.settings_pack.int_types.allowed_enc_level
      "connection_speed" -> org.libtorrent4j.swig.settings_pack.int_types.connection_speed
      "unchoke_slots_limit" -> org.libtorrent4j.swig.settings_pack.int_types.unchoke_slots_limit
      "num_optimistic_unchoke_slots" ->
        org.libtorrent4j.swig.settings_pack.int_types.num_optimistic_unchoke_slots
      "file_pool_size" -> org.libtorrent4j.swig.settings_pack.int_types.file_pool_size
      "tick_interval" -> org.libtorrent4j.swig.settings_pack.int_types.tick_interval
      "auto_manage_interval" -> org.libtorrent4j.swig.settings_pack.int_types.auto_manage_interval
      "max_peerlist_size" -> org.libtorrent4j.swig.settings_pack.int_types.max_peerlist_size
      // 第二批（等待超时专项，2026-10-13 补齐）
      "aio_threads" -> org.libtorrent4j.swig.settings_pack.int_types.aio_threads
      "hashing_threads" -> org.libtorrent4j.swig.settings_pack.int_types.hashing_threads
      "max_out_request_queue" -> org.libtorrent4j.swig.settings_pack.int_types.max_out_request_queue
      "request_queue_time" -> org.libtorrent4j.swig.settings_pack.int_types.request_queue_time
      "max_failcount" -> org.libtorrent4j.swig.settings_pack.int_types.max_failcount
      "min_reconnect_time" -> org.libtorrent4j.swig.settings_pack.int_types.min_reconnect_time
      "peer_connect_timeout" -> org.libtorrent4j.swig.settings_pack.int_types.peer_connect_timeout
      // 第三批（千兆吞吐专项，2026-10-13 补齐）
      "recv_socket_buffer_size" -> org.libtorrent4j.swig.settings_pack.int_types.recv_socket_buffer_size
      "send_socket_buffer_size" -> org.libtorrent4j.swig.settings_pack.int_types.send_socket_buffer_size
      "send_buffer_watermark" -> org.libtorrent4j.swig.settings_pack.int_types.send_buffer_watermark
      "send_buffer_watermark_factor" ->
        org.libtorrent4j.swig.settings_pack.int_types.send_buffer_watermark_factor
      "send_buffer_low_watermark" -> org.libtorrent4j.swig.settings_pack.int_types.send_buffer_low_watermark
      // 第四批（公网/国内宽带吞吐专项）
      "utp_target_delay" -> org.libtorrent4j.swig.settings_pack.int_types.utp_target_delay
      "utp_gain_factor" -> org.libtorrent4j.swig.settings_pack.int_types.utp_gain_factor
      "utp_connect_timeout" -> org.libtorrent4j.swig.settings_pack.int_types.utp_connect_timeout
      "inactivity_timeout" -> org.libtorrent4j.swig.settings_pack.int_types.inactivity_timeout
      "handshake_timeout" -> org.libtorrent4j.swig.settings_pack.int_types.handshake_timeout
      "mixed_mode_algorithm" -> org.libtorrent4j.swig.settings_pack.int_types.mixed_mode_algorithm
      else -> null
    }

  /** 键名 → swig `settings_pack.bool_types`（未知名返回 null，由调用方记日志）。 */
  private fun boolTypeOf(name: String): org.libtorrent4j.swig.settings_pack.bool_types? =
    when (name) {
      "strict_end_game_mode" -> org.libtorrent4j.swig.settings_pack.bool_types.strict_end_game_mode
      "rate_limit_ip_overhead" -> org.libtorrent4j.swig.settings_pack.bool_types.rate_limit_ip_overhead
      "apply_ip_filter_to_trackers" -> org.libtorrent4j.swig.settings_pack.bool_types.apply_ip_filter_to_trackers
      "validate_https_trackers" -> org.libtorrent4j.swig.settings_pack.bool_types.validate_https_trackers
      "prefer_rc4" -> org.libtorrent4j.swig.settings_pack.bool_types.prefer_rc4
      "listen_system_port_fallback" -> org.libtorrent4j.swig.settings_pack.bool_types.listen_system_port_fallback
      "prioritize_partial_pieces" ->
        org.libtorrent4j.swig.settings_pack.bool_types.prioritize_partial_pieces
      "dht_aggressive_lookups" ->
        org.libtorrent4j.swig.settings_pack.bool_types.dht_aggressive_lookups
      // 2026-10-13 补齐：与桌面 THROUGHPUT_SETTINGS 对齐
      "piece_extent_affinity" ->
        org.libtorrent4j.swig.settings_pack.bool_types.piece_extent_affinity
      "announce_to_all_trackers" ->
        org.libtorrent4j.swig.settings_pack.bool_types.announce_to_all_trackers
      "announce_to_all_tiers" ->
        org.libtorrent4j.swig.settings_pack.bool_types.announce_to_all_tiers
      // 第四批（公网/国内宽带吞吐专项）
      "allow_multiple_connections_per_ip" ->
        org.libtorrent4j.swig.settings_pack.bool_types.allow_multiple_connections_per_ip
      else -> null
    }

  /**
   * 启动 DHT 会话（幂等）。失败返回 false（错误已通过 [Listener.onMetadataError] 上报）。
   *
   * 会话是**引擎级单例**（`manager` 字段），全程只 start 一次、不在轮询期间 stop；
   * 只有 [shutdown] 会停它（调用方必须保证此后不再读句柄）。
   *
   * @Synchronized 必须挂在本函数上（审计 2026-09-29）：两个并发入口
   * （加种 / 恢复清单）都从 IO 协程进来，check-then-act 无锁时
   * 可同时通过 `started` 检查对同一 SessionManager 双重 start。
   * 注解原先错位落在 [applyTuning] 头上（KDoc 隔断所致），ensureStarted 反而裸奔。
   */
  @Synchronized
  fun ensureStarted(): Boolean {
    if (started && isRunning()) {
      log("会话已在运行，复用（监听 $LISTEN_INTERFACES）")
      reapplyHotSettings()
      return true
    }
    if (started && !isRunning()) {
      // 「一边轮询一边被停」的现场：会话已不在运行，先把所有句柄引用清掉再重建
      log("会话标记为已启动但实际未运行（可能被 stop 过）：清空句柄后重新启动")
      currentHandle = null
      currentResult = null
      started = false
    }
    ipv4 = 0
    ipv6 = 0
    failedAt = 0L
    fallback = false
    closing = false
    warmed = false
    replies = 0
    errors = 0
    trackerError = ""
    dhtCount = 0
    nextSnapshot = System.nanoTime() + 30_000_000_000L
    nextStats = System.nanoTime()
    log("会话启动中（监听 $LISTEN_INTERFACES）…")
    return try {
      val settings = SettingsPack.defaultSettings()
      applyProxySettings(settings, sessionProxy(lastProxy), lastPortMapping, transportMode)
      settings.listenInterfaces(LISTEN_INTERFACES)
      // DHT bootstrap 多节点冗余（对齐桌面 PEER_DISCOVERY_SETTINGS，2026-10-13 补齐）：
      // libtorrent4j 默认只有 dht.libtorrent.org **一个**引导节点，受限网络里一旦不可达，
      // DHT 路由表从零爬、磁力链 peer 发现退化成「只等 tracker」。多写几个公共 router：
      // 任何一个通，路由表就能起步（启动期并发 bootstrap，先应答者胜）。
      settings.setDhtBootstrapNodes(DHT_BOOTSTRAP_NODES)
      settings.connectionsLimit(EngineTuning.CONNECTIONS_LIMIT)
      settings.alertQueueSize(5000)
      settings.setMaxMetadataSize(MAX_METADATA_SIZE)
      settings.activeDownloads(8)
      applyTuning(settings) // 性能专项 P-2：吞吐参数（详见 EngineTuning）
      manager.addListener(alertListener)
      manager.start(SessionParams(settings))
      if (filter.ips.isNotEmpty()) installFilter()
      started = true
      log("会话启动完成（监听 $LISTEN_INTERFACES，isRunning=" + isRunning() + "）")
      listener.onStatus("会话已启动（监听 $LISTEN_INTERFACES）")
      reapplyHotSettings()
      true
    } catch (e: Throwable) {
      log("会话启动失败（" + (e.message ?: e.javaClass.simpleName) + "）：回退随机端口重试")
      // 端口被占用等情况：回退随机端口再试一次（与桌面 session 回退同型）
      try {
        val settings = SettingsPack.defaultSettings()
        applyProxySettings(settings, sessionProxy(lastProxy), lastPortMapping, transportMode)
        fallback = true
        settings.listenInterfaces("0.0.0.0:0")
        settings.activeDownloads(8)
        // 回退分支同样下发多节点 bootstrap（与主分支同源，避免两处漂移）
        settings.setDhtBootstrapNodes(DHT_BOOTSTRAP_NODES)
        settings.connectionsLimit(EngineTuning.CONNECTIONS_LIMIT)
        settings.setMaxMetadataSize(MAX_METADATA_SIZE)
        applyTuning(settings) // 性能专项 P-2：随机端口回退分支同样要带吞吐参数
        manager.addListener(alertListener)
        manager.start(SessionParams(settings))
        if (filter.ips.isNotEmpty()) installFilter()
        started = true
        log("会话启动完成（随机端口回退，isRunning=" + isRunning() + "）")
        listener.onStatus("会话已启动（随机端口回退）")
        reapplyHotSettings()
        true
      } catch (e2: Throwable) {
        log("会话启动失败（回退也失败）：" + (e2.message ?: e2.javaClass.simpleName))
        listener.onMetadataError("DHT 会话启动失败：" + (e2.message ?: e2.javaClass.simpleName))
        false
      }
    }
  }

  /** 会话（重）启动后，把之前热更新过的代理/限速重新下发一次（否则重建会话即丢配置）。 */
  private fun reapplyHotSettings() {
    try {
      if (lastRateLimitKbps > 0) applyRateLimitNow(lastRateLimitKbps)
      // 会话重启/新建号的任务：把当前限速补发一次（I-01）
      reapplyRateLimitToTasks()
      lastProxy?.let { applyProxyNow(it) }
    } catch (e: Throwable) {
      log("重放热更新设置异常：" + (e.message ?: e.javaClass.simpleName))
    }
  }

  /**
   * 退出前尽力让 fastresume 落盘：请求 + **有界等待**（默认 3s，对齐桌面
   * `persist.py:257` drain 预算；C46 建议随 C42 修复同步放宽）。
   * 超时只告警，绝不阻断退出（下次启动按「无 resume」处理，元数据会重新拉）。
   *
   * 审计 2026-09-29（P2）：原先只给焦点任务落 fastresume（`currentHandle ?: return`），
   * 多任务下从未经历暂停/预览/转正事件的非焦点任务没有任何落盘触发点
   * （[requestResumeDataFor] 只在 pause/resume/preview/promote 时调用），正常退出
   * 也丢续传。改为对**全部下载型任务**逐个请求 + 统一等待（预算不变，均摊给多任务）。
   *
   * C42（对齐桌面 core/session.py:550-570）：旧实现在收集名单时**跳过已有
   * fastresume 文件的任务**（`target.isFile → continue`）——只补「从未落过盘」的，
   * 已有旧文件的不刷新。桌面语义是「周期脏写保证新（C41），退出 drain **兜底全部**」：
   * 事件点之外新下的进度，退出时同样要重新请求一次。去掉跳过逻辑。
   */
  private fun drainResumeBeforeShutdown(timeoutMs: Long = 3000L) {
    val root = cacheRoot ?: return
    // 锁内只收集待落盘名单（ih + target 路径），请求与等待都在锁外——
    // requestResumeDataFor 自己不取 taskLock，等待轮询也不该占着锁。
    data class Pending(val ih: String, val target: File)
    val pending = ArrayList<Pending>(2)
    synchronized(taskLock) {
      for (t in taskMap.values) {
        val ih = t.infoHash.trim().lowercase()
        if (!isResumeKey(ih)) continue
        if (!t.download) continue   // 仅解析任务无下载进度，fastresume 无续传价值
        val h = t.handle ?: continue
        if (!isHandleUsable(h)) continue
        // 对齐桌面 shutdown 的 pending 过滤（session.py:553-555）：result 就绪才值得请求
        // （requestResumeDataFor 的 C44 守卫同样会挡下它，这里不收集免做无谓等待）
        if (t.result == null) continue
        val target = ResumeStore.path(root, ih) ?: continue
        pending.add(Pending(ih, target))
      }
    }
    if (pending.isEmpty()) return
    // 记下各目标文件的**请求前 mtime**（不存在 = 0）：C42 之后 drain 会刷新已有文件，
    // 只有 mtime **变新**才算「本次落盘完成」——否则旧文件会让等待循环第一拍就误判成功。
    val baseline = HashMap<String, Long>(pending.size)
    for (p in pending) baseline[p.ih] = if (p.target.isFile) p.target.lastModified() else 0L
    synchronized(taskLock) {
      for (p in pending) {
        taskMap[p.ih]?.let { requestResumeDataFor(it, "会话关闭") }
      }
    }
    val deadline = System.currentTimeMillis() + timeoutMs
    val remaining = HashSet<String>()
    pending.forEach { remaining.add(it.ih) }
    while (System.currentTimeMillis() < deadline && remaining.isNotEmpty()) {
      val it = remaining.iterator()
      while (it.hasNext()) {
        val ih = it.next()
        val f = ResumeStore.path(root, ih)
        val base = baseline[ih] ?: 0L
        if (f != null && f.isFile && f.length() > 0 && f.lastModified() > base) {
          log("退出前 fastresume 已确认落盘：${f.path}")
          it.remove()
        }
      }
      if (remaining.isEmpty()) break
      try {
        Thread.sleep(100L)
      } catch (_: InterruptedException) {
        return
      }
    }
    if (remaining.isNotEmpty()) {
      log("退出前 fastresume 未在 ${timeoutMs}ms 内落盘 ${remaining.size} 项（只告警，不阻断退出）")
    }
  }

  fun isRunning(): Boolean =
    try {
      manager.isRunning()
    } catch (e: Throwable) {
      log("会话状态查询异常：" + (e.message ?: e.javaClass.simpleName))
      false
    }

  /** 关闭会话（阻塞，务必在 IO 线程调用）。 */
  fun shutdown() {
    synchronized(this) { closing = true }
    log("会话关闭中…")
    // 退出前尽力把 fastresume 落盘（有界等待；超时只告警——桌面 drain_resume_alerts 同款语义）
    try {
      drainResumeBeforeShutdown()
    } catch (e: Throwable) {
      log("退出前 fastresume 收尾异常（已忽略）：" + (e.message ?: e.javaClass.simpleName))
    }
    try {
      scheduler.stop()
    } catch (e: Throwable) {
      log("调度器停止异常：" + (e.message ?: e.javaClass.simpleName))
    }
    try {
      if (started) {
        try {
          manager.removeListener(alertListener)
        } catch (e: Throwable) {
          log("移除告警监听异常：" + (e.message ?: e.javaClass.simpleName))
        }
        manager.stop()
      }
    } catch (e: Throwable) {
      log("会话关闭异常：" + (e.message ?: e.javaClass.simpleName))
      listener.onStatus("会话关闭异常：" + (e.message ?: e.javaClass.simpleName))
    } finally {
      started = false
      runCatching { pieceTickExecutor.shutdownNow() }
      currentHandle = null
      currentResult = null
      previewFile = null
      metaFetching = false
      synchronized(taskLock) {
        taskMap.clear()
        taskAliases.clear()
      }
      // 控权面交还：只有仍归属本实例时才摘除（避免把重建后的新引擎摘掉）
      if (EngineHub.control === this) {
        EngineHub.attach(null)
        EngineHub.reset()
      }
      log("会话已关闭（句柄引用已清空）")
    }
  }

  // ---------------------------------------------------------------- 解析（只拿元数据）

  /**
   * 把磁力链接加入会话，仅通过 DHT/BEP-9 取元数据（upload_mode + DEFAULT_DONT_DOWNLOAD，
   * 且在元数据到达后把所有文件优先级置 0 并暂停——**不下载本体**）。
   *
   * @return 落盘目录（`<cacheRoot>/.preview/<infohash>`）；失败返回 null。
   */
  @Synchronized
  fun addMagnet(uri: String, cacheRoot: File): File? {
    if (!ensureStarted()) {
      log("加种中止：会话不可用")
      return null
    }
    this.cacheRoot = cacheRoot
    // plan/11 R-14（安卓移植）：拿到 cacheRoot 时清扫崩溃/强杀遗留的 `*.tmp`
    // 孤儿（唯一临时名引入后，残留不再被下次写覆盖，会累积）。此刻尚无本引擎
    // 的并发写者；60s 新鲜度护栏防与另一实例赛跑。旁路设施：失败只记日志。
    try {
      val swept = sweepTmpFiles(cacheRoot)
      if (swept > 0) log("清扫崩溃遗留临时文件 $swept 个（$cacheRoot）")
    } catch (e: Throwable) {
      log("清扫临时文件失败（不影响加种）：" + (e.message ?: e.javaClass.simpleName))
    }
    val atp =
      try {
        AddTorrentParams.parseMagnetUri(uri)
      } catch (e: Throwable) {
        log("磁力链接解析失败：" + (e.message ?: e.javaClass.simpleName))
        listener.onMetadataError("磁力链接无效：" + (e.message ?: e.javaClass.simpleName))
        return null
      }
    val magnetHash = infoHashOf(atp)
    // **同一 info_hash 重复解析：复用既有任务**（不重复建、不覆盖别人的任务；桌面 add_task 去重同款）
    if (magnetHash.isNotEmpty()) {
      val existing = taskOf(magnetHash)
      if (existing != null) {
        log("加种复用：info_hash=$magnetHash 已在任务列表（不重复建）")
        if (existing.source.isEmpty()) existing.source = uri
        focusTaskImpl(existing.infoHash)
        val dir = existing.saveDir ?: previewDir(cacheRoot, magnetHash)
        val done = existing.result
        // 审计 2026-09-29（P2，J-01 残留）：第 4 参 download 原先落默认值 true，
        // 仅解析任务重复解析会被宿主改回下载型（重启后被当下载任务恢复续传）。
        // 对照 onMetadataReady 正常路径传 task.download 的写法。
        if (done != null) {
          listener.onMetadataReady(existing.infoHash, done, true, existing.download)
          return dir
        }
        if (!synchronized(taskLock) { existing.restartMetadata(System.currentTimeMillis()) }) {
          listener.onStatus("任务已暂停，请在任务列表继续")
          return dir
        }
        existing.source = uri
        pauseAfterMetadataHashes.remove(existing.infoHash)
        val h = existing.handle
        if (h != null && isHandleUsable(h)) {
          try {
            pushTrackers(merged(atp.getTrackers(), lastExtraTrackers), listOf(TorrentHandleOps(h)))
            metaFetching = true
            metaTimeoutFired = false
            metaFetchStartMs = existing.metaStartedMs
            h.unsetFlags(TorrentFlags.AUTO_MANAGED.or_(TorrentFlags.PAUSED))
            h.resume()
            h.forceReannounce()
            if (!sessionProxy(lastProxy).forceProxy) h.forceDHTAnnounce()
            if (h.torrentFile() != null) onMetadataReceived(h)
            publishActivity()
            return dir
          } catch (e: Exception) {
            log("重试异常，重新加种：${e.javaClass.simpleName}")
          }
        }
        // 保留下载选择和原落盘目录，注册时替换失效句柄。
        synchronized(taskLock) {
          existing.handle = null
          taskAliases.entries.removeAll { it.value == existing.infoHash }
        }
      }
    }
    val ih = magnetHash
    val dir = taskOf(ih)?.saveDir ?: previewDir(cacheRoot, ih)
    // 落盘目录必须在 addTorrent **之前**建好：目录不存在时加种会失败
    if (!dir.exists() && !dir.mkdirs()) {
      log("加种中止：无法创建落盘目录 " + dir.path)
      listener.onMetadataError("无法创建落盘目录：" + dir.path)
      return null
    }
    return try {
      atp.setSavePath(dir.path)
      // 始终保留磁力链自带 tr=，并去重追加公共兜底 tracker（防老磁力链带失效 tr= 时零注入）
      atp.setTrackers(merged(atp.getTrackers(), lastExtraTrackers))
      // 只解析不下载：upload_mode + 「所有文件默认 dont_download」
      atp.setFlags(TorrentFlags.UPLOAD_MODE.or_(TorrentFlags.DEFAULT_DONT_DOWNLOAD).or_(TorrentFlags.APPLY_IP_FILTER))
      // 性能专项 P-1：元数据缓存命中 → 直接注入 torrent_info，整段 DHT 查找 +
      // ut_metadata 握手被跳过（文件树秒出，零网络往返）。注入失败会在下面
      // 摘掉缓存重试一次，因此**这里永远不会让加种从「能成功」变成「失败」**。
      val cachedTi = if (ih.isNotEmpty()) readCachedTorrentInfo(cacheRoot, ih) else null
      if (cachedTi != null) alignParamsToTorrentInfo(atp, cachedTi)
      log("加种开始：infohash=${ih.ifEmpty { "?" }} 保存目录=${dir.path} peer提示数=${atp.peers()?.size ?: 0}")
      var ec = ErrorCode(org.libtorrent4j.swig.error_code())
      var h = SessionHandle(manager.swig()).addTorrent(atp, ec)
      if ((ec.isError || h == null || !h.isValid()) && cachedTi != null) {
        // 注入路径失败（如混合种子的 info-hash 未能对齐）→ 摘掉 ti 退回基线重试：
        // 缓存只加速，不允许把原本能解析的资源变成失败。
        log("元数据缓存注入未成功（${ec.getMessage()}）：摘掉缓存退回基线路径重试")
        val fallback = AddTorrentParams.parseMagnetUri(uri)
        fallback.setSavePath(dir.path)
        fallback.setTrackers(merged(fallback.getTrackers(), lastExtraTrackers))
        fallback.setFlags(TorrentFlags.UPLOAD_MODE.or_(TorrentFlags.DEFAULT_DONT_DOWNLOAD).or_(TorrentFlags.APPLY_IP_FILTER))
        ec = ErrorCode(org.libtorrent4j.swig.error_code())
        h = SessionHandle(manager.swig()).addTorrent(fallback, ec)
      }
      log(
        "加种结果：isError=${ec.isError} message=${ec.getMessage()} " +
          "handle=${if (h == null) "null" else "isValid=" + h.isValid()}"
      )
      if (ec.isError) {
        listener.onMetadataError("加入 DHT 会话失败：" + ec.getMessage())
        return null
      }
      if (h == null || !h.isValid()) {
        log("加种自检失败：句柄无效，不写入 currentHandle（避免轮询到无效句柄）")
        listener.onMetadataError("加入 DHT 会话失败：句柄无效")
        return null
      }
      // 入表：新任务是「只解析」任务（download=false），是否下载由「转正」或「预览」决定
      val task =
        registerTask(
          infoHash = ih.ifEmpty { tempTaskKey() },
          handle = h,
          saveDir = dir,
          source = uri,
          download = false,
          priority = 0,
          state = STATE_META_FETCH,
        )
      registerHandleAliases(task, h)
      focusTaskImpl(task.infoHash)
      // 新任务入表后补发当前限速（设置先于任务存在的情况，I-01）
      reapplyRateLimitToTasks()
      // 超时判定起表：解析阶段从这一刻开始计时（applyMetadataTimeout 的落点）
      metaFetching = true
      metaTimeoutFired = false
      metaFetchStartMs = System.currentTimeMillis()
      // 重复解析同一磁力链：libtorrent 返回既有句柄，可能不会再发 metadata_received
      val already = try {
        if (h.isValid()) h.torrentFile() else null
      } catch (e: Throwable) {
        log("既有元数据查询异常：" + (e.message ?: e.javaClass.simpleName))
        null
      }
      if (already != null) onMetadataReceived(h) else listener.onStatus("正在通过 DHT 获取元数据…")
      publishActivity()
      dir
    } catch (e: Throwable) {
      log("加种异常：" + (e.message ?: e.javaClass.simpleName))
      metaFetching = false
      listener.onMetadataError("加入 DHT 会话失败：" + (e.message ?: e.javaClass.simpleName))
      null
    }
  }

  /**
   * 解析本地 `.torrent` 文件（补齐跨端能力缺口 C16）：
   * 元数据已在文件中，直接解码 [TorrentInfo] 注入会话（`UPLOAD_MODE | DEFAULT_DONT_DOWNLOAD`），
   * 秒出文件清单、不下载本体，与磁力链复用同一任务注册表与缓存体系。
   */
  @Synchronized
  fun addTorrentFile(torrentFile: File, cacheRoot: File): File? {
    if (!ensureStarted()) {
      log("加本地种子中止：会话不可用")
      return null
    }
    this.cacheRoot = cacheRoot
    if (!torrentFile.isFile || torrentFile.length() <= 0L) {
      listener.onMetadataError("种子文件不存在或为空")
      return null
    }
    val ti =
      try {
        TorrentInfo(torrentFile)
      } catch (e: Throwable) {
        log("本地种子解码失败：" + (e.message ?: e.javaClass.simpleName))
        listener.onMetadataError("种子文件解析失败：" + (e.message ?: e.javaClass.simpleName))
        return null
      }
    if (!ti.isValid()) {
      listener.onMetadataError("种子文件无效或已损坏")
      return null
    }
    val ih =
      try {
        val hashes = ti.infoHashes()
        val sha = if (hashes.hasV1()) hashes.getV1() else hashes.getBest()
        sha?.toString()?.trim()?.lowercase().orEmpty()
      } catch (e: Throwable) {
        ""
      }
    if (ih.isEmpty()) {
      listener.onMetadataError("无法提取种子 info_hash")
      return null
    }
    // 已在任务列表 → 复用并聚焦（与 addMagnet 去重口径一致）
    val existing = taskOf(ih)
    if (existing != null) {
      focusTaskImpl(existing.infoHash)
      val done = existing.result
      if (done != null) listener.onMetadataReady(existing.infoHash, done, true, existing.download)
      listener.onStatus("该资源已在任务列表（复用既有任务，不重复建）")
      publishActivity()
      return existing.saveDir ?: previewDir(cacheRoot, ih)
    }
    val dir = previewDir(cacheRoot, ih)
    if (!dir.exists() && !dir.mkdirs()) {
      listener.onMetadataError("无法创建落盘目录：${dir.path}")
      return null
    }
    return try {
      val atp = AddTorrentParams()
      atp.setSavePath(dir.path)
      alignParamsToTorrentInfo(atp, ti)
      atp.setTrackers(merged(atp.getTrackers(), lastExtraTrackers))
      atp.setFlags(TorrentFlags.UPLOAD_MODE.or_(TorrentFlags.DEFAULT_DONT_DOWNLOAD).or_(TorrentFlags.APPLY_IP_FILTER))
      val ec = ErrorCode(org.libtorrent4j.swig.error_code())
      val h = SessionHandle(manager.swig()).addTorrent(atp, ec)
      if (ec.isError || h == null || !h.isValid()) {
        listener.onMetadataError("加入本地种子失败：${ec.getMessage()}")
        return null
      }
      val task =
        registerTask(
          infoHash = ih,
          handle = h,
          saveDir = dir,
          source = torrentFile.absolutePath,
          download = false,
          priority = 0,
          state = STATE_META_FETCH,
        )
      registerHandleAliases(task, h)
      focusTaskImpl(task.infoHash)
      reapplyRateLimitToTasks()
      onMetadataReceived(h)
      publishActivity()
      dir
    } catch (e: Throwable) {
      log("加本地种子异常：" + (e.message ?: e.javaClass.simpleName))
      listener.onMetadataError("加入本地种子失败：" + (e.message ?: e.javaClass.simpleName))
      null
    }
  }

  /** 查询指定任务下某个文件的磁盘路径与是否已完整落盘（加 taskLock 快照，防并发撕裂）。 */
  fun fileDiskStatus(infoHash: String, fileIndex: Int): Pair<File, Boolean>? {
    val snap =
      synchronized(taskLock) {
        val t = taskOf(infoHash) ?: return null
        val res = t.result ?: return null
        val f = res.files.firstOrNull { it.index == fileIndex } ?: return null
        val dir = t.saveDir ?: return null
        Triple(File(dir, f.path.replace('/', File.separatorChar)), f.size, Pair(t.handle, t.state))
      }
    val (disk, size, handleAndState) = snap
    val (h, state) = handleAndState
    val done =
      try {
        if (h != null && isHandleUsable(h)) {
          val fp = h.fileProgress()
          val got = if (fileIndex in fp.indices) fp[fileIndex] else 0L
          disk.isFile && (size <= 0L || got >= size)
        } else {
          disk.isFile && disk.length() >= size && state == STATE_COMPLETED
        }
      } catch (_: Throwable) {
        false
      }
    return disk to done
  }

  /** `parse_magnet_uri` 结果里的 info_hash（未 add 之前即可用；拿不到返回 ""）。 */
  private fun infoHashOf(atp: AddTorrentParams): String =
    try {
      val ih = atp.getInfoHashes()
      val sha = if (ih.hasV1()) ih.getV1() else ih.getBest()
      sha?.toString()?.trim()?.lowercase().orEmpty()
    } catch (e: Throwable) {
      log("info_hash 解析异常：" + (e.message ?: e.javaClass.simpleName))
      ""
    }

  private fun previewDir(cacheRoot: File, infoHash: String): File {
    val sub = if (infoHash.isEmpty()) ".preview/tmp" else ".preview/" + safeRelPath(infoHash)
    return File(cacheRoot, sub)
  }

  // ---------------------------------------------------------------- 元数据缓存（P-1）
  // 布局与语义见 data/MetaCache.kt（桌面 core/metacache.py 同款）。本段只做
  // native 桥接：swig byte_span → ByteArray、TorrentInfo.bdecode → 注入 params。

  /**
   * 读缓存并解码成 [TorrentInfo]；未命中 / 损坏返回 null。
   *
   * 损坏（bdecode 抛异常 / `isValid` 为假）时**顺手删掉**该条目——下次元数据到达
   * 会重写，不留一颗永远解不开的毒丸在盘上。
   */
  private fun readCachedTorrentInfo(cacheRoot: File, infoHash: String): TorrentInfo? {
    val bytes = MetaCache.read(cacheRoot, infoHash) ?: return null
    // 显式可空类型：native 侧 bdecode 正常路径不返回 null，但缓存是**完全不可信**的
    // 外部输入，保留一次运行时兜底（比事后一个 NPE 便宜得多）。
    val ti: TorrentInfo? = try {
      TorrentInfo.bdecode(bytes)
    } catch (e: Throwable) {
      log("元数据缓存解码失败（已删除，下次重写）：" + (e.message ?: e.javaClass.simpleName))
      MetaCache.delete(cacheRoot, infoHash)
      return null
    }
    if (ti == null || !ti.isValid()) {
      log("元数据缓存非法（已删除，下次重写）：${infoHash.take(12)}…")
      MetaCache.delete(cacheRoot, infoHash)
      return null
    }
    log(
      "元数据缓存命中：${infoHash.take(12)}… name=${ti.name()} 文件数=${ti.numFiles()} " +
        "（跳过 DHT/ut_metadata 往返）| ${MetaCache.statsLine()}"
    )
    return ti
  }

  /**
   * 把缓存的元数据注入 `add_torrent_params`（P-1 的关键一步）。
   *
   * **为什么必须同时对齐 info_hashes**：混合 v1+v2 种子的 `ti` 同时带 v1/v2 两个
   * info-hash，而磁力链的 btih 只有 v1；libtorrent 校验两者不等即抛
   * `mismatching info-hash`（桌面 Python 绑定 2.1.1 实测，同一个坑）。这里以 ti
   * 自报的哈希为准对齐，v1 / v2 / 混合三种形态都成立。
   *
   * 失败不抛：调用方（[addMagnet]）会摘掉缓存退回基线路径重试一次——缓存只允许
   * 加速，绝不允许把「本来能解析」变成失败。
   */
  private fun alignParamsToTorrentInfo(atp: AddTorrentParams, ti: TorrentInfo) {
    atp.setTorrentInfo(ti)
    try {
      atp.setInfoHashes(ti.infoHashes())
    } catch (e: Throwable) {
      log("info_hashes 对齐失败（继续，可能回退重试）：" + (e.message ?: e.javaClass.simpleName))
    }
  }

  /**
   * 取 torrent_info 的 **info 段原始字节**（已是编码好的 bencode）。
   *
   * libtorrent4j 只绑了 `byte_span`（无 `data()`），只能逐字节 `at(i)`；单次元数据
   * 到达才调一次，几 KB~几百 KB 的开销可忽略。超过 [MetaCache.MAX_BYTES] 直接放弃
   * （超大文件清单的种子不值得为它占盘，也避免一次性大分配）。
   */
  private fun infoSectionOf(ti: TorrentInfo): ByteArray? =
    try {
      val span = ti.swig().get_info_section()
      val n = span.size().toInt()
      if (n <= 0 || n > MetaCache.MAX_BYTES) {
        log("info 段大小异常（$n 字节），不入缓存")
        null
      } else {
        ByteArray(n) { span.at(it.toLong()) }
      }
    } catch (e: Throwable) {
      log("info 段读取失败（不入缓存）：" + (e.message ?: e.javaClass.simpleName))
      null
    }

  /**
   * 元数据到手即落盘缓存（幂等；失败只告警）。
   *
   * 不带 tracker：libtorrent4j 2.1.0-39 未绑定 `TorrentInfo.trackers()`，而注入缓存时
   * atp 的 tracker（磁力链 `tr=` / BOOTSTRAP 兜底）本就已设好，写进 .torrent 也不会
   * 被多读一次——少写一份事实，少一处不一致。
   */
  private fun saveMetadataCache(infoHash: String, ti: TorrentInfo) {
    val root = cacheRoot ?: return
    if (infoHash.isEmpty() || !isResumeKey(infoHash)) return
    val section = infoSectionOf(ti) ?: return
    val blob = try {
      MetaCache.encodeTorrent(section)
    } catch (e: Throwable) {
      log("元数据缓存编码失败（已忽略）：" + (e.message ?: e.javaClass.simpleName))
      return
    }
    // plan/11 §6.4 必修 3：本方法运行在引擎监视器锁内（onMetadataReceived @Synchronized），
    // writeQuietly 是 fsync 级写盘——fsync 期间全部告警回调排队。编码（纯内存）留锁内，
    // **落盘投递到锁外串行执行器**（metaCacheWriter）：fsync 不再持有监视器锁。
    metaCacheWriter.execute {
      MetaCache.writeQuietly(root, infoHash, blob) { warn -> log(warn) }
      log("元数据已入缓存：${infoHash.take(12)}… ${blob.size} 字节 | ${MetaCache.statsLine()}")
    }
  }

  /**
   * 从会话**重新取一个自有句柄**（`find_torrent` → swig `new torrent_handle(ptr, true)`）。
   *
   * 这是本次 P0 的根因修复：告警里给的句柄是非持有的内部视图，缓存它 = 埋一个悬垂指针。
   *
   * [keys] 是候选 info_hash（按优先级）：先用磁力链里的 v1 btih（libtorrent 会话注册表的
   * 主键），再用句柄自报的哈希兜底（混合种子会自报 v2 截断哈希，见 NOTES-libtorrent4j §0）。
   */
  private fun reacquireHandle(keys: List<String>): TorrentHandle? {
    if (!isRunning()) {
      log("重新获取句柄中止：会话未运行")
      return null
    }
    val candidates = keys.map { it.trim().lowercase() }.filter { it.length == SHA1_HEX_LEN }.distinct()
    if (candidates.isEmpty()) {
      log("重新获取句柄中止：没有可用的 40 位 v1 info_hash（keys=$keys）")
      return null
    }
    for (k in candidates) {
      try {
        val h = manager.find(Sha1Hash.parseHex(k))
        if (h != null && h.isValid()) {
          log("重新获取句柄：成功（key=$k，共 ${candidates.size} 个候选）")
          return h
        }
        log("重新获取句柄：key=$k 未命中（会话里没有该种子）")
      } catch (e: Throwable) {
        log("重新获取句柄异常（key=$k）：" + (e.message ?: e.javaClass.simpleName))
      }
    }
    log("重新获取句柄失败：候选全部未命中（$candidates）")
    return null
  }

  // ---------------------------------------------------------------- 告警

  // 仅告警线程访问，按告警类型去重，不保留 tracker URL 或代理凭据。
  private val lastAlert = mutableMapOf<AlertType, Pair<String, Long>>()

  private fun reportNetworkAlert(type: AlertType, message: String) {
    val now = System.nanoTime()
    val previous = lastAlert[type]
    if (previous != null && previous.first == message && now - previous.second < 15_000_000_000L) return
    lastAlert[type] = message to now
    log(message)
    if (type == AlertType.FILE_ERROR) listener.onStatus(message)
  }

  private fun onAlert(a: Alert<*>) {
    when (a.type()) {
      AlertType.LISTEN_SUCCEEDED -> {
        val bound = a as ListenSucceededAlert
        if (bound.address().isV4) ipv4 = bound.port() else ipv6 = bound.port()
        reportNetworkAlert(a.type(), "监听成功 ${bound.address()} 端口 ${bound.port()}")
      }
      AlertType.LISTEN_FAILED -> {
        val failed = a as ListenFailedAlert
        if (failedAt == 0L) failedAt = System.nanoTime()
        reportNetworkAlert(a.type(), "监听失败 ${failed.address()} 端口 ${failed.port()} 错误码 ${failed.error().getValue()}")
      }
      AlertType.DHT_BOOTSTRAP -> reportNetworkAlert(a.type(), "DHT 引导完成")
      AlertType.DHT_STATS -> dhtCount = (a as DhtStatsAlert).routingTable().sumOf { it.numNodes() }
      AlertType.TRACKER_REPLY -> replies++
      AlertType.TRACKER_ERROR -> {
        errors++
        trackerError = "错误码 " + (a as TrackerErrorAlert).error().getValue()
      }
      AlertType.FILE_ERROR -> {
        val message = "文件读写失败，错误码 " + (a as FileErrorAlert).error().getValue()
        reportNetworkAlert(a.type(), message)
      }
      AlertType.METADATA_RECEIVED -> {
        val h = (a as? MetadataReceivedAlert)?.handle() ?: return
        onMetadataReceived(h)
      }
      AlertType.METADATA_FAILED -> {
        val alert = a as? MetadataFailedAlert
        val err = alert?.getError()
        val msg = "元数据获取失败：" + (err?.getMessage() ?: "未知原因")
        log(msg)
        metaFetching = false
        // 多任务：失败要记在**出错的那个任务**头上（用告警句柄反查主键）
        listener.onMetadataError(msg, taskKeyOfAlertHandle(alert?.handle()))
        publishActivity()
      }
      AlertType.ADD_TORRENT -> {
        val err = (a as? AddTorrentAlert)?.error()
        if (err != null && err.isError) {
          log("加种告警失败：" + err.getMessage())
          metaFetching = false
          listener.onMetadataError("加入会话失败：" + err.getMessage())
          publishActivity()
        } else {
          log("加种告警：成功")
        }
      }
      AlertType.TORRENT_ERROR -> {
        val err = (a as? TorrentErrorAlert)?.error()
        if (err != null && err.isError) {
          log("种子错误告警：" + err.getMessage())
          listener.onStatus("种子错误：" + err.getMessage())
        }
      }
      AlertType.SAVE_RESUME_DATA -> {
        val alert = a as? SaveResumeDataAlert
        if (alert == null) log("fastresume 告警类型不符：${a.javaClass.simpleName}") else writeResumeFromAlert(alert)
      }
      AlertType.SAVE_RESUME_DATA_FAILED -> {
        val err = (a as? SaveResumeDataFailedAlert)?.error()
        log("fastresume 请求失败告警：" + (err?.getMessage() ?: "未知原因"))
      }
      AlertType.STORAGE_MOVED -> {
        // 转正搬运完成：复核句柄的 save_path 是否已指向新目录（日志是验收证据的一部分）
        val moved = a as? StorageMovedAlert
        val p = moved?.storagePath() ?: "?"
        log("转正搬运完成（storage_moved）：目录=$p")
        // H-02：搬运后把**已空**的源目录清掉（非空保留）
        val src = finishMove(moved?.handle(), true)
        val cleanup = cleanupEmptySourceDir(src)
        if (cleanup.note.isNotEmpty()) log("转正空目录清理：${cleanup.note}")
        listener.onStatus("转正搬运完成：$p" + if (cleanup.removed) "（已清理空的预览目录）" else "")
        publishActivity()
      }
      AlertType.STORAGE_MOVED_FAILED -> {
        val failed = a as? StorageMovedFailedAlert
        finishMove(failed?.handle(), false)
        val err = failed?.error()
        val msg = "转正搬运失败（storage_moved_failed）：" + (err?.getMessage() ?: "未知原因")
        log(msg)
        listener.onStatus(msg)
      }
      AlertType.PIECE_FINISHED -> {
        // 高速下载事件驱动滚窗：仅在预览活跃时节流卸载到独立线程，绝不阻塞 alert 线程
        if (scheduler.active && !scheduler.paused && !scheduler.released) {
          val now = System.currentTimeMillis()
          if (now - lastPieceTickMs >= PIECE_TICK_THROTTLE_MS && pieceTickScheduled.compareAndSet(false, true)) {
            lastPieceTickMs = now
            runCatching {
              pieceTickExecutor.execute {
                try {
                  if (scheduler.active && !scheduler.paused && !scheduler.released) scheduler.tick()
                } catch (_: Throwable) {
                } finally {
                  pieceTickScheduled.set(false)
                }
              }
            }.onFailure { pieceTickScheduled.set(false) }
          }
        }
      }
      else -> {
        // 其余告警不参与本 demo 的状态机
      }
    }
  }

  /**
   * 元数据到达：解析清单 → 所有文件优先级置 0 + 暂停（不下载本体）→ 通知宿主。
   *
   * 注意 [alertHandle] 是**告警内部视图**（swigCMemOwn=false）：只在本次回调内使用，
   * 之后一律换成 [reacquireHandle] 拿到的自有句柄（否则下一个轮询就是 UAF）。
   */
  @Synchronized
  private fun onMetadataReceived(alertHandle: TorrentHandle) {
    val valid = try {
      alertHandle.isValid()
    } catch (e: Throwable) {
      log("元数据句柄有效性检查异常：" + (e.message ?: e.javaClass.simpleName))
      false
    }
    if (!valid) {
      log("元数据到位但告警句柄无效：放弃本次处理")
      metaFetching = false
      listener.onMetadataError("元数据处理失败：告警句柄无效")
      return
    }
    val ti = try {
      alertHandle.torrentFile()
    } catch (e: Throwable) {
      log("torrent_file 读取异常：" + (e.message ?: e.javaClass.simpleName))
      null
    }
    if (ti == null) {
      log("元数据处理失败：torrent_file 为空")
      metaFetching = false
      listener.onMetadataError("元数据处理失败：torrent_file 为空")
      return
    }
    val alertHash = try {
      alertHandle.infoHash()?.toString()?.lowercase() ?: ""
    } catch (e: Throwable) {
      log("info_hash 读取异常：" + (e.message ?: e.javaClass.simpleName))
      ""
    }
    // 任务主键必须是与磁力链 btih 一致的 **v1 哈希**：libtorrent 2.1 的
    // `torrent_handle.info_hash()`（乃至 `torrent_info.info_hash()`）对混合种子返回
    // **v2 截断哈希**（靶场 README「四个坑」§1 与 NOTES §0 都实测过）。旧写法只看
    // 「长度 40」就采信，会把任务键写成 v2 哈希 → `.tasks.json` 的键与
    // `.resume/<ih>.fastresume` 的文件名（按 v1 落盘）对不上，重启恢复永远 miss resume。
    // 优先级：磁力链 v1 btih（会话主键） → 元数据自报的 v1 → 句柄自报哈希（兜底）。
    val tiV1 =
      try {
        val ihs = ti.infoHashes()
        if (ihs.hasV1()) ihs.getV1()?.toString()?.trim()?.lowercase().orEmpty() else ""
      } catch (e: Throwable) {
        log("元数据 v1 哈希读取异常：" + (e.message ?: e.javaClass.simpleName))
        ""
      }
    val magnetHash = currentInfoHash.trim().lowercase()
    // **多任务路由**：告警只按哈希说话（不再假设「当前焦点就是它」）。
    // 候选顺序：元数据自报的 v1 → 句柄自报哈希（混合种子这里是 v2 截断哈希）→ 焦点任务
    val routeCandidates = listOf(tiV1, alertHash, magnetHash).filter { it.isNotEmpty() }.distinct()
    val ih = resolveTaskKey(routeCandidates) ?: routeCandidates.firstOrNull { isResumeKey(it) } ?: magnetHash
    log(
      "元数据到位：name=${ti.name()} 文件数=${ti.numFiles()} 分块数=${ti.numPieces()} " +
        "块长=${ti.pieceLength()} info_hash=$ih（候选=${routeCandidates.joinToString(",") { it.take(8) }}）"
    )
    // 性能专项 P-1：元数据到手**先**入缓存（无论预览任务还是下载任务）——
    // 它只在本地写一个几 KB 的文件，却能让下次解析同一 info_hash 彻底免掉
    // DHT/ut_metadata 往返。放在解析清单之前：即使后面的清单构造失败，
    // 缓存本身仍是有效资产（下次直接命中）。
    saveMetadataCache(ih, ti)
    val result =
      try {
        resultFromTorrentInfo(ti, ih)
      } catch (e: Throwable) {
        log("元数据处理异常：" + (e.message ?: e.javaClass.simpleName))
        metaFetching = false
        listener.onMetadataError("元数据处理失败：" + (e.message ?: e.javaClass.simpleName), ih)
        return
      }
    // 关键一步：丢掉告警内视图，换成会话里的自有句柄（否则后续轮询 = 悬垂指针 → SIGSEGV）
    // 候选顺序：本任务主键（磁力链 v1 btih）→ 句柄自报哈希
    val h = reacquireHandle(listOf(ih, magnetHash, alertHash))
    if (h == null || !h.isValid()) {
      log("元数据已就绪但自有句柄获取失败：不写入 currentHandle，报错给 UI")
      metaFetching = false
      listener.onMetadataError("元数据已到位，但会话句柄获取失败（种子可能已被移除）", ih)
      return
    }
    // 入表 / 更新既有记录（多任务：对象是「这条哈希的任务」，不是「当前焦点」）
    val task = taskForUpdate(ih, h, result, previewDirFor(cacheRoot ?: File("."), ih))
    registerHandleAliases(task, h)
    // 恢复续传任务：清单早已从磁盘展示过，元数据一到就该继续下（不按「解析」语义暂停）
    val pauseAfterMeta =
      pauseAfterMetadataHashes.remove(ih) || pauseAfterMetadataHashes.remove(magnetHash)
    val keepDownloading =
      !pauseAfterMeta && (continuationHashes.remove(ih) || continuationHashes.remove(magnetHash))
    val wantDownload = !pauseAfterMeta && (keepDownloading || task.download)
    var activated = false
    try {
      if (wantDownload) {
        activated = activateTask(task)
      } else {
        val n = ti.numFiles()
        if (n > 0) h.prioritizeFiles(Priority.array(Priority.IGNORE, n))
        h.pause()
        h.unsetFlags(TorrentFlags.AUTO_MANAGED)
        h.setFlags(TorrentFlags.UPLOAD_MODE)
        if (pauseAfterMeta) log("元数据到位（恢复的暂停任务）：已按原状态暂停回去")
      }
    } catch (e: Throwable) {
      log("暂停句柄失败（不影响清单）：" + (e.message ?: e.javaClass.simpleName))
      listener.onStatus("暂停句柄失败（不影响清单）：" + (e.message ?: e.javaClass.simpleName))
    }
    val newState = when {
      wantDownload -> if (activated) STATE_DOWNLOADING else STATE_FAILED
      task.download -> STATE_PAUSED
      else -> STATE_PAUSED
    }
    synchronized(taskLock) {
      task.state = newState
      if (newState != STATE_FAILED) task.error = ""
      task.metaStartedMs = 0L
    }
    if (task.infoHash == currentInfoHash) {
      applyFocusAliases(task)
      metaFetching = false
      if (saveDir == null) log("警告：落盘目录未知（saveDir=null），预览流可能不可用")
    } else {
      log("元数据到位（非焦点任务 ${task.infoHash.take(12)}…）：只更新该任务，不动焦点")
    }
    log("元数据就绪：清单 " + result.files.size + " 个（非 pad " + result.viewFiles.size + " 个），总大小 " + result.totalSize + " 字节")
    result.viewFiles.take(MAX_LOGGED_FILES).forEach { f ->
      log("清单条目：index=${f.index} name=${f.name} size=${f.size} 分块 ${f.startPiece}..${f.endPiece}")
    }
    listener.onTaskStateChanged(ih, newState)
    listener.onMetadataReady(ih, result, task.infoHash == currentInfoHash, task.download)
    publishActivity()
  }

  /**
   * `TorrentInfo` → `ParseResult`（桌面 `core/resolver.py:result_from_torrent_info` 的移植）：
   * 单文件种子不套前缀、真多文件剥根目录段、safeRelPath 兜底防穿越、
   * totalSize 排除 .pad（BEP-47）。
   */
  private fun resultFromTorrentInfo(ti: TorrentInfo, infoHash: String): ParseResult {
    val fs = ti.files()
    val pl = ti.pieceLength()
    if (pl <= 0) throw IllegalStateException("块长非法：$pl")
    val root = ti.name().orEmpty()
    val n = fs.numFiles()
    val files = ArrayList<TorrentFile>(n)
    var offset = 0L
    val fp0 = if (n > 0) fs.filePath(0).replace('\\', '/') else ""
    // 「真多文件」判别：num_files>1 或单文件套在子目录里（file_path 含分隔符）
    val multi = n > 1 || fp0.contains('/')
    for (i in 0 until n) {
      val size = fs.fileSize(i)
      val fp = fs.filePath(i).replace('\\', '/')
      val inner = if (!multi) fp else if (fp.contains('/')) fp.substringAfter('/') else fp
      val path = if (multi) safeRelPath(root, inner) else safeRelPath(root)
      val start = (offset / pl).toInt()
      val end = if (size > 0) ((offset + size - 1) / pl).toInt() else start
      files.add(TorrentFile(i, path, size, offset, start, end))
      offset += size
    }
    val total = files.filter { !it.isPad }.sumOf { it.size }
    return ParseResult(
      infoHash = infoHash,
      name = root,
      totalSize = total,
      pieceSize = pl,
      numPieces = ti.numPieces(),
      files = files,
      trackers = emptyList(),
      comment = "",
      createdBy = "",
      source = "magnet",
    )
  }

  // ---------------------------------------------------------------- 持久化：fastresume + 启动恢复

  /** 缓存根（恢复/落盘用）；宿主在加种或恢复时设置。 */
  fun setCacheRoot(dir: File) {
    cacheRoot = dir
  }

  /**
   * 请求写 fastresume（**异步**：真正落盘在 `save_resume_data_alert` 里，桌面
   * `core/persist.py: request_resume` 同款）。失败只记日志——持久化不阻断主流程。
   *
   * [reason] 只用于日志（`预览开始 / 预览暂停 / 停止预览 / App onStop` …）。
   */
  fun requestResumeData(reason: String = "") {
    val h = currentHandle ?: return
    val ih = currentInfoHash.trim().lowercase()
    if (!isResumeKey(ih)) {
      log("fastresume 请求跳过：info_hash 非法（'$ih'）")
      return
    }
    try {
      if (!isHandleUsable(h)) {
        log("fastresume 请求跳过：句柄失效")
        return
      }
      h.setFlags(TorrentFlags.NEED_SAVE_RESUME)
      // **必须带 SAVE_INFO_DICT**：只传 FLUSH_DISK_CACHE 时 libtorrent **不写 info-dict**
      // （宿主机 python-libtorrent 实测：read_resume_data 出来的 ti 为空）。
      // 桌面版能兜住这种情况是因为它给恢复参数补了 `atp.url = 磁力链`；而 libtorrent4j 的
      // Java 封装**没有 add_torrent_params.url 访问器**（只有 url_seeds），安卓侧补不了 →
      // 不带 info-dict 的 fastresume 恢复出来就是「有 info_hash 但没元数据的暂停种子」：
      // 不会连 peer → 永远拉不到清单 → 预览直接失败（块长 0）。故此处显式带上。
      h.saveResumeData(TorrentHandle.SAVE_INFO_DICT.or_(TorrentHandle.FLUSH_DISK_CACHE))
      log("已请求 fastresume（${reason.ifEmpty { "-" }}）：${ih.take(12)}…（含 info-dict）")
    } catch (e: Throwable) {
      log("请求 fastresume 异常（$reason）：" + (e.message ?: e.javaClass.simpleName))
    }
  }

  /**
   * `save_resume_data_alert` → `.resume/<ih>.fastresume`（桌面
   * `core/persist.py: write_resume_from_alert` 同款：坏告警/坏 ih/写失败都只告警）。
   */
  private fun writeResumeFromAlert(alert: SaveResumeDataAlert) {
    val root = cacheRoot
    if (root == null) {
      log("fastresume 落盘跳过：缓存根未知（cacheRoot=null）")
      return
    }
    val params =
      try {
        alert.params()
      } catch (e: Throwable) {
        log("fastresume 告警取参数异常：" + (e.message ?: e.javaClass.simpleName))
        return
      }
    // 审计 2026-09-29（P2）：原先 params 拿不到哈希时回退 currentInfoHash——
    // 多任务下这是跨任务污染：非焦点任务的 resume 字节会写进焦点任务的
    // .resume/<ih>.fastresume（下次启动用错续传数据指向错的 save_path/优先级）。
    // 拿不到哈希 = 无法确定归属 = 只能跳过（与桌面 persist.write_resume_from_alert
    // 的「坏 ih 只告警」口径一致）。
    val ih = infoHashOfParams(params)
    if (ih.isEmpty()) {
      log("fastresume 落盘跳过：params 无 info_hash（多任务下不允许回退焦点哈希）")
      return
    }
    if (!isResumeKey(ih)) {
      log("fastresume 落盘跳过：拿不到合法 info_hash（'$ih'）")
      return
    }
    val bytes =
      try {
        AddTorrentParams.writeResumeDataBuf(params)
      } catch (e: Throwable) {
        log("fastresume 编码异常：" + (e.message ?: e.javaClass.simpleName))
        return
      }
    if (bytes == null || bytes.isEmpty()) {
      log("fastresume 内容为空，跳过落盘：${ih.take(12)}…")
      return
    }
    val f = ResumeStore.writeQuietly(root, ih, bytes) { w -> log(w) }
    if (f != null) log("fastresume 已落盘：${f.path}（${bytes.size} 字节）")
  }

  /** `AddTorrentParams` 里的 v1 info_hash（没有则取 best）；拿不到返回 ""。 */
  private fun infoHashOfParams(atp: AddTorrentParams): String =
    try {
      val ihs = atp.getInfoHashes()
      val sha = if (ihs.hasV1()) ihs.getV1() else ihs.getBest()
      sha?.toString()?.trim()?.lowercase().orEmpty()
    } catch (e: Throwable) {
      log("参数 info_hash 读取异常：" + (e.message ?: e.javaClass.simpleName))
      ""
    }

  /**
   * fastresume 字节 → `AddTorrentParams`（**native**）。
   *
   * 注意 API 选择（本仓库 2.1.0-39 实测）：libtorrent4j 的 Java 封装里**没有**
   * `AddTorrentParams.parseResumeData(...)`；对应能力是 swig 侧的
   * `org.libtorrent4j.swig.libtorrent.read_resume_data_ex(byte_vector, error_code)`
   * （javap 核对过：`read_resume_data` / `read_resume_data_ex` / `write_resume_data_buf_ex`
   * 三个静态方法在 jar 里都在）。损坏/解不开一律返回 null → 上层静默按全新加入（元数据会重新拉）。
   */
  private fun decodeResumeData(bytes: ByteArray): AddTorrentParams? =
    try {
      val vec = org.libtorrent4j.swig.byte_vector(bytes)
      val ec = org.libtorrent4j.swig.error_code()
      val swigParams = org.libtorrent4j.swig.libtorrent.read_resume_data_ex(vec, ec)
      if (swigParams == null || ec.failed()) {
        log("fastresume 解码失败（已按全新加入处理）：" + ec.message())
        null
      } else {
        AddTorrentParams(swigParams)
      }
    } catch (e: Throwable) {
      log("fastresume 解码异常（已按全新加入处理）：" + (e.message ?: e.javaClass.simpleName))
      null
    }

  /** [buildRestoreParams] 的结果：参数 + 是否注入了 .meta 缓存（C43：加种失败要能摘缓存退基线）。 */
  private data class RestoreParams(val atp: AddTorrentParams, val metaInjected: Boolean)

  /**
   * 按恢复计划拼 `AddTorrentParams`。
   *
   * resume 参数优先（含 info-hash / 分块位图 / 文件优先级），但**磁力链里的
   * tracker 与 `x.pe` peer 提示要保住**（`AddTorrentParams` 没有 url 访问器，
   * 所以用「磁力链参数 + resume 参数」合并的方式补回来）。
   *
   * C43（对齐桌面 core/persist.py:399-402，性能专项 P-1c）：**没有续传数据可丢**
   * （resume 缺失/损坏）时回退查 `.meta` 元数据缓存注入 ti——免掉一次
   * 「重启 = 全体任务重新向网络索取元数据」的雪崩（90s 超时风险）。
   * 有 resume 时**绝不注入**：续传数据里的分块位图必须保住，且混合 v1+v2 种子的
   * 续传数据钉着两个 info-hash，塞只带 v1 的 ti 会撞 `mismatching info-hash`
   * （桌面 2.1.1 实测，同 persist.py:394-398 注释）。
   */
  private fun buildRestoreParams(
    plan: RestorePlan,
    resume: AddTorrentParams?,
    dir: File,
    cacheDir: File?,
  ): RestoreParams? {
    if (plan.source == RestoreSource.TORRENT_FILE) {
      val ti =
        try {
          TorrentInfo(File(plan.sourceText))
        } catch (e: Throwable) {
          log("恢复读种子文件失败：" + (e.message ?: e.javaClass.simpleName))
          null
        } ?: return null
      val atp = resume ?: AddTorrentParams()
      atp.setTorrentInfo(ti)
      atp.setSavePath(dir.path)
      atp.setTrackers(merged(atp.getTrackers(), lastExtraTrackers))
      return RestoreParams(atp, metaInjected = false)
    }
    val magnet =
      try {
        AddTorrentParams.parseMagnetUri(plan.sourceText)
      } catch (e: Throwable) {
        log("恢复解析磁力链失败：" + (e.message ?: e.javaClass.simpleName))
        null
      } ?: return null
    val atp = resume ?: magnet
    atp.setSavePath(dir.path)
    // 始终合并保留既有/磁力链 tr= 并追加公共兜底 tracker（不再因非空而漏网）
    val combinedExisting = ArrayList<String>()
    magnet.getTrackers()?.let { combinedExisting.addAll(it) }
    atp.getTrackers()?.let { combinedExisting.addAll(it) }
    atp.setTrackers(merged(combinedExisting, lastExtraTrackers))
    if (resume != null) {
      val peers = magnet.peers()
      if (!peers.isNullOrEmpty()) atp.peers(peers)
      return RestoreParams(atp, metaInjected = false)
    }
    // 无 resume（缺失或损坏降级）→ P-1c：查 .meta 缓存
    val cachedTi = cacheDir?.let { readCachedTorrentInfo(it, plan.infoHash) }
    if (cachedTi != null) {
      alignParamsToTorrentInfo(atp, cachedTi)
      return RestoreParams(atp, metaInjected = true)
    }
    return RestoreParams(atp, metaInjected = false)
  }

  /**
   * **启动恢复**：按磁盘清单把任务重新加回会话（对齐桌面
   * `core/persist.py: TaskPersistence.restore_task` 的九组场景：resume 命中 / 缺失 / 损坏 /
   * 已暂停 / 已完成 / 来源不可用 / 目录非法 / info_hash 非法 / 加种失败）。
   *
   * 纯判断在 [planRestore]（data 层，JVM 单测覆盖），本方法只负责 native 部分
   * （解码 resume、addTorrent、pause/resume）与日志。**任何单个任务失败都不影响其余任务**，
   * 也绝不抛异常打断启动。
   *
   * 清单的**展示**不依赖本方法（宿主先读 `.tasks.json` 直接上屏）；这里返回的总账用于
   * 把内存态校正到真实状态（含失败任务的 FAILED/错误文本）。
   */
  @Synchronized
  fun restoreTasks(cacheDir: File, tasks: List<TaskRecord>): RestoreReport {
    setCacheRoot(cacheDir)
    // 恢复是启动期的一次性动作：先清注册表（避免重复恢复把同一任务记两份）
    synchronized(taskLock) {
      taskMap.clear()
      taskAliases.clear()
    }
    if (tasks.isEmpty()) {
      log("启动恢复：磁盘上没有任务")
      return RestoreReport()
    }
    log("启动恢复：读到 ${tasks.size} 个任务，开始重建（cacheDir=${cacheDir.path}）")
    if (!ensureStarted()) {
      val msg = "会话不可用，无法恢复任务"
      log("启动恢复失败：$msg")
      return RestoreReport(total = tasks.size, failed = tasks.size, errorText = msg)
    }
    var restored = 0
    var failed = 0
    var resumeHits = 0
    var resumeMissing = 0
    var resumeBroken = 0
    var pausedCount = 0
    var downloadingCount = 0
    var waitingMeta = 0
    val out = ArrayList<RestoredTask>(tasks.size)
    for (t in tasks) {
      val bytes = ResumeStore.read(cacheDir, t.infoHash)
      val decoded = if (bytes != null) decodeResumeData(bytes) else null
      if (bytes == null) resumeMissing++ else if (decoded == null) resumeBroken++ else resumeHits++
      val plan = planRestore(t, cacheDir, resumeBytesPresent = bytes != null, resumeDecoded = decoded != null)
      log("恢复任务：${t.name}（${t.infoHash.take(12)}…）state=${t.state} ${plan.note}")
      if (!plan.valid) {
        failed++
        log("恢复失败：${t.infoHash.take(12)}… ${plan.error}")
        listener.onTaskStateChanged(plan.infoHash, STATE_FAILED)
        out.add(
          RestoredTask(
            infoHash = plan.infoHash,
            name = t.name,
            state = STATE_FAILED,
            resumePresent = bytes != null,
            resumeBroken = plan.resumeBroken,
            error = plan.error,
            note = plan.note,
          )
        )
        continue
      }
      val dir = plan.saveDir
      if (!dir.exists() && !dir.mkdirs()) {
        failed++
        val msg = "重启恢复失败：无法创建落盘目录 ${dir.path}"
        log(msg)
        listener.onTaskStateChanged(plan.infoHash, STATE_FAILED)
        out.add(RestoredTask(plan.infoHash, t.name, STATE_FAILED, error = msg, note = plan.note))
        continue
      }
      val built = buildRestoreParams(plan, decoded, dir, cacheDir)
      if (built == null) {
        failed++
        val msg = "重启恢复失败：来源不可用/参数构造失败"
        log(msg)
        listener.onTaskStateChanged(plan.infoHash, STATE_FAILED)
        out.add(RestoredTask(plan.infoHash, t.name, STATE_FAILED, error = msg, note = plan.note))
        continue
      }
      var atp = built.atp
      atp.setFlags(atp.getFlags().or_(TorrentFlags.APPLY_IP_FILTER))
      if (plan.pauseAfterAdd) {
        // 加种即暂停：不留「加完先下一会儿再暂停」的窗口
        atp.setFlags(atp.getFlags().or_(TorrentFlags.PAUSED))
      }
      val added =
        try {
          var ec = ErrorCode(org.libtorrent4j.swig.error_code())
          var h = SessionHandle(manager.swig()).addTorrent(atp, ec)
          if (ec.isError && built.metaInjected) {
            // C43（对齐加种路径 addMagnet 的同款兜底）：.meta 注入失败（如混合种子的
            // info-hash 未能对齐）→ 摘掉缓存退回基线重试。缓存只加速，
            // 不允许把原本能恢复的任务变成失败。
            log("恢复：元数据缓存注入未成功（${ec.getMessage()}）——摘掉缓存退回基线重试")
            val rebuilt = buildRestoreParams(plan, decoded, dir, cacheDir = null)
            if (rebuilt != null) {
              rebuilt.atp.setFlags(rebuilt.atp.getFlags().or_(TorrentFlags.APPLY_IP_FILTER))
              if (plan.pauseAfterAdd) rebuilt.atp.setFlags(rebuilt.atp.getFlags().or_(TorrentFlags.PAUSED))
              val ec2 = ErrorCode(org.libtorrent4j.swig.error_code())
              val h2 = SessionHandle(manager.swig()).addTorrent(rebuilt.atp, ec2)
              if (!ec2.isError) {
                ec = ec2
                h = h2
              }
            }
          }
          if (ec.isError) {
            log("恢复加种失败：${ec.getMessage()}")
            null
          } else {
            h
          }
        } catch (e: Throwable) {
          log("恢复加种异常：" + (e.message ?: e.javaClass.simpleName))
          null
        }
      if (added == null || !added.isValid()) {
        failed++
        val msg = "重启恢复失败：加入会话失败（句柄无效）"
        log(msg)
        listener.onTaskStateChanged(plan.infoHash, STATE_FAILED)
        out.add(RestoredTask(plan.infoHash, t.name, STATE_FAILED, error = msg, note = plan.note))
        continue
      }
      // 优先取「会话里的自有副本」（addTorrent 返回的句柄同样按自有处理，取不到再回退）
      val h = reacquireHandle(listOf(plan.infoHash)) ?: added
      val ti =
        try {
          if (h.isValid()) h.torrentFile() else null
        } catch (e: Throwable) {
          log("恢复读元数据异常：" + (e.message ?: e.javaClass.simpleName))
          null
        }
      val hasMeta = ti != null
      val stateFromDisk = stateAfterRestore(t.state, hasMeta, plan.pauseAfterAdd)
      // 「只解析」任务（download=false）：清单在，但不下载本体 —— 恢复成 upload_mode + 暂停
      val state = if (t.download) stateFromDisk else STATE_PAUSED
      var result: ParseResult? = null
      if (ti != null) {
        result =
          try {
            resultFromTorrentInfo(ti, plan.infoHash)
          } catch (e: Throwable) {
            log("恢复清单派生失败：" + (e.message ?: e.javaClass.simpleName))
            null
          }
      }
      try {
        if (!t.download) {
          if (hasMeta) {
            val n = ti.numFiles()
            if (n > 0) h.prioritizeFiles(Priority.array(Priority.IGNORE, n))
            h.pause()
            h.unsetFlags(TorrentFlags.AUTO_MANAGED)
            h.setFlags(TorrentFlags.UPLOAD_MODE)
            pausedCount++
            log("恢复：只解析任务（download=false）→ upload_mode + 暂停（不下载本体）")
          } else {
            // 元数据不在：先放开去拉，拿到后由 onMetadataReceived 按 upload_mode/暂停收回
            h.resume()
            h.unsetFlags(TorrentFlags.AUTO_MANAGED)
            pauseAfterMetadataHashes.add(plan.infoHash)
            pausedCount++
            log("恢复：只解析任务且缺元数据 → 先放开拉元数据，元数据到位后再收成 upload_mode")
          }
        } else if (plan.pauseAfterAdd && hasMeta) {
          h.pause()
          h.unsetFlags(TorrentFlags.AUTO_MANAGED)
          pausedCount++
        } else if (plan.pauseAfterAdd) {
          // 暂停档但**元数据不在**（老 fastresume / 没带 info-dict）：暂停的种子不连 peer，
          // 元数据永远不会到 → 清单虽在屏上却点不开预览。先放它去拉元数据，
          // 拿到之后由 onMetadataReceived 再按原状态暂停回去（见 pauseAfterMetadataHashes）。
          h.resume()
          h.unsetFlags(TorrentFlags.AUTO_MANAGED)
          pauseAfterMetadataHashes.add(plan.infoHash)
          pausedCount++
          log("恢复：任务已暂停但缺元数据 → 先放开拉元数据，元数据到位后再暂停回原状态")
        } else {
          if (!hasMeta) {
            h.unsetFlags(TorrentFlags.AUTO_MANAGED)
            h.resume()
          }
          downloadingCount++
        }
      } catch (e: Throwable) {
        log("恢复暂停/续传动作异常：" + (e.message ?: e.javaClass.simpleName))
      }
      if (t.download && !plan.pauseAfterAdd && !hasMeta) {
        // 元数据还没到（无 resume）：到达后按「续传」处理，不要再暂停
        continuationHashes.add(plan.infoHash)
        waitingMeta++
      }
      // 入表（多任务）：恢复出来的任务同样进注册表 —— UI 列表、逐任务操作、缓存配额保护名单都用它
      val et =
        registerTask(
          infoHash = plan.infoHash,
          handle = h,
          saveDir = dir,
          source = t.source,
          download = t.download,
          priority = t.priority,
          state = state,
        )
      synchronized(taskLock) {
        et.result = result
        et.download = t.download
        et.selected = t.selected
        et.error = ""
      }
      if (hasMeta && et.download && !plan.pauseAfterAdd && state == STATE_DOWNLOADING) activateTask(et)
      if (currentInfoHash.isEmpty()) {
        focusTaskImpl(plan.infoHash)
        if (!hasMeta) {
          metaFetching = true
          metaTimeoutFired = false
          metaFetchStartMs = System.currentTimeMillis()
        }
      }
      restored++
      val fileCount = result?.files?.size ?: t.files.size
      val total = result?.totalSize ?: t.totalSize
      log(
        "恢复成功：${plan.infoHash.take(12)}… state=$state 文件数=$fileCount 总大小=$total " +
          "（resume=${if (plan.useResume) "命中" else if (plan.resumeBroken) "损坏" else "缺失"}，" +
          "暂停=${plan.pauseAfterAdd}）"
      )
      listener.onTaskStateChanged(plan.infoHash, et.state)
      out.add(
        RestoredTask(
          infoHash = plan.infoHash,
          name = result?.name ?: t.name,
          state = et.state,
          resumeUsed = plan.useResume,
          resumePresent = bytes != null,
          resumeBroken = plan.resumeBroken,
          files = fileCount,
          totalSize = total,
          note = plan.note,
        )
      )
    }
    val report =
      RestoreReport(
        total = tasks.size,
        restored = restored,
        failed = failed,
        resumeHits = resumeHits,
        resumeMissing = resumeMissing,
        resumeBroken = resumeBroken,
        paused = pausedCount,
        downloading = downloadingCount,
        waitingMetadata = waitingMeta,
        tasks = out,
      )
    log("启动恢复完成：" + report.summary())
    listener.onStatus("已恢复 $restored/${tasks.size} 个任务（resume 命中 $resumeHits）")
    publishActivity()
    return report
  }

  // ---------------------------------------------------------------- 任务注册表（多任务）

  /** 临时任务键（磁力链里没有 btih 时；不落盘——持久化要求合法 info_hash）。 */
  private fun tempTaskKey(): String = "tmp-" + taskSeq.incrementAndGet()

  /** 登记任务（幂等：同键已存在则只补句柄/目录）。 */
  private fun registerTask(
    infoHash: String,
    handle: TorrentHandle?,
    saveDir: File?,
    source: String,
    download: Boolean,
    priority: Int,
    state: String,
  ): EngineTask =
    synchronized(taskLock) {
      val existing = taskMap[infoHash]
      if (existing != null) {
        if (handle != null) existing.handle = handle
        if (saveDir != null) existing.saveDir = saveDir
        if (source.isNotEmpty()) existing.source = source
        return@synchronized existing
      }
      val t =
        EngineTask(
          infoHash = infoHash,
          order = taskSeq.getAndIncrement(),
          source = source,
          saveDir = saveDir,
          state = state,
          priority = clampTaskPriority(priority),
          download = download,
        )
      t.handle = handle
      if (state == STATE_META_FETCH) t.metaStartedMs = System.currentTimeMillis()
      taskMap[infoHash] = t
      log("任务登记：${infoHash.take(12)}… state=$state download=$download 共 ${taskMap.size} 个任务")
      t
    }

  /** 按 info_hash 取任务（键归一化；找不到返回 null）。 */
  private fun taskOf(infoHash: String): EngineTask? {
    val key = infoHash.trim().lowercase()
    if (key.isEmpty()) return null
    return synchronized(taskLock) { taskMap[key] ?: taskAliases[key]?.let { taskMap[it] } }
  }

  /** 公开：某任务是否有清单（UI 取清单用）。 */
  fun taskState(infoHash: String): String? = synchronized(taskLock) { taskOf(infoHash)?.state }

  fun taskResult(infoHash: String): ParseResult? = taskOf(infoHash)?.result

  /** 公开：某任务是否下载型（转正/预览过）。 */
  fun isDownloadTask(infoHash: String): Boolean = taskOf(infoHash)?.download == true

  /**
   * 「继续」之后该显示什么状态（**引擎侧真值**；VM 与引擎共用同一判据 [stateAfterResume]）。
   *
   * 为什么要暴露它：记录的 `selected` 是「全选」的显示默认值，拿它判「有没有选中要下载的
   * 文件」会把**仅解析任务**误判成下载任务（J-01 的残留：引擎保持 PAUSED、VM 却先写成
   * DOWNLOADING 再被快照纠正）。真值只在引擎的任务对象上。
   */
  fun resumeStateFor(infoHash: String): String {
    val t = taskOf(infoHash) ?: return STATE_PAUSED
    if (t.result == null) return STATE_META_FETCH
    return stateAfterResume(t.download, t.selected)
  }

  /** 公开：某任务当前落盘目录（无记录返回 null）。 */
  fun taskSaveDir(infoHash: String): File? = taskOf(infoHash)?.saveDir

  /**
   * **缓存配额的保护名单**：当前活跃任务的落盘目录。
   *
   * 每调用一次取一次**当下**快照（配额侧在每次删除前再调一次，防陈旧快照误删）。
   */
  fun activeTaskDirs(): Set<String> =
    synchronized(taskLock) { taskMap.values.mapNotNull { it.saveDir?.path }.toSet() }

  /** 按候选哈希找已登记任务（含别名；都没命中返回 null）。 */
  private fun resolveTaskKey(candidates: List<String>): String? =
    synchronized(taskLock) {
      for (c in candidates) {
        val k = c.trim().lowercase()
        if (k.isEmpty()) continue
        if (taskMap.containsKey(k)) return@synchronized k
        val alias = taskAliases[k]
        if (alias != null && taskMap.containsKey(alias)) return@synchronized alias
      }
      null
    }

  /**
   * 告警里的句柄 → 已登记任务键（找不到返回 ""）。
   *
   * 只在告警回调内读 `info_hash`（非持有视图的只读访问是安全的），绝不把句柄放出去。
   */
  private fun taskKeyOfAlertHandle(h: TorrentHandle?): String {
    if (h == null) return ""
    return try {
      if (!h.isValid()) return ""
      val self = h.infoHash()?.toString()?.trim()?.lowercase().orEmpty()
      resolveTaskKey(listOf(self)) ?: ""
    } catch (e: Throwable) {
      log("告警任务反查异常：" + (e.message ?: e.javaClass.simpleName))
      ""
    }
  }

  /** 登记句柄自报哈希的别名（混合种子的 v2 截断哈希 / 非主键 v1）→ 告警能路由回正确任务。 */
  private fun registerHandleAliases(task: EngineTask, h: TorrentHandle) {
    try {
      if (!isHandleUsable(h)) return
      val self = h.infoHash()?.toString()?.trim()?.lowercase().orEmpty()
      if (self.isNotEmpty() && self != task.infoHash) {
        synchronized(taskLock) { taskAliases[self] = task.infoHash }
        log("登记哈希别名：${self.take(12)}… → ${task.infoHash.take(12)}…")
      }
      val ti =
        try {
          h.torrentFile()
        } catch (e: Throwable) {
          null
        }
      val ihs = ti?.infoHashes() ?: return
      if (ihs.hasV1()) {
        val v1 = ihs.getV1()?.toString()?.trim()?.lowercase().orEmpty()
        if (v1.isNotEmpty() && v1 != task.infoHash) synchronized(taskLock) { taskAliases[v1] = task.infoHash }
      }
    } catch (e: Throwable) {
      log("登记哈希别名异常：" + (e.message ?: e.javaClass.simpleName))
    }
  }

  /**
   * 元数据到达时的任务归属：优先命中已登记任务；未登记则**补建**（临时键 → 真实哈希的升级路径）。
   */
  private fun taskForUpdate(
    infoHash: String,
    handle: TorrentHandle,
    result: ParseResult,
    fallbackDir: File,
  ): EngineTask =
    synchronized(taskLock) {
      val existing = taskMap[infoHash]
      if (existing != null) {
        existing.handle = handle
        existing.result = result
        if (existing.saveDir == null) existing.saveDir = fallbackDir
        return@synchronized existing
      }
      val dir = cacheRoot?.let { previewDirFor(it, infoHash) } ?: fallbackDir
      val t =
        EngineTask(
          infoHash = infoHash,
          order = taskSeq.getAndIncrement(),
          saveDir = dir,
          state = STATE_META_FETCH,
          priority = 0,
          download = false,
        )
      t.handle = handle
      t.result = result
      // 临时键（磁力链无 btih）升级为真实哈希：把旧条目摘掉，避免同一任务两份记录
      val stale = currentInfoHash.trim().lowercase()
      if (stale.isNotEmpty() && stale != infoHash && !isResumeKey(stale) && taskMap.containsKey(stale)) {
        taskMap.remove(stale)
        log("任务键升级：$stale → ${infoHash.take(12)}…（临时键已摘除）")
      }
      taskMap[infoHash] = t
      log("任务补建（元数据到达时未在注册表）：${infoHash.take(12)}… → ${dir.path}")
      t
    }

  /** 把焦点别名（currentHandle/currentResult/saveDir/currentInfoHash）指向某任务。 */
  private fun applyFocusAliases(t: EngineTask) {
    currentInfoHash = t.infoHash
    currentHandle = t.handle
    currentResult = t.result
    saveDir = t.saveDir
  }

  /** 公开：把某任务设为「当前」（UI 点行 → 展示它的清单/预览它）。 */
  fun focusTask(infoHash: String): Boolean = focusTaskImpl(infoHash)

  private fun focusTaskImpl(infoHash: String): Boolean {
    val t = taskOf(infoHash) ?: return false
    if (t.infoHash != currentInfoHash) {
      // 切换焦点 = 停掉当前预览（同一时刻只播一个）
      try {
        if (scheduler.active) {
          val prev = taskOf(currentInfoHash)
          val keep = prev != null && prev.download && prev.state == STATE_DOWNLOADING
          scheduler.stop(releaseOnly = keep)
          if (keep && prev != null) activateTask(prev)
        }
      } catch (e: Throwable) {
        log("焦点切换停预览异常：" + (e.message ?: e.javaClass.simpleName))
      }
      previewFile = null
    }
    applyFocusAliases(t)
    log("焦点任务：${t.infoHash.take(12)}…（state=${t.state} download=${t.download}）")
    return true
  }

  /** 全任务快照（键序 = 创建序；UI 任务列表直接用；句柄访问全部先过 isValid）。 */
  fun taskSnapshots(): List<TaskSnapshot> {
    val list: List<EngineTask> = synchronized(taskLock) { taskMap.values.sortedBy { it.order } }
    val running = isRunning()
    val out = ArrayList<TaskSnapshot>(list.size)
    for (t in list) {
      var downloaded = 0L
      var rate = 0
      var peers = 0
      var finished = false
      var progress: LongArray? = null
      val h = t.handle
      if (h != null && running && isHandleUsable(h)) {
        try {
          val st = h.status()
          rate = st.downloadRate() / 1024
          peers = st.numPeers()
          finished = st.isFinished() || st.isSeeding()
        } catch (e: Throwable) {
          log("任务状态读取异常（${t.infoHash.take(12)}…）：" + (e.message ?: e.javaClass.simpleName))
        }
        try {
          // **已下载字节**（显示口径）= fileProgress 求和；与磁盘占用（配额口径）不可互换
          progress = h.fileProgress()
          downloaded = downloadedBytes(progress)
        } catch (e: Throwable) {
          log("任务已下载字节读取异常（${t.infoHash.take(12)}…）：" + (e.message ?: e.javaClass.simpleName))
        }
      }
      // 百分比的**分母**（选中文件字节；J-01/C-02）：仅解析任务没有任何选中文件 → 0，
      // 于是 progress 不可知、也不会被判完成（见 isTaskCompleted 的注释）
      val selBytes = selectedBytes(t.result, t.selected, t.download)
      // 完成判定的**分子**（2026-09-15 复审补）：只算「选中集合」里已落盘的字节，与分母同源。
      // 关键：`finished` 是 libtorrent 的「wanted 集合」口径，预览暂停 / hold 档停止会把文件
      // 优先级全置 0 → wanted = 0 → `isFinished()` 虚真。必须再要求「选中文件真的都到了」。
      val doneBytes = pickedDoneBytes(t.result, t.selected, t.download, progress)
      val state =
        if (isTaskCompleted(finished, t.download, selBytes, doneBytes) && t.state == STATE_DOWNLOADING) STATE_COMPLETED
        else t.state
      if (state != t.state && state == STATE_COMPLETED) {
        synchronized(taskLock) {
          t.state = STATE_COMPLETED
          t.error = ""
        }
        // C12（对齐桌面 core/resolver.py:355-383 `on_download_finished` 的 D3 语义）：
        // 完成默认**自动停止做种**——pause 句柄 + 撤 auto_managed（桌面 seed=False 分支
        // `handle.pause(); handle.unset_flags(auto_managed)`）。旧实现只改内存状态，
        // 句柄继续做种/announce 占上行与电量。安卓无 seed_after_complete 设置入口，
        // 桌面该设置默认 False = 两端基线语义一致，这里恒走「完成后停止」。
        // （桌面 seed=True 分支 = SEEDING + resume；安卓如需做种属新特性，另行裁决。）
        val hc = t.handle
        if (hc != null && isHandleUsable(hc)) {
          try {
            hc.pause()
            hc.unsetFlags(TorrentFlags.AUTO_MANAGED)
          } catch (e: Throwable) {
            log("完成后自动停止异常（${t.infoHash.take(12)}…）：" + (e.message ?: e.javaClass.simpleName))
          }
        }
        // 桌面完成路径同样落盘 + 请求 fastresume（清单落盘由 VM 的状态变化回调完成）
        requestResumeDataFor(t, "任务完成")
        log("任务完成：${t.infoHash.take(12)}…（下载 $downloaded 字节 / 选中 $selBytes 字节 / 选中已落 $doneBytes 字节；已按 D3 自动停止做种）")
        listener.onTaskStateChanged(t.infoHash, STATE_COMPLETED)
      } else if (finished && !isTaskCompleted(finished, t.download, selBytes, doneBytes) && t.state == STATE_DOWNLOADING) {
        // 虚真 finished 的留痕（原来这类情况会直接误判完成，现在只记一行日志）
        log(
          "完成判定否决（wanted 虚真？）：${t.infoHash.take(12)}…" +
            "（libtorrent finished=true / download=${t.download} / 选中 $selBytes / 选中已落 $doneBytes）",
        )
      }
      out.add(
        TaskSnapshot(
          infoHash = t.infoHash,
          name = t.name,
          state = state,
          totalSize = t.totalSize,
          downloadedBytes = downloaded,
          rateKbps = rate,
          peers = peers,
          priority = t.priority,
          download = t.download,
          savePath = t.saveDir?.path ?: "",
          error = t.error,
          files = t.result?.files?.size ?: 0,
          selected = t.selected,
          hasMetadata = t.result != null,
          seed = finished,
          selectedBytes = selBytes,
        )
      )
    }
    return out
  }

  // ---------------------------------------------------------------- 任务操作（对齐桌面 taskops）

  /**
   * 暂停任务（桌面 `pause_task`：`pause` + 撤 `auto_managed`）。
   *
   * 若该任务正在预览，同时把预览调度器冻结（缓冲读数不再增长，「继续」可原地恢复）。
   */
  fun pauseTask(infoHash: String): Boolean {
    val t = taskOf(infoHash) ?: return false
    val h = t.handle
    if (h == null || !isHandleUsable(h)) {
      log("暂停任务中止：句柄不可用（${t.infoHash.take(12)}…）")
      return false
    }
    try {
      h.pause()
      h.unsetFlags(TorrentFlags.AUTO_MANAGED)
    } catch (e: Throwable) {
      log("暂停任务异常（${t.infoHash.take(12)}…）：" + (e.message ?: e.javaClass.simpleName))
    }
    synchronized(taskLock) {
      t.state = STATE_PAUSED
      t.error = ""
    }
    if (t.infoHash == currentInfoHash) {
      try {
        if (scheduler.active && !scheduler.paused) scheduler.pause()
      } catch (e: Throwable) {
        log("暂停任务时冻结预览异常：" + (e.message ?: e.javaClass.simpleName))
      }
    }
    requestResumeDataFor(t, "暂停任务")
    listener.onTaskStateChanged(t.infoHash, STATE_PAUSED)
    publishActivity()
    return true
  }

  /** 继续任务（桌面 `resume_task`：清 error、按有无元数据定状态、重新激活下载）。 */
  fun resumeTask(infoHash: String): Boolean {
    val t = taskOf(infoHash) ?: return false
    val h = t.handle
    if (h == null || !isHandleUsable(h)) {
      log("继续任务中止：句柄不可用（${t.infoHash.take(12)}…）")
      return false
    }
    val hasMeta = t.result != null
    // **J-01**：仅解析任务（没有选中任何文件、文件优先级全 0）点「继续」不得进入
    // DOWNLOADING —— 那会让下一拍快照直接把它判成 COMPLETED（libtorrent 对 want 0 的
    // 种子 isFinished() 恒真），用户看到「已下载 0 B（100%）」。
    val nextState = if (!hasMeta) STATE_META_FETCH else stateAfterResume(t.download, t.selected)
    synchronized(taskLock) {
      t.error = ""
      t.state = nextState
      t.metaStartedMs = if (hasMeta) 0L else System.currentTimeMillis()
    }
    if (!hasMeta) {
      try {
        h.resume()
        h.unsetFlags(TorrentFlags.AUTO_MANAGED)
      } catch (e: Throwable) {
        log("继续任务（等元数据）异常：" + (e.message ?: e.javaClass.simpleName))
      }
    } else if (t.download) {
      if (!activateTask(t)) return false
    } else {
      // 「只解析」任务点继续 = 重新放开去拉元数据/保持只读（不下载本体）
      try {
        h.resume()
      } catch (e: Throwable) {
        log("继续只解析任务异常：" + (e.message ?: e.javaClass.simpleName))
      }
      log("继续任务：仅解析任务（未选择要下载的文件）→ 保持 ${STATE_PAUSED}，不进入下载态")
      listener.onStatus(PARSE_ONLY_NO_SELECTION_NOTE)
    }
    if (t.infoHash == currentInfoHash) {
      try {
        if (scheduler.active && scheduler.paused) {
          val ok = scheduler.resume(TorrentHandleOps(h))
          if (ok) previewFile = scheduler.previewFile
          log("继续任务：预览调度器已恢复=$ok")
        }
      } catch (e: Throwable) {
        log("继续任务重放预览异常：" + (e.message ?: e.javaClass.simpleName))
      }
    }
    requestResumeDataFor(t, "继续任务")
    listener.onTaskStateChanged(t.infoHash, nextState)
    publishActivity()
    return true
  }

  /** 设置任务优先级（0..3；值域外**拒绝**，不改变现状——桌面 `set_priority` 同款）。 */
  fun setTaskPriority(infoHash: String, priority: Int): Boolean {
    val t = taskOf(infoHash) ?: return false
    if (!isValidTaskPriority(priority)) {
      log("优先级设置忽略：$priority（值域 0..3）")
      return false
    }
    synchronized(taskLock) { t.priority = priority }
    applyQueueOrder()
    val h = t.handle
    if (h != null && isHandleUsable(h)) {
      try {
        if (t.priority > 0) h.setFlags(TorrentFlags.AUTO_MANAGED)
      } catch (e: Throwable) {
        log("优先级联动 auto_managed 异常：" + (e.message ?: e.javaClass.simpleName))
      }
    }
    log("任务优先级：${t.infoHash.take(12)}… = $priority（libtorrent 权重 ${ltPriority(priority)}）")
    listener.onTaskStateChanged(t.infoHash, t.state)
    return true
  }

  /** 把优先级下发给会话：高优先 → 队列靠前（配合 `active_downloads` 限制并发）。 */
  private fun applyQueueOrder() {
    val entries: List<Pair<String, Int>>
    val byKey: Map<String, EngineTask>
    synchronized(taskLock) {
      entries = taskMap.values.map { it.infoHash to it.priority }
      byKey = LinkedHashMap(taskMap)
    }
    if (entries.isEmpty()) return
    val order = priorityQueueOrder(entries)
    order.forEachIndexed { pos, key ->
      val t = byKey[key] ?: return@forEachIndexed
      val h = t.handle ?: return@forEachIndexed
      if (!isHandleUsable(h)) return@forEachIndexed
      try {
        // libtorrent 2.1 用「队列位置」表达优先级（torrent_priority 已无对应 API，见 data/TaskOps.kt 头注释）
        h.swig().queue_position_set_ex(pos)
      } catch (e: Throwable) {
        log("设置队列位置异常（${key.take(12)}… p$pos）：" + (e.message ?: e.javaClass.simpleName))
      }
    }
    log("优先级已下发（高优先在前）：" + order.joinToString(",") { it.take(8) + "@" + (byKey[it]?.priority ?: 0) })
  }

  /**
   * **转正**：把任务目录 `.preview/<ih>` 转成 `<cache>/downloads/<ih>` 并继续下载该文件
   * （桌面 D10「沿用已下载分块、零额外下载」+ 本任务书的落盘要求）。
   *
   * 步骤：保留预览 → `moveStorage`（异步，落盘由 libtorrent 搬）→ 解 upload_mode →
   * 按选中文件置优先级 → auto_managed → resume。搬运完成有 `storage_moved_alert` 回执。
   */
  fun promoteTask(infoHash: String, selectedFiles: List<String>? = null): Boolean {
    val t = taskOf(infoHash) ?: return false
    val root = cacheRoot
    if (root == null) {
      log("转正中止：缓存根未知")
      return false
    }
    val plan = planPromote(t.infoHash, root, t.saveDir?.path ?: "")
    if (!plan.valid) {
      log("转正中止：${plan.error}")
      listener.onStatus(plan.error)
      return false
    }
    val h = t.handle
    if (h == null || !isHandleUsable(h)) {
      log("转正中止：句柄不可用（${t.infoHash.take(12)}…）")
      listener.onStatus("转正失败：句柄不可用（任务可能已被移除）")
      return false
    }
    val toDir = plan.toDir!!
    val selected =
      (selectedFiles ?: t.selected).ifEmpty { t.result?.viewFiles?.map { it.path } ?: emptyList() }
    if (!toDir.exists() && !toDir.mkdirs()) {
      log("转正中止：无法创建下载目录 ${toDir.path}")
      listener.onStatus("转正失败：无法创建目录 ${toDir.path}")
      return false
    }
    val streaming = t.infoHash == currentInfoHash && scheduler.active && !scheduler.released && previewFile?.isVideo == true
    try {
      if (!plan.alreadyPromoted) {
        val move = PendingMove(t, plan.fromDir, toDir)
        if (pendingMoves.putIfAbsent(t.infoHash, move) != null) return false
        if (!streaming) h.pause()
        h.moveStorage(toDir.path)
        log("转正：moveStorage 已下发 ${plan.fromDir?.path} → ${toDir.path}（异步搬运，等 storage_moved 告警）")
      } else {
        log("转正：任务已在 downloads/（幂等，不重复搬运）")
      }
    } catch (e: Throwable) {
      pendingMoves.remove(t.infoHash)
      log("转正失败（moveStorage 异常）：" + (e.message ?: e.javaClass.simpleName))
      listener.onStatus("转正失败：" + (e.message ?: e.javaClass.simpleName))
      return false
    }
    synchronized(taskLock) {
      t.download = true
      if (plan.alreadyPromoted) t.saveDir = toDir
      t.selected = selected
      t.state = STATE_DOWNLOADING
      t.error = ""
    }
    // 继续下载「该文件」（selected 为空 = 全部非 pad 文件）
    val activeSelection = if (streaming) selected + listOfNotNull(previewFile?.path) else selected
    if (streaming && scheduler.paused) scheduler.resume()
    if (!activateTask(t, activeSelection)) return false
    if (streaming) {
      previewFile?.let { video -> subtitleIndices(video).forEach { TorrentHandleOps(h).setFilePriority(it, Priority.TOP_PRIORITY) } }
    }
    requestResumeDataFor(t, "转正")
    listener.onTaskStateChanged(t.infoHash, STATE_DOWNLOADING)
    listener.onStatus("已启动下载：数据目录 → ${toDir.path}（继续下载 ${selected.size} 个文件）")
    publishActivity()
    return true
  }

  /** 让任务真正开始下载（桌面 `activate_download`：解 upload_mode → 按 selected 置文件优先级 → auto_managed → resume）。 */
  private fun activateTask(t: EngineTask, selected: List<String>? = null): Boolean {
    val h = t.handle
    if (h == null || !isHandleUsable(h)) {
      log("激活任务中止：句柄不可用（${t.infoHash.take(12)}…）")
      return false
    }
    try {
      h.unsetFlags(TorrentFlags.UPLOAD_MODE)
      h.setFlags(TorrentFlags.AUTO_MANAGED)
      val sel = (selected ?: t.selected).toSet()
      val ti = h.torrentFile()
      if (ti != null) {
        val n = ti.numFiles()
        if (n > 0) {
          val prio = Priority.array(Priority.IGNORE, n)
          val pathByIdx = HashMap<Int, String>()
          t.result?.files?.forEach { f -> pathByIdx[f.index] = f.path }
          for (i in 0 until n) {
            val p = pathByIdx[i]
            // selected 为空 = 全选（桌面 `not selected or f.path in selected` 的同一判式）
            if (sel.isEmpty() || (p != null && p in sel)) prio[i] = Priority.DEFAULT
          }
          if (prio.all { it == Priority.IGNORE }) {
            h.unsetFlags(TorrentFlags.AUTO_MANAGED)
            h.pause()
            t.state = STATE_FAILED
            t.error = "所选文件与种子不匹配，请重新选择"
            log(t.error)
            listener.onTaskStateChanged(t.infoHash, STATE_FAILED)
            listener.onStatus(t.error)
            return false
          }
          h.prioritizeFiles(prio)
        }
      }
      if (t.priority > 0) applyQueueOrder()
      h.resume()
      log("任务已激活：${t.infoHash.take(12)}… 选中 ${sel.size} 个文件（selected 空 = 全选）")
      return true
    } catch (e: Throwable) {
      log("激活任务异常（${t.infoHash.take(12)}…）：" + (e.message ?: e.javaClass.simpleName))
      t.state = STATE_FAILED
      t.error = "激活下载失败"
      listener.onTaskStateChanged(t.infoHash, STATE_FAILED)
      return false
    }
  }

  /**
   * **移除任务**（桌面 `remove_task`）：断句柄（可选连带删文件）→ 摘注册表 →
   * `deleteData=true` 时删除落盘目录。
   *
   * **删数据必须过守卫**（`data/planRemoveTask`）：目录要在受管根内**且**目录名 == info_hash；
   * 守卫拒绝时数据一律保留——绝不删到用户其它数据。
   */
  fun removeTask(infoHash: String, deleteData: Boolean = false): Boolean {
    val t = taskOf(infoHash) ?: return false
    val root = cacheRoot
    val plan = planRemoveTask(t.infoHash, t.saveDir?.path ?: "", root ?: File("."), deleteData)
    if (plan.rejected) {
      log("移除任务：守卫拒绝删数据 → ${plan.error}")
      listener.onStatus("已移除任务记录，但**拒绝删除**数据目录：" + plan.error)
    }
    if (t.infoHash == currentInfoHash) {
      try {
        if (scheduler.active) scheduler.stop()
      } catch (e: Throwable) {
        log("移除任务停预览异常：" + (e.message ?: e.javaClass.simpleName))
      }
      previewFile = null
    }
    val h = t.handle
    if (h != null && isRunning() && isHandleUsable(h)) {
      try {
        val ses = SessionHandle(manager.swig())
        if (plan.deleteData) {
          ses.removeTorrent(h, SessionHandle.DELETE_FILES)
        } else {
          ses.removeTorrent(h)
        }
      } catch (e: Throwable) {
        log("移除任务断句柄异常（已忽略）：" + (e.message ?: e.javaClass.simpleName))
      }
    }
    val outcome = if (root != null) applyRemoveTask(plan, root) else RemoveOutcome(note = plan.note)
    synchronized(taskLock) {
      pendingMoves.remove(t.infoHash)
      taskMap.remove(t.infoHash)
      taskAliases.entries.removeAll { it.value == t.infoHash }
    }
    if (currentInfoHash == t.infoHash) {
      currentInfoHash = ""
      currentHandle = null
      currentResult = null
      saveDir = null
      previewFile = null
      metaFetching = false
    } else {
      applyFocusAliasesToCurrentOrClear()
    }
    log(
      "移除任务：${t.infoHash.take(12)}…（删数据=${plan.deleteData} 结果=${outcome.dataDeleted}，" +
        "守卫拒绝=${plan.rejected}，resume 删除=${outcome.resumeDeleted}）${plan.note}"
    )
    listener.onTaskStateChanged(t.infoHash, STATE_DELETED)
    listener.onStatus(
      "已移除任务（${if (plan.deleteData) "数据已删除" else if (plan.rejected) "数据保留：守卫拒绝删除" else "数据保留"}）"
    )
    publishActivity()
    return true
  }

  /** 焦点任务被摘除后，把别名指向剩余的第一个任务（或清空）。 */
  private fun applyFocusAliasesToCurrentOrClear() {
    val next = synchronized(taskLock) { taskMap.values.minByOrNull { it.order } }
    if (next == null) {
      currentInfoHash = ""
      currentHandle = null
      currentResult = null
      saveDir = null
    } else if (taskOf(currentInfoHash) == null) {
      applyFocusAliases(next)
      log("焦点任务已摘除：焦点顺延到 ${next.infoHash.take(12)}…")
    }
  }

  /** 按任务请求 fastresume（多任务：不再假设「当前焦点就是它」）。 */
  private fun requestResumeDataFor(t: EngineTask, reason: String) {
    // C44（对齐桌面 core/persist.py:225-227）：仅「下载型且元数据（result）就绪」的任务才值得
    // 写 fastresume——仅解析任务没有下载进度，落了也只是 .resume 杂物、无续传价值。
    if (!t.download || t.result == null) return
    val h = t.handle ?: return
    if (!isResumeKey(t.infoHash)) return
    if (!isHandleUsable(h)) return
    try {
      h.setFlags(TorrentFlags.NEED_SAVE_RESUME)
      h.saveResumeData(TorrentHandle.SAVE_INFO_DICT.or_(TorrentHandle.FLUSH_DISK_CACHE))
      log("已请求 fastresume（${reason.ifEmpty { "-" }}）：${t.infoHash.take(12)}…（含 info-dict）")
    } catch (e: Throwable) {
      log("请求 fastresume 异常（$reason）：" + (e.message ?: e.javaClass.simpleName))
    }
  }

  // ---------------------------------------------------------------- 预览

  /** 当前预览文件所在目录（流服务根目录）。 */
  fun previewRoot(): File? = saveDir

  private fun subtitleIndices(file: TorrentFile) =
    findMatchingSubtitles(file, currentResult?.files.orEmpty()).map { it.index }

  fun prewarmNextEpisode(nextFile: TorrentFile): Boolean =
    scheduler.active && scheduler.prewarm(nextFile)

  /** 开始预览某个文件（只下这一个文件的分块；尾部 moov 优先 + 顺序 + 递增 deadline）。 */
  fun beginPreview(file: TorrentFile): Boolean {
    val h = currentHandle ?: return false
    if (!isHandleUsable(h)) {
      log("预览中止：句柄失效")
      currentHandle = null
      listener.onMetadataError(HANDLE_INVALID_TEXT)
      return false
    }
    return try {
      scheduler.begin(TorrentHandleOps(h), file, subtitleIndices(file))
      markPreviewTarget(file)
      listener.onStatus("预览开始：${file.name}")
      true
    } catch (e: Throwable) {
      log("预览启动失败：" + (e.message ?: e.javaClass.simpleName))
      listener.onStatus("预览启动失败：" + (e.message ?: e.javaClass.simpleName))
      false
    }
  }

  /**
   * **切换预览目标**（画廊翻页 / 点开下一张图时用；A 项的入口）。
   *
   * 与 [beginPreview] 的区别只有一条：换目标时**先清旧预约再重建窗口**
   * （[PreviewScheduler.switchTarget]），同目标幂等。图片与视频共用这一条路径——
   * `beginPreview` 本来就与文件类型无关（调度器只按分块窗口干活），所以图片走
   * 「单文件优先 + 按需补拉」的现成路径，不需要第二套下载逻辑。
   *
   * @return false = 没有可用句柄/切换失败（调用方保留旧目标，不当作已切换）
   */
  fun switchPreviewTarget(file: TorrentFile): Boolean {
    val h = currentHandle ?: return false
    if (!isHandleUsable(h)) {
      log("切换预览目标中止：句柄失效")
      currentHandle = null
      listener.onMetadataError(HANDLE_INVALID_TEXT)
      return false
    }
    return try {
      val ok = scheduler.switchTarget(TorrentHandleOps(h), file, subtitleIndices(file))
      if (!ok) {
        log("切换预览目标失败：调度器拒绝（句柄不可用）")
        listener.onStatus("切换预览目标失败：句柄不可用")
        return false
      }
      markPreviewTarget(file)
      listener.onStatus("预览目标已切换：${file.name}")
      true
    } catch (e: Throwable) {
      log("切换预览目标失败：" + (e.message ?: e.javaClass.simpleName))
      listener.onStatus("切换预览目标失败：" + (e.message ?: e.javaClass.simpleName))
      false
    }
  }

  /**
   * 预览目标的固定善后：记录当前文件 → 任务转下载型并记住选中文件（转正/重启续传都靠它）
   * → 请求 fastresume → 发布活动态。[beginPreview] / [switchPreviewTarget] 共用。
   */
  private fun markPreviewTarget(file: TorrentFile) {
    previewFile = file
    val t = taskOf(currentInfoHash)
    if (t != null) {
      synchronized(taskLock) {
        t.selectPreview(file.path)
      }
      requestResumeDataFor(t, "预览开始")
    } else {
      requestResumeData("预览开始")
    }
    publishActivity()
  }

  /** 当前预览目标在清单里的文件下标（无预览任务 → -1）。 */
  fun previewFileIndex(): Int = previewFile?.index ?: -1

  /**
   * **重试前催数据**（C23，对齐桌面 `scheduler.rearm` + `stream_host.on_stream_failed→rearm`）：
   * 开播门控超时后用户点「重试」时，无条件重刷尾窗 + 播放位置窗口，
   * 避免慢链路上重试首轮因「窗口看起来充裕、tick 防抖不补窗」再次超时。
   */
  fun rearmPreview() {
    try {
      if (scheduler.active) scheduler.rearm()
    } catch (e: Throwable) {
      log("预览 rearm 异常：" + (e.message ?: e.javaClass.simpleName))
    }
  }

  /**
   * **当前预览文件的下载读数**（A 项要的「该文件的下载进度」）。
   *
   * 口径 = 桌面 `status["file_progress"][f.index]`：只管**这一个文件**已下多少字节；
   * 无预览任务 / 无句柄 / 会话已停 一律返回 null（UI 据此显示「未开始」而不是 0%）。
   */
  fun previewFileReading(): FileDownloadReading? {
    val f = previewFile ?: return null
    val h = currentHandle ?: return null
    if (!isRunning() || !isHandleUsable(h)) return null
    return try {
      val fp = h.fileProgress()
      val got = if (f.index in fp.indices) fp[f.index] else 0L
      FileDownloadReading(f.index, f.name, f.size, got)
    } catch (e: Throwable) {
      log("预览文件读数异常：" + (e.message ?: e.javaClass.simpleName))
      null
    }
  }

  /** **当前预览文件是否下载完成**（A 项要的判定；桌面 `progress[idx] >= f.size`）。 */
  fun previewFileComplete(): Boolean = previewFileReading()?.complete == true

  /**
   * 当前任务各文件的下载读数（键 = 文件下标；无句柄/无清单 → 空表）。
   *
   * 画廊网格按它给每张图算进度（未下载的显示占位 + 进度），不必为每张图单独问句柄。
   */
  fun fileReadings(): List<FileDownloadReading> {
    val res = currentResult ?: return emptyList()
    val h = currentHandle ?: return emptyList()
    if (!isRunning() || !isHandleUsable(h)) return emptyList()
    return try {
      val fp = h.fileProgress()
      res.files.map { f ->
        FileDownloadReading(f.index, f.name, f.size, if (f.index in fp.indices) fp[f.index] else 0L)
      }
    } catch (e: Throwable) {
      log("文件读数批量读取异常：" + (e.message ?: e.javaClass.simpleName))
      emptyList()
    }
  }

  /**
   * 暂停预览（**hold 档语义**）：清 deadline + 文件优先级全 0 + 撤 AUTO_MANAGED + pause。
   *
   * 逐条对齐桌面 `core/scheduler.py:stop(release_only=False)` 的句柄动作；
   * 与桌面全量 stop 的唯一区别是**保留句柄/文件与进度查询**——暂停后缓冲读数应当
   * 冻结（而不是掉回 0：数据其实一点没少），[resumePreview] 才能原地继续。
   *
   * @return false = 当前没有预览任务
   */
  fun pausePreview(): Boolean {
    if (!scheduler.active) {
      log("暂停预览：当前没有预览任务")
      return false
    }
    scheduler.pause()
    // 暂停点：fastresume 必须落盘（下一次启动靠它续传）
    requestResumeData("预览暂停")
    listener.onStatus("预览已暂停（缓冲不再增长；「继续」可恢复）")
    publishActivity()
    return true
  }

  /**
   * 继续预览：把 [pausePreview]（或 convert 档的释放）撤掉——重放优先级/auto_managed/resume
   * 并重建「尾部窗口 + 顺序窗口」。句柄失效时先按 info_hash 从会话重取自有副本。
   *
   * @return true = 已重新拉起（下载继续推进）
   */
  fun resumePreview(): Boolean {
    val f = previewFile
    if (f == null) {
      log("继续预览：没有可恢复的预览任务")
      return false
    }
    var h = currentHandle
    if (h == null || !isHandleUsable(h)) {
      log("继续预览：句柄不可用，尝试按 info_hash 重取自有副本")
      h = reacquireHandle(listOf(currentInfoHash))
      if (h == null) {
        listener.onMetadataError(HANDLE_INVALID_TEXT)
        return false
      }
      currentHandle = h
    }
    val ok =
      try {
        scheduler.resume(TorrentHandleOps(h))
      } catch (e: Throwable) {
        log("继续预览失败：" + (e.message ?: e.javaClass.simpleName))
        false
      }
    if (ok) requestResumeData("预览继续")
    listener.onStatus(if (ok) "预览已恢复" else "继续预览失败：调度器不可用")
    publishActivity()
    return ok
  }

  /**
   * 停止预览。**语义由 [previewCacheMode] 决定**（逐条对齐桌面
   * `core/scheduler.py:stop(release_only=…)`）：
   *
   * - `hold`：等同 [pausePreview] —— 冻结（清 deadline + 优先级全 0 + 撤 auto_managed + pause）；
   * - `convert`（默认）：只清 deadline + 还原锚点，**不 pause、不清优先级、不撤 auto_managed** ——
   *   `begin()` 置下的 file-priority 继续生效（引擎本就在全文件落盘），是否转正由调用方决定。
   */
  fun stopPreview() {
    if (cacheMode == PREVIEW_CACHE_HOLD) {
      log("停止预览（hold 档）：冻结暂停")
      pausePreview()
      return
    }
    log("停止预览（convert 档）：只清 deadline / 还原锚点，不 pause、不清优先级")
    try {
      scheduler.stop(releaseOnly = true)
    } catch (e: Throwable) {
      log("停止预览异常：" + (e.message ?: e.javaClass.simpleName))
    }
    requestResumeData("停止预览")
    publishActivity()
  }

  fun setPlaybackStarted(started: Boolean, rateKbps: Int = 0) =
    scheduler.setPlaybackStarted(started, rateKbps)

  fun previewTick() {
    if (scheduler.active) scheduler.tick()
  }

  fun tailEntryReady(): Boolean = scheduler.tailEntryReady()

  fun bufferProgress(): Double = scheduler.bufferProgress()

  fun bufferedBytes(): Long = scheduler.contiguousProgress()

  fun bufferedSegments(): List<Pair<Float, Float>> = scheduler.bufferedSegments()

  fun cachePaused(): Boolean = scheduler.paused

  fun previewScrub(byteOffset: Long) {
    if (scheduler.active && !scheduler.paused) scheduler.requestRange(byteOffset, byteOffset + 2L * 1024 * 1024)
  }

  fun previewFileSize(): Long = previewFile?.size ?: 0L

  /**
   * 跳转（字节偏移，文件内相对）。
   *
   * 真正的动作在 [PreviewScheduler.seekToByte]：**必须先 `clearPieceDeadlines()`
   * 再重建窗口**——残留的旧位置 ASAP 预约会继续以最高优先级抢带宽，把已缓存区域
   * 拖卡（桌面 `scheduler.seek_to_byte` 的原注释）。暂停/释放状态下忽略跳转。
   */
  fun previewSeek(byteOffset: Long) {
    if (!scheduler.active) {
      log("跳转忽略：当前没有预览任务")
      return
    }
    scheduler.seekToByte(byteOffset)
    publishActivity()
  }

  // ---------------------------------------------------------------- 热更新（代理 / 限速 / 超时 / 缓存模式）

  /**
   * 热更新代理（无需重建会话）。映射走 [proxySettingsFor]（桌面 `core/config.py:lt_proxy_settings`
   * 的移植）：未启用代理或主机为空 → `proxy_type=none`，**且** peer/tracker 两条连接开关
   * **一起**回落 false（只重置 proxy_type 会让 tracker 继续走旧代理——历史缺陷）。
   */
  @Synchronized
  fun applyProxy(cfg: ProxyConfig, mode: String = "auto") {
    transportMode = mode
    lastProxy = cfg
    val s = sessionProxy(cfg)
    log(
      "应用代理：type=${s.proxyType} host=${s.hostname ?: "-"} port=${s.port ?: "-"} " +
        "peer=${s.peerConnections} tracker=${s.trackerConnections} 会话运行中=${isRunning()}"
    )
    if (!isRunning()) {
      listener.onStatus("代理设置已记录，将在会话启动时生效")
      return
    }
    applyProxyNow(cfg)
  }

  private fun applyProxyNow(cfg: ProxyConfig) {
    try {
      val sp = SettingsPack()
      applyProxySettings(sp, sessionProxy(cfg), lastPortMapping, transportMode)
      manager.applySettings(sp)
      val s = sessionProxy(cfg)
      val text =
        if (s.proxyType == LtProxyType.NONE) "直连（已回退代理开关）"
        else "${s.hostname}:${s.port}（peer=${s.peerConnections}）"
      listener.onStatus("代理已更新：$text")
    } catch (e: Throwable) {
      log("应用代理失败：" + (e.message ?: e.javaClass.simpleName))
      listener.onStatus("代理设置应用失败：" + (e.message ?: e.javaClass.simpleName))
    }
  }

  /**
   * 热更新 UPnP/NAT-PMP 端口映射（无需重建会话）。
   *
   * 桌面 `SessionCore.apply_port_mapping` 的 Android 落点。为什么值得做成开关
   * （诊断 D-2026-09-18）：关闭时 ① 连不上同为 NAT 后的 peer —— swarm 里无开放
   * 端口的 peer 占比很高，可连候选会一路枯竭（症状是「有 peer 但速度起不来」）；
   * ② 做种/上传时无人能连入。
   *
   * 安卓侧比桌面更需要这个开关：手机通常处于运营商 NAT 之后，用户**无法手动
   * 做端口转发**（桌面还能让用户去路由器上转发），所以客户端开关是唯一手段。
   *
   * 注 1：libtorrent 的 UPnP 是异步发现，开启后要数秒才拿到映射，期间
   * `portmap_alert` / `portmap_error_alert` 是唯一成败信号（与桌面同款语义）。
   * 注 2：蜂窝网络下路由器侧无 IGD，映射多数会失败 —— 这是**预期结果**，
   * 不影响下载本身（DHT/tracker 仍可建立出站连接）。
   */
  fun applyPortMapping(enabled: Boolean) {
    lastPortMapping = enabled
    log("应用端口映射：${portMappingSummary(enabled)} 会话运行中=${isRunning()}")
    if (!isRunning()) {
      listener.onStatus(PORT_MAPPING_PENDING_NOTE)
      return
    }
    try {
      val pm = sessionProxy(lastProxy).mapping(enabled)
      val sp = SettingsPack()
      sp.setBoolean(
        org.libtorrent4j.swig.settings_pack.bool_types.enable_upnp.swigValue(), pm.enableUpnp
      )
      sp.setBoolean(
        org.libtorrent4j.swig.settings_pack.bool_types.enable_natpmp.swigValue(), pm.enableNatpmp
      )
      manager.applySettings(sp)
      listener.onStatus(portMappingToggleNote(pm.enableUpnp))
    } catch (e: Throwable) {
      log("应用端口映射失败：" + (e.message ?: e.javaClass.simpleName))
      listener.onStatus("端口映射设置应用失败：" + (e.message ?: e.javaClass.simpleName))
    }
  }

  /**
   * 兜底 tracker 开关（HTTP/HTTPS 追加通道，见 [trackersFor]）。
   *
   * 两条路一起走（与限速 I-01 同型）：
   * 1. **加种时** —— `AddTorrentParams.setTrackers(trackersFor(lastExtraTrackers))`；
   * 2. **已在跑的任务** —— [pushTrackers] 直接把缺失条目 `addTracker` 到现有句柄。
   *
   * 第 2 条的必要性：只做第 1 条的话，用户开了开关还得把磁力链重新添加一遍才生效，
   * 现场几乎没人想得到 —— 那等于开关形同虚设。javap 复核确认
   * `torrent_handle.addTracker/trackers` 在 libtorrent4j 2.1.0-39 已绑定。
   *
   * **只做加法**：不去 `replaceTrackers`（那会连磁力链自带的 `tr=` 一起抹掉）。
   * 因此关闭开关**不会**移除已追加的条目，只影响之后新加的任务 —— 文案如实说明。
   */
  fun applyExtraTrackers(enabled: Boolean) {
    lastExtraTrackers = enabled
    val urls = merged(null, enabled)
    log("应用兜底 tracker：enabled=$enabled 目标=${urls.size} 条 会话运行中=${isRunning()}")
    if (!isRunning() || !enabled) {
      listener.onStatus(
        if (!isRunning()) {
          EXTRA_TRACKERS_PENDING_NOTE
        } else {
          extraTrackersNote(false, TrackerPushResult(0, 0))
        }
      )
      return
    }
    // 快照先于加锁：锁内只取句柄引用，swig 调用一律在锁外（并发三律）
    val handles = synchronized(taskLock) { taskMap.values.mapNotNull { it.handle } }
    val result = pushTrackers(urls, handles.map { TorrentHandleOps(it) })
    log("兜底 tracker 已下发：新增 ${result.urlsAdded} 条 / ${result.handlesTouched} 个有效句柄")
    listener.onStatus(extraTrackersNote(true, result))
  }

  /**
   * 热更新下载限速（KB/s，0 = 不限）。libtorrent 单位是**字节/秒**，配置层用 KB/s
   * （桌面 `session.apply_rate_limit` 同款换算：`kbps * 1024`，负数按 0 处理）。
   */
  fun applyRateLimit(kbps: Int) {
    val v = maxOf(0, kbps)
    lastRateLimitKbps = v
    log("应用下载限速：$v KB/s（0 = 不限）会话运行中=${isRunning()}")
    if (!isRunning()) {
      listener.onStatus("限速设置已记录，将在会话启动时生效")
      return
    }
    applyRateLimitNow(v)
  }

  /**
   * 把**当前限速**补发给注册表里的全部任务（新任务入表 / 会话重启后调用）。
   *
   * 逐任务限速存在 **torrent** 上（不是 handle），所以句柄换代（`reacquireHandle`）不受影响；
   * 但「限速设置时任务还没建号」「会话重启」这两种情况需要补发。
   */
  private fun reapplyRateLimitToTasks(): Int {
    // 快照先于加锁：锁内只取句柄引用，swig 调用一律在锁外（并发三律）
    val handles = synchronized(taskLock) { taskMap.values.mapNotNull { it.handle } }
    val applied = applyRateLimitToHandles(lastRateLimitKbps, handles.map { TorrentHandleOps(it) })
    if (handles.isNotEmpty()) log("限速补发：$applied/${handles.size} 个任务（${lastRateLimitKbps} KB/s）")
    return applied
  }

  private fun applyRateLimitNow(kbps: Int) {
    try {
      val sp = SettingsPack()
      sp.downloadRateLimit(rateLimitBytes(kbps)) // libtorrent 单位：字节/秒
      manager.applySettings(sp)
      // **逐任务再下发一次**（I-01）：会话级限速只约束远端 peer，本机/局域网/回环对端
      // 走 local_download_rate_limit（libtorrent4j 未暴露该常量），逐任务 setDownloadLimit
      // 是「对已运行的会话立即生效」能触达的那条路。
      val handles = synchronized(taskLock) { taskMap.values.mapNotNull { it.handle } }
      val applied = applyRateLimitToHandles(kbps, handles.map { TorrentHandleOps(it) })
      log("限速已下发：会话级 + 逐任务 $applied/${handles.size} 个句柄（$kbps KB/s）")
      listener.onStatus(
        if (kbps <= 0) "已取消下载限速"
        else "下载限速 $kbps KB/s（已下发到 $applied 个运行中的任务）"
      )
    } catch (e: Throwable) {
      log("应用限速失败：" + (e.message ?: e.javaClass.simpleName))
      listener.onStatus("限速设置应用失败：" + (e.message ?: e.javaClass.simpleName))
    }
  }

  /**
   * 热更新元数据获取超时（秒）。桌面 `session.start(metadata_timeout=…)` 的 Android 落点：
   * 超时判定为「资源无做种」。实际计时由本引擎在 [tick] 心跳里做
   * （<=0 视为无效输入，忽略，与桌面 `if metadata_timeout:` 的真值判断一致）。
   */
  fun applyMetadataTimeout(seconds: Int) {
    if (seconds <= 0) {
      log("元数据超时设置忽略：$seconds（<=0）")
      return
    }
    metadataTimeoutSeconds = seconds
    log("元数据超时已设为 ${seconds}s")
    listener.onStatus("元数据超时：${seconds}s")
  }

  fun metadataTimeoutSeconds(): Int = metadataTimeoutSeconds

  /**
   * 热更新预览缓存模式（值域 `convert` / `hold`，见 [normalizePreviewCacheMode]）。
   * 值域之外**忽略**本次设置并记日志（不改变现状）。
   */
  fun setPreviewCacheMode(mode: String) {
    val v = normalizePreviewCacheMode(mode)
    if (v == null) {
      log("预览缓存模式设置忽略：$mode（值域 convert/hold）")
      return
    }
    cacheMode = v
    log("预览缓存模式已设为 $v")
    listener.onStatus("预览缓存模式：$v")
  }

  fun previewCacheMode(): String = cacheMode

  // ---------------------------------------------------------------- 活动态（前台服务用）

  /** 一次受守卫的 status 读取（句柄不可用/会话停止 → null）。 */
  private fun statusReadingOrNull(): StatusReading? {
    val h = currentHandle ?: return null
    if (!isRunning() || !isHandleUsable(h)) return null
    return when (val r = readHandleStatus(TorrentHandleProbe(h))) {
      is HandleReadResult.Ok -> r.reading
      else -> null
    }
  }

  /** 当前阶段（[EngineActivity] 的 phase，见 EngineActivity.kt 的取值语义）。 */
  private fun currentPhase(): String {
    val s = scheduler
    var anyDownloading = false
    var anyMetaFetch = false
    synchronized(taskLock) {
      for (t in taskMap.values) {
        if (t.state == STATE_DOWNLOADING) anyDownloading = true
        else if (t.state == STATE_META_FETCH) anyMetaFetch = true
      }
    }
    val progress = if (s.active && s.released) statusReadingOrNull()?.progress else null
    return resolveEnginePhase(
      metaFetching = metaFetching,
      schedulerActive = s.active,
      schedulerReleased = s.released,
      schedulerPaused = s.paused,
      progress = progress,
      anyDownloading = anyDownloading,
      anyMetaFetch = anyMetaFetch,
    )
  }

  /**
   * 发布活动态（前台服务据此驻留/更新通知/持唤醒锁）。
   *
   * [note] 用于把一次性提示带进通知（如「前台服务超时」）。
   */
  private fun publishActivity(note: String = "") {
    try {
      val phase = currentPhase()
      val reading = statusReadingOrNull()
      peers = reading?.peers ?: 0
      val result = currentResult
      val f = previewFile
      val title =
        when {
          f != null -> f.name
          result != null -> result.name
          else -> currentInfoHash
        }
      val percent =
        when {
          scheduler.active && (phase == PHASE_PREVIEW || phase == PHASE_PAUSED || phase == PHASE_DOWNLOAD) ->
            (scheduler.bufferProgress() * 100.0).toInt().coerceIn(0, 100)
          phase == PHASE_DOWNLOAD ->
            ((reading?.progress ?: 0f) * 100f).toInt().coerceIn(0, 100)
          else -> 0
        }
      EngineHub.publish(
        EngineActivity(
          phase = phase,
          title = title,
          percent = percent,
          speedKbps = reading?.downloadRateKbps ?: 0,
          peers = reading?.peers ?: 0,
          note = note,
        )
      )
    } catch (e: Throwable) {
      log("活动态发布异常：" + (e.message ?: e.javaClass.simpleName))
    }
  }

  // ---------------------------------------------------------------- EngineControl（前台服务动作）

  /**
   * 心跳（前台服务每秒调用一次，UI 轮询里也会间接走到）：
   * 1. 推进预览窗口；2. 元数据超时判定；3. 刷新活动态快照；4. fastresume 周期脏写。
   */
  override fun tick() {
    try {
      if (scheduler.active) scheduler.tick()
    } catch (e: Throwable) {
      log("心跳 tick 异常：" + (e.message ?: e.javaClass.simpleName))
    }
    checkMetadataTimeout()
    sweepResumeDirty()
    publishActivity()
  }

  /**
   * fastresume **周期脏写**（C41，对齐桌面 core/session.py:816-827 `resume_sweep`）：
   * 每 [RESUME_SWEEP_INTERVAL_MS]（60s，libtorrent 建议间隔 ≥1min）给全部「下载中」
   * 任务逐个请求 save_resume_data。
   *
   * 为什么必须有：安卓此前只在事件点（暂停/继续/预览/转正/App onStop/退出）落盘——
   * 长时间连续下载中进程被杀，恢复点回退到最后一个事件，进度可丢数小时。
   * 桌面正是靠这条周期脏写保证「新」（退出 drain 只是兜底）。
   * 守卫（download/result 就绪）在 [requestResumeDataFor] 内（C44），与桌面
   * `request_resume` 的守卫同源；这里只按桌面 sweep 的「仅 DOWNLOADING」筛选。
   */
  private fun sweepResumeDirty() {
    val now = System.currentTimeMillis()
    if (lastResumeSweepMs != 0L && now - lastResumeSweepMs < RESUME_SWEEP_INTERVAL_MS) return
    lastResumeSweepMs = now
    val tasks: List<EngineTask> = synchronized(taskLock) {
      taskMap.values.filter { resumeSweepNeeded(it.download, it.state) }
    }
    for (t in tasks) {
      try {
        requestResumeDataFor(t, "周期脏写")
      } catch (e: Throwable) {
        log("周期 fastresume 异常（${t.infoHash.take(12)}…）：" + (e.message ?: e.javaClass.simpleName))
      }
    }
  }

  /**
   * 解析阶段超时判定（[applyMetadataTimeout] 的落点）：超时判定为「资源无做种」。
   *
   * **每任务独立计时**（多任务：一个任务没做种不该把别人的钟一起打掉）。焦点任务的超时
   * 额外走 [Listener.onMetadataError]（UI 的 busy 态据此收尾）。
   */
  @Synchronized
  private fun checkMetadataTimeout() {
    val limit = metadataTimeoutSeconds.toLong() * 1000L
    if (limit <= 0) return
    val now = System.currentTimeMillis()
    val timedOut = ArrayList<EngineTask>(2)
    synchronized(taskLock) {
      for (t in taskMap.values) {
        if (t.state != STATE_META_FETCH) continue
        val start = t.metaStartedMs
        if (start <= 0L) continue
        if (now - start < limit) continue
        t.metaStartedMs = 0L
        t.state = STATE_FAILED
        t.error = "获取元数据超时（${metadataTimeoutSeconds}s）· ${networkDiagnostics()}"
        timedOut.add(t)
      }
    }
    for (t in timedOut) {
      // C11（对齐桌面 core/session.py:795-802）：超时任务先 pause 句柄再上报失败——
      // 旧实现只置 FAILED 不动句柄，超时的解析任务仍在后台无限 DHT/announce 占资源。
      val h = t.handle
      if (h != null && isHandleUsable(h)) {
        try {
          h.pause()
        } catch (e: Throwable) {
          log("元数据超时 pause 句柄异常（${t.infoHash.take(12)}…）：" + (e.message ?: e.javaClass.simpleName))
        }
      }
      if (currentInfoHash == t.infoHash) metaFetching = false
      val msg = t.error
      log("元数据超时（${t.infoHash.take(12)}…）：$msg")
      listener.onTaskStateChanged(t.infoHash, STATE_FAILED)
      listener.onMetadataError(msg, t.infoHash)
    }
  }

  override fun onPauseRequest() {
    log("前台服务动作：暂停")
    if (pausePreview()) return
    val ih = currentInfoHash
    if (ih.isNotEmpty() && pauseTask(ih)) return
    listener.onStatus("当前没有可暂停的下载或预览任务")
  }

  override fun onResumeRequest() {
    log("前台服务动作：继续")
    if (resumePreview()) return
    val ih = currentInfoHash
    if (ih.isNotEmpty() && resumeTask(ih)) return
    listener.onStatus("继续失败：没有可恢复的任务或句柄已失效")
  }

  override fun onStopRequest() {
    log("前台服务动作：停止")
    if (scheduler.active) {
      stopPreview()
      listener.onStatus("已停止当前任务（模式：$cacheMode）")
      return
    }
    val active = synchronized(taskLock) {
      taskMap.values.filter { it.state == STATE_DOWNLOADING }.map { it.infoHash }
    }
    active.forEach { pauseTask(it) }
    listener.onStatus("已停止当前任务")
  }

  /**
   * 前台服务超时（Android 15+ 对 `dataSync` 有 6h/24h 上限，见 DownloadService.onTimeout）：
   * **优雅暂停任务**并把原因交给 UI/通知显示；服务随后自行退场。
   */
  override fun onTimeoutPause() {
    log("前台服务超时：优雅暂停任务")
    var pausedAny = pausePreview()
    val active = synchronized(taskLock) {
      taskMap.values.filter { it.state == STATE_DOWNLOADING }.map { it.infoHash }
    }
    for (ih in active) {
      if (pauseTask(ih)) pausedAny = true
    }
    listener.onStatus(
      if (pausedAny) "前台服务到达系统时限，下载已暂停（可在应用内继续）" else "前台服务到达系统时限，任务已转入暂停"
    )
    publishActivity(note = FGS_TIMEOUT_TEXT)
  }

  // ---------------------------------------------------------------- 流服务的可用性来源

  /** 流服务用的「分块可用性 + 按需点播」实现（找不到预览任务一律返回 null = 不可用）。 */
  fun pieceSource(): PieceSource =
    object : PieceSource {
      override fun pieceMap(diskPath: String): PieceMap? = pieceMapFor(diskPath)

      override fun onDemand(diskPath: String, start: Long, endExcl: Long) = demand(diskPath, start, endExcl)
    }

  /** 磁盘路径 → 预览文件的分块位图；路径不匹配/无预览任务时返回 null（不可用）。 */
  private fun pieceMapFor(diskPath: String): PieceMap? {
    val f = previewFile ?: return null
    val dir = saveDir ?: return null
    val pl = scheduler.previewPieceLength
    if (pl <= 0) return null
    if (!samePath(File(dir, f.path.replace('/', File.separatorChar)), File(diskPath))) return null
    val snap = scheduler.snapshot() ?: return null
    return snap.toPieceMap(f, pl)
  }

  private fun demand(diskPath: String, start: Long, endExcl: Long) {
    val f = previewFile ?: return
    val dir = saveDir ?: return
    if (!samePath(File(dir, f.path.replace('/', File.separatorChar)), File(diskPath))) return
    scheduler.requestRange(start, endExcl)
  }

  private fun samePath(a: File, b: File): Boolean =
    try {
      a.canonicalPath == b.canonicalPath
    } catch (e: Throwable) {
      a.absolutePath == b.absolutePath
    }

  // ---------------------------------------------------------------- 状态文本

  /** `isValid()` 的安全包装：**任何句柄调用前的第一道门**。 */
  private fun isHandleUsable(h: TorrentHandle): Boolean =
    try {
      h.isValid()
    } catch (e: Throwable) {
      log("句柄有效性检查异常：" + (e.message ?: e.javaClass.simpleName))
      false
    }

  /** 真实句柄 → [HandleProbe]（只在 isValid 通过后才会读 status）。 */
  private class TorrentHandleProbe(private val handle: TorrentHandle) : HandleProbe {
    override fun isValid(): Boolean = handle.isValid()

    override fun statusReading(): StatusReading {
      val st = handle.status()
      return StatusReading(st.numPeers(), st.numSeeds(), st.downloadRate() / 1024, st.progress())
    }
  }

  /**
   * 轮询一次状态（**UI 友好的结果**，不抛异常、不崩溃）：
   * 会话已停 → [PollStatus.sessionStopped]；句柄失效 → [PollStatus.handleInvalid]；
   * 其余异常 → [PollStatus.error]（进程继续活着）。
   */
  fun pollStatus(): PollStatus {
    val h = currentHandle ?: return PollStatus(line = "无任务")
    if (!isRunning()) {
      log("轮询：会话未运行（会话被停止后所有句柄失效），停止读取并报错")
      currentHandle = null
      return PollStatus(sessionStopped = true, error = "DHT 会话已停止（句柄全部失效），请重新解析")
    }
    if (!isHandleUsable(h)) {
      log("轮询：句柄失效（isValid=false）→ 停止轮询并报错（不再调用 status()）")
      currentHandle = null
      return PollStatus(handleInvalid = true, error = HANDLE_INVALID_TEXT)
    }
    return when (val r = readHandleStatus(TorrentHandleProbe(h))) {
      HandleReadResult.NoHandle -> PollStatus(line = "无任务")
      is HandleReadResult.Ok ->
        PollStatus(
          line = "peer ${r.reading.peers} / seed ${r.reading.seeds} · ${r.reading.downloadRateKbps} KB/s",
          peers = r.reading.peers,
          downloadRateKbps = r.reading.downloadRateKbps,
        )
      is HandleReadResult.Invalid -> {
        log("轮询：句柄失效（isValid=false）→ 停止轮询并报错")
        currentHandle = null
        PollStatus(handleInvalid = true, error = r.message)
      }
      is HandleReadResult.Failed -> {
        log("轮询：读取状态异常：" + r.message)
        PollStatus(error = "读取状态异常：" + r.message)
      }
    }
  }

  fun infoHash(): String = currentInfoHash

  fun result(): ParseResult? = currentResult

  private companion object {
    const val TAG = "MagnetViewer"
    /** IPv4 + IPv6 双栈监听：国内 4G/5G 与宽带 IPv6 公网直达，大幅提升 NAT 穿透与可连 Peer 数。 */
    const val LISTEN_INTERFACES = "0.0.0.0:0,[::]:0"
    const val PIECE_TICK_THROTTLE_MS = 150L
    const val MAX_METADATA_SIZE = 8 * 1024 * 1024
    const val SHA1_HEX_LEN = 40
    const val MAX_LOGGED_FILES = 8
    const val FGS_TIMEOUT_TEXT = "前台服务已到系统时限，下载已暂停"
    /** fastresume 周期脏写间隔（对齐桌面 core/session.py:39 `RESUME_SWEEP_INTERVAL=60`）。 */
    const val RESUME_SWEEP_INTERVAL_MS: Long = 60_000L

    /**
     * DHT 引导节点（逗号分隔，对齐桌面 `core/session.py::DHT_BOOTSTRAP_NODES`）。
     * libtorrent4j 默认只有 dht.libtorrent.org 一个节点；多写几个公共 router，
     * 任何一个通路由表就能起步，冗余本身即收益（受限网络里单点不可达是常态）。
     */
    const val DHT_BOOTSTRAP_NODES: String =
      "dht.libtorrent.org:25401,dht.transmissionbt.com:6881,router.bittorrent.com:6881," +
        "router.utorrent.com:6881,dht.aelitis.com:6881"
  }
}
