package com.bitseed.magnetviewer.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * 轻量自绘矢量图标集（24×24dp 统一网格，零额外 Maven 依赖、零 APK 膨胀）。
 * 替代旧版纯文字与 Emoji（▶ / 🧲 / ⚠ / ✓），让整套 UI 具备原生现代质感。
 */
object AppIcons {

  private fun icon(
    name: String,
    strokeWidth: Float = 2f,
    fill: Boolean = false,
    block: PathBuilder.() -> Unit,
  ): ImageVector =
    ImageVector.Builder(
      name = name,
      defaultWidth = 24.dp,
      defaultHeight = 24.dp,
      viewportWidth = 24f,
      viewportHeight = 24f,
    ).apply {
      if (fill) {
        path(fill = SolidColor(Color.Black), pathBuilder = block)
      } else {
        path(
          stroke = SolidColor(Color.Black),
          strokeLineWidth = strokeWidth,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
          pathBuilder = block,
        )
      }
    }.build()

  val Magnet: ImageVector by lazy {
    icon("Magnet") {
      // U 形磁铁
      moveTo(6f, 4f)
      verticalLineTo(12f)
      arcTo(6f, 6f, 0f, false, false, 18f, 12f)
      verticalLineTo(4f)
      moveTo(6f, 8f)
      horizontalLineTo(9.5f)
      moveTo(14.5f, 8f)
      horizontalLineTo(18f)
      moveTo(6f, 4f)
      horizontalLineTo(9.5f)
      verticalLineTo(12f)
      arcTo(2.5f, 2.5f, 0f, false, false, 14.5f, 12f)
      verticalLineTo(4f)
      horizontalLineTo(18f)
    }
  }

  val Tasks: ImageVector by lazy {
    icon("Tasks") {
      moveTo(4f, 6f); horizontalLineTo(20f)
      moveTo(4f, 12f); horizontalLineTo(20f)
      moveTo(4f, 18f); horizontalLineTo(14f)
    }
  }

  val Download: ImageVector by lazy {
    icon("Download") {
      moveTo(12f, 3f); verticalLineTo(15f)
      moveTo(7f, 10f); lineTo(12f, 15f); lineTo(17f, 10f)
      moveTo(5f, 20f); horizontalLineTo(19f)
    }
  }

  val Settings: ImageVector by lazy {
    icon("Settings") {
      moveTo(12f, 15f)
      arcTo(3f, 3f, 0f, true, false, 12f, 9f)
      arcTo(3f, 3f, 0f, true, false, 12f, 15f)
      moveTo(19.4f, 15f)
      lineTo(21f, 13.8f); verticalLineTo(10.2f); lineTo(19.4f, 9f)
      lineTo(18.7f, 7.2f); lineTo(19.3f, 5.2f); lineTo(16.8f, 2.7f); lineTo(14.8f, 3.3f)
      lineTo(13f, 2.6f); lineTo(12f, 1f); horizontalLineTo(12f); lineTo(11f, 2.6f)
      lineTo(9.2f, 3.3f); lineTo(7.2f, 2.7f); lineTo(4.7f, 5.2f); lineTo(5.3f, 7.2f)
      lineTo(4.6f, 9f); lineTo(3f, 10.2f); verticalLineTo(13.8f); lineTo(4.6f, 15f)
      lineTo(5.3f, 16.8f); lineTo(4.7f, 18.8f); lineTo(7.2f, 21.3f); lineTo(9.2f, 20.7f)
      lineTo(11f, 21.4f); lineTo(12f, 23f); lineTo(13f, 21.4f)
      lineTo(14.8f, 20.7f); lineTo(16.8f, 21.3f); lineTo(19.3f, 18.8f); lineTo(18.7f, 16.8f)
      close()
    }
  }

  val Add: ImageVector by lazy {
    icon("Add", strokeWidth = 2.4f) {
      moveTo(12f, 5f); verticalLineTo(19f)
      moveTo(5f, 12f); horizontalLineTo(19f)
    }
  }

  val Play: ImageVector by lazy {
    icon("Play", fill = true) {
      moveTo(7.5f, 5.2f)
      lineTo(19.2f, 12f)
      lineTo(7.5f, 18.8f)
      close()
    }
  }

  val Pause: ImageVector by lazy {
    icon("Pause", fill = true) {
      moveTo(6.5f, 5f); horizontalLineTo(10.2f); verticalLineTo(19f); horizontalLineTo(6.5f); close()
      moveTo(13.8f, 5f); horizontalLineTo(17.5f); verticalLineTo(19f); horizontalLineTo(13.8f); close()
    }
  }

