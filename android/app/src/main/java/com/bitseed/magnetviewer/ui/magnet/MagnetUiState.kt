package com.bitseed.magnetviewer.ui.magnet

import com.bitseed.magnetviewer.data.AppSettings
import com.bitseed.magnetviewer.data.HistoryItem
import com.bitseed.magnetviewer.engine.PARSE_ONLY_NO_SELECTION_NOTE
import com.bitseed.magnetviewer.ui.gallery.GalleryUiState

/** 一次性轻量提示事件（带单调递增 id，连续触发相同文案也不会被 StateFlow conflate 吞掉）。 */
data class UiToast(val id: Long, val message: String)

/** 界面用文件行（已过滤 .pad）。 */
data class MagnetFileItem(
  val index: Int,
  val name: String,
  val path: String,
  val sizeText: String,
  val isVideo: Boolean,
  /** 是否图片（图片行走「画廊」路径；见 [MagnetUiState.gallery]）。 */
  val isImage: Boolean = false,
)

/**
 * 任务列表中的一行（多任务 UI）。
 *
 * 字段与桌面 `taskops.tasks()` 快照同名：名称 / 状态 / 总大小 / **已下载**（`fileProgress`
 * 求和，不是磁盘占用）/ 优先级。
 */
data class TaskRow(
  val infoHash: String,
  val name: String,
  val state: String,
  val totalSizeText: String,
  val downloadedText: String,
  /**
   * 已下载百分比（0..100，口径 = **已下载 / 选中字节**）。
   *
   * 仅作进度条绘制等数值需求；界面上的文字百分比一律展示 [percentText]（空串 = 不显），
   * 绝不在分母不成立时自己拼 "0%" 或 "100%"（详见 C-02）。
   */
  val progressPercent: Int,
  /** 百分比展示文案（空串 = 未知/不显；如 "42%"）。 */
  val percentText: String = "",
  /** 行内常驻提示（如 [PARSE_ONLY_NO_SELECTION_NOTE]；空串 = 不显）。 */
  val note: String = "",
  val priority: Int,
  val isDownload: Boolean,
  val savePath: String,
  val focused: Boolean,
  val expanded: Boolean = false,
  val files: List<MagnetFileItem> = emptyList(),
  val error: String = "",
  val rateText: String = "",
)

data class MagnetUiState(
  val input: String = "",
  val busy: Boolean = false,
  val statusText: String = "",
  val errorText: String? = null,
  val torrentName: String = "",
  val infoHash: String = "",
  val totalSizeText: String = "",
  val files: List<MagnetFileItem> = emptyList(),
  val previewIndex: Int = -1,
  val previewTitle: String = "",
  val previewNote: String = "",
  val bufferPercent: Float = 0f,
  val bufferText: String = "",
  val streamUrl: String = "",
  val playbackGeneration: Long = 0,
  val episodes: List<com.bitseed.magnetviewer.core.model.TorrentFile> = emptyList(),
  val subtitles: List<LocalSubtitle> = emptyList(),
  val resumePoint: com.bitseed.magnetviewer.data.PlaybackProgress? = null,
  /** 预览是否处于「暂停（冻结）」态（hold 语义；缓冲读数应当不动）。 */
  val cachePaused: Boolean = false,
  val playerPaused: Boolean = false,
  val gateProgress: Float = 0f,
  val bufferedSegments: List<Pair<Float, Float>> = emptyList(),
  val downloadRateKbps: Int = 0,
  val peerCount: Int = 0,
  /**
   * **预览是否失败**（D-01，字段名固定：UI 代理按这个名字渲染「重试」按钮）。
   *
   * true = 上次预览没开起来（门控超时等），此时 [previewIndex] 已复位为 -1，
   * 用户可点重试 → `retryPreview()` 重试同一文件。
   */
  val previewFailed: Boolean = false,
  /** 当前生效的预览缓存模式：`convert` / `hold`（停止预览的结果文案据此区分）。 */
  val cacheMode: String = "convert",
  /** 拖动条位置（文件比例 0..1，拖动结束时才有值）。 */
  val seekFraction: Float = 0f,
  /** 最近一次 seek 的目标字节位置（传给 `previewSeek(byteOffset)`）。 */
  val seekByte: Long = 0L,
  /** seek 请求序号（每次 +1，播放器据此触发一次真实 seek）。 */
  val seekSeq: Int = 0,
  val seekMs: Long = 0,
  val seekNote: String = "",
  /** 已保存（落盘）的设置。 */
  val settings: AppSettings = AppSettings(),
  val networkNote: String = "",
  val settingsNote: String = "",
  /** 通知权限（API 33+ 运行时权限）：null = 未询问过。 */
  val notificationsGranted: Boolean? = null,
  /** 磁盘清单里的任务数（`.tasks.json` 读到的原始条数）。 */
  val persistedTaskCount: Int = 0,
  /** 启动恢复的一句话（日志与 UI 共用；恢复路径要看得清）。 */
  val restoreNote: String = "",
  /**
   * [restoreNote] 是否只是**信息型**启动提示（A-02）：
   * true = 只在「还没有任务」时展示（有任务上屏即让位，不再长期驻留状态区）；
   * false = 告警型（`缓存根不可用` / `引擎恢复未完成（已跳过配额删除）`），无条件常驻。
   */
  val startupInfoOnly: Boolean = false,
  /** 当前展示的任务在磁盘清单里的状态（PAUSED / DOWNLOADING / FAILED …）。 */
  val taskState: String = "",
  /** 最近一次落盘的结果文案（证明清单真的写到磁盘了）。 */
  val persistNote: String = "",
  /** 任务列表（多任务：一行一个 info_hash）。 */
  val taskRows: List<TaskRow> = emptyList(),
  /** 代理状态提示（I-03 的人话出口）。 */
  val proxyNote: String? = null,
  /** 下载停滞提示（C-01 的人话出口）。 */
  val stallNote: String? = null,
  /** 仅解析任务的提示（J-01 的人话出口）。 */
  val parseOnlyNote: String? = null,
  /** 缓存占用文案（**目录实际字节**口径；与「已下载」两回事）。 */
  val cacheUsageText: String = "",
  /** 最近一次缓存清理的结果文案。 */
  val cacheNote: String = "",
  /** 图片画廊（打开时通过 Nav3 路由切至独立画廊页；见 [GalleryUiState]）。 */
  val gallery: GalleryUiState = GalleryUiState(),
  /** 最近解析历史（最多 15 条，用于添加弹窗快捷选择）。 */
  val history: List<HistoryItem> = emptyList(),
  /** 任务详情页当前勾选的文件路径集合（用于按文件选择性下载）。 */
  val selectedFilePaths: Set<String> = emptySet(),
  /** 一次性轻量提示事件（带自增 id，UI Snackbar 消费后清空）。 */
  val toastEvent: UiToast? = null,
)
