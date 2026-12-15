package com.bitseed.magnetviewer

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.bitseed.magnetviewer.data.HistoryStore
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 从系统浏览器 / 文件管理器 / 分享菜单传入的外部资源请求。 */
data class IncomingLink(
  val seq: Int,
  val magnetUri: String? = null,
  val torrentUri: Uri? = null,
)

/** Activity → Compose 导航宿主的单向消费事件总线。 */
object IncomingLinkBus {
  private val seq = AtomicInteger(0)
  private val _pending = MutableStateFlow<IncomingLink?>(null)
  val pending: StateFlow<IncomingLink?> = _pending.asStateFlow()

  fun postMagnet(uri: String) {
    _pending.value = IncomingLink(seq.incrementAndGet(), magnetUri = uri)
  }

  fun postTorrent(uri: Uri) {
    _pending.value = IncomingLink(seq.incrementAndGet(), torrentUri = uri)
  }

  fun consume(targetSeq: Int) {
    val cur = _pending.value
    if (cur != null && cur.seq == targetSeq) {
      _pending.value = null
    }
  }
}

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // 仅在冷启动且非「从最近任务栏恢复」时派发外部链接，防止重放旧磁力链/种子
    val fromHistory = (intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
    if (savedInstanceState == null && !fromHistory) {
      dispatchIntent(intent)
    }
    enableEdgeToEdge()
    // 主题统一由内部唯一 MagnetViewerTheme(state.settings.uiTheme) 提供，避免双层嵌套导致深色白闪与状态栏图标闪烁
    setContent { MainNavigation() }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    dispatchIntent(intent)
  }

  private fun dispatchIntent(intent: Intent?) {
    if (intent == null) return
    when (intent.action) {
      Intent.ACTION_VIEW -> {
        val data = intent.data ?: return
        val scheme = data.scheme?.lowercase().orEmpty()
        if (scheme == "magnet") {
          IncomingLinkBus.postMagnet(data.toString())
        } else if (scheme == "content" || scheme == "file") {
          IncomingLinkBus.postTorrent(data)
        }
      }
      Intent.ACTION_SEND -> {
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        val magnet = HistoryStore.extractMagnetFromText(text)
        if (magnet != null) {
          IncomingLinkBus.postMagnet(magnet)
        }
      }
    }
  }
}