  val Stop: ImageVector by lazy {
    icon("Stop", fill = true) {
      moveTo(6f, 6f); horizontalLineTo(18f); verticalLineTo(18f); horizontalLineTo(6f); close()
    }
  }

  val ArrowBack: ImageVector by lazy {
    icon("ArrowBack") {
      moveTo(19f, 12f); horizontalLineTo(5f)
      moveTo(11f, 6f); lineTo(5f, 12f); lineTo(11f, 18f)
    }
  }

  val ChevronRight: ImageVector by lazy {
    icon("ChevronRight") {
      moveTo(9f, 6f); lineTo(15f, 12f); lineTo(9f, 18f)
    }
  }

  val MoreVert: ImageVector by lazy {
    icon("MoreVert", fill = true) {
      moveTo(12f, 6.5f); arcTo(1.5f, 1.5f, 0f, true, false, 12f, 3.5f); arcTo(1.5f, 1.5f, 0f, true, false, 12f, 6.5f)
      moveTo(12f, 13.5f); arcTo(1.5f, 1.5f, 0f, true, false, 12f, 10.5f); arcTo(1.5f, 1.5f, 0f, true, false, 12f, 13.5f)
      moveTo(12f, 20.5f); arcTo(1.5f, 1.5f, 0f, true, false, 12f, 17.5f); arcTo(1.5f, 1.5f, 0f, true, false, 12f, 20.5f)
    }
  }

  val Video: ImageVector by lazy {
    icon("Video") {
      moveTo(3f, 7f); horizontalLineTo(15f); verticalLineTo(17f); horizontalLineTo(3f); close()
      moveTo(15f, 10f); lineTo(21f, 7f); verticalLineTo(17f); lineTo(15f, 14f)
    }
  }

  val Image: ImageVector by lazy {
    icon("Image") {
      moveTo(4f, 5f); horizontalLineTo(20f); verticalLineTo(19f); horizontalLineTo(4f); close()
      moveTo(4f, 16f); lineTo(9f, 11f); lineTo(13f, 15f); lineTo(16f, 12f); lineTo(20f, 16f)
      moveTo(8.5f, 9f); arcTo(1.2f, 1.2f, 0f, true, false, 8.5f, 8.9f)
    }
  }

  val FileDoc: ImageVector by lazy {
    icon("FileDoc") {
      moveTo(6f, 3f); horizontalLineTo(14f); lineTo(18f, 7f); verticalLineTo(21f); horizontalLineTo(6f); close()
      moveTo(14f, 3f); verticalLineTo(7f); horizontalLineTo(18f)
    }
  }

  val Folder: ImageVector by lazy {
    icon("Folder") {
      moveTo(3f, 6f); horizontalLineTo(9f); lineTo(11f, 8f); horizontalLineTo(21f); verticalLineTo(19f); horizontalLineTo(3f); close()
    }
  }

  val Link: ImageVector by lazy {
    icon("Link") {
      moveTo(10f, 13f); lineTo(14f, 9f)
      moveTo(9f, 17f); lineTo(7.5f, 18.5f); arcTo(3.5f, 3.5f, 0f, false, true, 2.5f, 13.5f); lineTo(6f, 10f); arcTo(3.5f, 3.5f, 0f, false, true, 11f, 10f)
      moveTo(15f, 7f); lineTo(16.5f, 5.5f); arcTo(3.5f, 3.5f, 0f, false, true, 21.5f, 10.5f); lineTo(18f, 14f); arcTo(3.5f, 3.5f, 0f, false, true, 13f, 14f)
    }
  }

  val Clipboard: ImageVector by lazy {
    icon("Clipboard") {
      moveTo(9f, 4f); horizontalLineTo(15f); verticalLineTo(7f); horizontalLineTo(9f); close()
      moveTo(15f, 5f); horizontalLineTo(19f); verticalLineTo(21f); horizontalLineTo(5f); verticalLineTo(5f); horizontalLineTo(9f)
    }
  }

  val Share: ImageVector by lazy {
    icon("Share") {
      moveTo(18f, 7f); arcTo(2.5f, 2.5f, 0f, true, false, 18f, 2f); arcTo(2.5f, 2.5f, 0f, true, false, 18f, 7f)
      moveTo(6f, 14.5f); arcTo(2.5f, 2.5f, 0f, true, false, 6f, 9.5f); arcTo(2.5f, 2.5f, 0f, true, false, 6f, 14.5f)
      moveTo(18f, 22f); arcTo(2.5f, 2.5f, 0f, true, false, 18f, 17f); arcTo(2.5f, 2.5f, 0f, true, false, 18f, 22f)
      moveTo(8.3f, 10.8f); lineTo(15.7f, 6.2f)
      moveTo(8.3f, 13.2f); lineTo(15.7f, 17.8f)
    }
  }

  val Export: ImageVector by lazy {
    icon("Export") {
      moveTo(12f, 15f); verticalLineTo(3f)
      moveTo(7f, 8f); lineTo(12f, 3f); lineTo(17f, 8f)
      moveTo(5f, 19f); horizontalLineTo(19f)
    }
  }

  val OpenInNew: ImageVector by lazy {
    icon("OpenInNew") {
      moveTo(14f, 4f); horizontalLineTo(20f); verticalLineTo(10f)
      moveTo(20f, 4f); lineTo(11f, 13f)
      moveTo(19f, 14f); verticalLineTo(20f); horizontalLineTo(4f); verticalLineTo(5f); horizontalLineTo(10f)
    }
  }

  val Fullscreen: ImageVector by lazy {
    icon("Fullscreen") {
      moveTo(4f, 9f); verticalLineTo(4f); horizontalLineTo(9f)
      moveTo(20f, 9f); verticalLineTo(4f); horizontalLineTo(15f)
      moveTo(4f, 15f); verticalLineTo(20f); horizontalLineTo(9f)
      moveTo(20f, 15f); verticalLineTo(20f); horizontalLineTo(15f)
    }
  }

  val FullscreenExit: ImageVector by lazy {
    icon("FullscreenExit") {
      moveTo(9f, 4f); verticalLineTo(9f); horizontalLineTo(4f)
      moveTo(15f, 4f); verticalLineTo(9f); horizontalLineTo(20f)
      moveTo(9f, 20f); verticalLineTo(15f); horizontalLineTo(4f)
      moveTo(15f, 20f); verticalLineTo(15f); horizontalLineTo(20f)
    }
  }

  val Delete: ImageVector by lazy {
    icon("Delete") {
      moveTo(4f, 7f); horizontalLineTo(20f)
      moveTo(9f, 7f); verticalLineTo(4f); horizontalLineTo(15f); verticalLineTo(7f)
      moveTo(6f, 7f); lineTo(7f, 20f); horizontalLineTo(17f); lineTo(18f, 7f)
      moveTo(10f, 11f); verticalLineTo(16f)
      moveTo(14f, 11f); verticalLineTo(16f)
    }
  }

  val Refresh: ImageVector by lazy {
    icon("Refresh") {
      moveTo(20f, 12f)
      arcTo(8f, 8f, 0f, true, true, 17.6f, 6.3f)
      moveTo(20f, 4f); verticalLineTo(9f); horizontalLineTo(15f)
    }
  }

  val Check: ImageVector by lazy {
    icon("Check", strokeWidth = 2.4f) {
      moveTo(5f, 12.5f); lineTo(9.8f, 17.2f); lineTo(19f, 7.5f)
    }
  }

  val Close: ImageVector by lazy {
    icon("Close") {
      moveTo(6f, 6f); lineTo(18f, 18f)
      moveTo(18f, 6f); lineTo(6f, 18f)
    }
  }

  val History: ImageVector by lazy {
    icon("History") {
      moveTo(12f, 7f); verticalLineTo(12f); lineTo(15.5f, 14f)
      moveTo(4f, 12f); arcTo(8f, 8f, 0f, true, false, 6.3f, 6.3f)
      moveTo(4f, 4f); verticalLineTo(8.5f); horizontalLineTo(8.5f)
    }
  }

  val Bolt: ImageVector by lazy {
    icon("Bolt") {
      moveTo(13f, 2f); lineTo(5f, 13f); horizontalLineTo(12f); lineTo(11f, 22f); lineTo(19f, 11f); horizontalLineTo(12f); close()
    }
  }

  val Info: ImageVector by lazy {
    icon("Info") {
      moveTo(12f, 21f); arcTo(9f, 9f, 0f, true, false, 12f, 3f); arcTo(9f, 9f, 0f, true, false, 12f, 21f)
      moveTo(12f, 11f); verticalLineTo(16f)
      moveTo(12f, 8f); verticalLineTo(8.2f)
    }
  }

  val Warning: ImageVector by lazy {
    icon("Warning") {
      moveTo(12f, 3f); lineTo(21.5f, 19.5f); horizontalLineTo(2.5f); close()
      moveTo(12f, 9.5f); verticalLineTo(13.8f)
      moveTo(12f, 16.8f); verticalLineTo(17f)
    }
  }
}
