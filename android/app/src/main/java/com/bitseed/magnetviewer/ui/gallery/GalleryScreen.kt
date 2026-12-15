package com.bitseed.magnetviewer.ui.gallery

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.bitseed.magnetviewer.data.AppLog
import com.bitseed.magnetviewer.engine.ImageDownloadState
import com.bitseed.magnetviewer.engine.imageStateText
import com.bitseed.magnetviewer.theme.AppIcons
import com.bitseed.magnetviewer.theme.LocalPal
import com.bitseed.magnetviewer.ui.components.ActionPill
import com.bitseed.magnetviewer.ui.components.FluidProgressBar
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class GalleryUiState(
  val open: Boolean = false,
  val items: List<GalleryItem> = emptyList(),
  val position: Int = -1,
  val targetIndex: Int = -1,
  val note: String = "",
)

data class GalleryItem(
  val index: Int,
  val name: String,
  val path: String,
  val size: Long,
  val sizeText: String,
  val diskPath: String,
  val onDiskComplete: Boolean,
  val downloadedBytes: Long,
  val state: ImageDownloadState,
  val isTarget: Boolean,
) {
  val renderable: Boolean
    get() = state == ImageDownloadState.READY && diskPath.isNotEmpty()
}

/**
 * 翻新版手势图片画廊（已修 P0-1 手势死冲突）：
 * - `scale == 1f` 时单指水平拖拽完全透传给 [HorizontalPager]，左右丝滑翻页；
 * - 双指捏合缩放（1x~5x）+ 放大态单指拖拽（带容器尺寸边界夹持，绝不拖出黑屏）+ 双击 2.5x/1x；
 * - 切页自动复位每页缩放与平移；底栏同时提供「上一张 / 下一张 / 存到相册 / 分享」。
 */
@Composable
fun GalleryScreen(
  state: GalleryUiState,
  onClose: () -> Unit,
  onOpenImage: (Int) -> Unit,
  onBackToGrid: () -> Unit,
  onExportImage: (Int) -> Unit = {},
  onShareImage: (Int) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val pal = LocalPal.current
  val items = state.items
  val position = viewerPosition(state.position, items.size)

  if (position >= 0 && items.isNotEmpty()) {
    GestureBigViewer(
      items = items,
      initialPosition = position,
      onOpenImage = onOpenImage,
      onBackToGrid = onBackToGrid,
      onExportImage = onExportImage,
      onShareImage = onShareImage,
      modifier = modifier,
    )
    return
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(pal.surfaceSunken)
      .statusBarsPadding()
      .navigationBarsPadding()
      .padding(horizontal = 14.dp, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(onClick = onClose) {
        Icon(AppIcons.ArrowBack, contentDescription = "返回", tint = pal.text)
      }
      Column(modifier = Modifier.weight(1f)) {
        Text("图片画廊", style = MaterialTheme.typography.titleMedium, color = pal.text, fontWeight = FontWeight.Bold)
        Text(
          text = "共 ${items.size} 张图片 · 点击即看大图，未下载自动按需拉取",
          style = MaterialTheme.typography.labelMedium,
          color = pal.textMuted,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }

    if (items.isEmpty()) {
      Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("该资源中没有图片文件", style = MaterialTheme.typography.bodyLarge, color = pal.textDim)
      }
      return@Column
    }

    LazyVerticalGrid(
      columns = GridCells.Fixed(3),
      modifier = Modifier.weight(1f).fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      itemsIndexed(items, key = { _, item -> item.index }) { pos, item ->
        ThumbCell(item = item, onClick = { onOpenImage(pos) })
      }
    }
  }
}

@Composable
private fun ThumbCell(item: GalleryItem, onClick: () -> Unit) {
  val pal = LocalPal.current
  val bmp = rememberSampledBitmap(item.diskPath, item.renderable, THUMB_PX)
  val frac = (item.downloadedBytes.toDouble() / maxOf(1L, item.size)).toFloat().coerceIn(0f, 1f)

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(12.dp))
      .background(pal.panel)
      .border(
        width = if (item.isTarget) 1.5.dp else 1.dp,
        color = if (item.isTarget) pal.accent else pal.border,
        shape = RoundedCornerShape(12.dp),
      )
      .clickable(onClick = onClick),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .aspectRatio(1f)
        .background(pal.altRow),
      contentAlignment = Alignment.Center,
    ) {
      if (bmp != null) {
        Image(
          bitmap = bmp,
          contentDescription = item.name,
          modifier = Modifier.fillMaxSize(),
          contentScale = ContentScale.Crop,
        )
      } else {
        Column(
          modifier = Modifier.padding(10.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Icon(
            imageVector = AppIcons.Image,
            contentDescription = null,
            tint = if (item.isTarget) pal.accent else pal.textDim,
            modifier = Modifier.size(24.dp),
          )
          Spacer(Modifier.height(6.dp))
          Text(
            text = imageStateText(item.state, frac.toDouble()),
            style = MaterialTheme.typography.labelMedium,
            color = if (item.state == ImageDownloadState.READY) pal.ok else pal.textMuted,
            maxLines = 1,
          )
          if (item.state != ImageDownloadState.READY && frac > 0f) {
            Spacer(Modifier.height(6.dp))
            FluidProgressBar(fraction = frac, height = 4.dp)
          }
        }
      }
      if (item.state == ImageDownloadState.READY) {
        Box(
          modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(6.dp)
            .size(18.dp)
            .clip(CircleShape)
            .background(pal.ok.copy(alpha = 0.9f)),
          contentAlignment = Alignment.Center,
        ) {
          Icon(AppIcons.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(11.dp))
        }
      }
    }
    Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
      Text(
        text = item.name,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Medium,
        color = pal.text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = item.sizeText,
        style = MaterialTheme.typography.labelMedium,
        color = pal.textDim,
        maxLines = 1,
      )
    }
  }
}

@Composable
private fun GestureBigViewer(
  items: List<GalleryItem>,
  initialPosition: Int,
  onOpenImage: (Int) -> Unit,
  onBackToGrid: () -> Unit,
  onExportImage: (Int) -> Unit,
  onShareImage: (Int) -> Unit,
  modifier: Modifier = Modifier,
) {
  val initIdx = initialPosition.coerceIn(0, items.lastIndex)
  val pagerState = rememberPagerState(initialPage = initIdx) { items.size }
  var lastNotifiedPage by remember { mutableIntStateOf(initIdx) }
  var chromeVisible by remember { mutableStateOf(true) }
  var currentZoom by remember { mutableFloatStateOf(1f) }
  val scope = rememberCoroutineScope()

  LaunchedEffect(pagerState.currentPage) {
    currentZoom = 1f
    if (pagerState.currentPage != lastNotifiedPage) {
      lastNotifiedPage = pagerState.currentPage
      onOpenImage(pagerState.currentPage)
    }
  }

  val cur = items[pagerState.currentPage.coerceIn(0, items.lastIndex)]

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(Color(0xFF07090D)),
  ) {
    HorizontalPager(
      state = pagerState,
      userScrollEnabled = currentZoom <= 1.02f,
      modifier = Modifier.fillMaxSize(),
    ) { page ->
      val item = items[page]
      val bmp = rememberSampledBitmap(item.diskPath, item.renderable, VIEWER_PX)
      var scale by remember(page) { mutableFloatStateOf(1f) }
      var offset by remember(page) { mutableStateOf(Offset.Zero) }
      var boxSize by remember { mutableStateOf(IntSize.Zero) }

      // 离开本页时复位本页缓存的缩放与平移
      LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage != page) {
          scale = 1f
          offset = Offset.Zero
        }
      }
      LaunchedEffect(scale) {
        if (page == pagerState.currentPage) currentZoom = scale
      }

      fun clampOffset(raw: Offset, s: Float): Offset {
        if (s <= 1.02f || boxSize.width <= 0 || boxSize.height <= 0) return Offset.Zero
        val maxX = (boxSize.width * (s - 1f)) / 2f
        val maxY = (boxSize.height * (s - 1f)) / 2f
        return Offset(raw.x.coerceIn(-maxX, maxX), raw.y.coerceIn(-maxY, maxY))
      }

      Box(
        modifier = Modifier
          .fillMaxSize()
          .onSizeChanged { boxSize = it }
          .pointerInput(page) {
            detectTapGestures(
              onTap = { chromeVisible = !chromeVisible },
              onDoubleTap = {
                if (scale > 1.2f) {
                  scale = 1f
                  offset = Offset.Zero
                } else {
                  scale = 2.5f
                  offset = Offset.Zero
                }
              },
            )
          }
          // 关键修复（P0-1）：仅双指缩放或已放大态（scale > 1.02f）消费手势，
          // 1.0x 单指滑动不消费，完整交由外层 HorizontalPager 左右切图。
          .pointerInput(page) {
            awaitEachGesture {
              awaitFirstDown(requireUnconsumed = false)
              do {
                val event = awaitPointerEvent()
                val pressed = event.changes.count { it.pressed }
                val zoomChange = event.calculateZoom()
                val panChange = event.calculatePan()
                val isPinch = pressed >= 2 || (abs(zoomChange - 1f) > 0.005f && event.calculateCentroidSize(useCurrent = false) > 0f)
                if (isPinch || scale > 1.02f) {
                  val nextScale = (scale * zoomChange).coerceIn(1f, MAX_SCALE)
                  scale = nextScale
                  offset = clampOffset(offset + panChange, nextScale)
                  event.changes.forEach { if (it.positionChanged()) it.consume() }
                }
              } while (event.changes.any { it.pressed })
            }
          },
        contentAlignment = Alignment.Center,
      ) {
        if (bmp != null) {
          Image(
            bitmap = bmp,
            contentDescription = item.name,
            modifier = Modifier
              .fillMaxSize()
              .graphicsLayer(
                scaleX = scale,
                scaleY = scale,
                translationX = offset.x,
                translationY = offset.y,
              ),
            contentScale = ContentScale.Fit,
          )
        } else {
          val frac = (item.downloadedBytes.toDouble() / maxOf(1L, item.size)).toFloat().coerceIn(0f, 1f)
          val pct = (frac * 100f).toInt().coerceIn(0, 99)
          Column(
            modifier = Modifier.padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            Icon(AppIcons.Image, contentDescription = null, tint = Color(0xFF9AA7BD), modifier = Modifier.size(44.dp))
            Spacer(Modifier.height(14.dp))
            Text(
              text = if (item.state == ImageDownloadState.READY) "正在解码高清原图…" else "正在按需拉取原图 $pct%…",
              style = MaterialTheme.typography.bodyMedium,
              color = Color.White,
            )
            Spacer(Modifier.height(12.dp))
            FluidProgressBar(fraction = frac, modifier = Modifier.width(200.dp))
          }
        }
      }
    }

    // ---- 顶部半透明悬浮栏 ----
    AnimatedVisibility(
      visible = chromeVisible,
      enter = fadeIn(),
      exit = fadeOut(),
      modifier = Modifier.align(Alignment.TopCenter),
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .background(Color(0xA6000000))
          .statusBarsPadding()
          .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(onClick = onBackToGrid) {
          Icon(AppIcons.ArrowBack, contentDescription = "返回网格", tint = Color.White)
        }
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = cur.name,
            style = MaterialTheme.typography.bodyLarge,
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = "${pagerState.currentPage + 1} / ${items.size} · ${cur.sizeText} · 左右滑页 · 双击/双指缩放",
            style = MaterialTheme.typography.labelMedium,
            color = Color(0xCCFFFFFF),
          )
        }
      }
    }

    // ---- 底部工具栏（上一张 / 存到相册 / 分享 / 下一张） ----
    AnimatedVisibility(
      visible = chromeVisible,
      enter = fadeIn(),
      exit = fadeOut(),
      modifier = Modifier.align(Alignment.BottomCenter),
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .background(Color(0xA6000000))
          .navigationBarsPadding()
          .padding(horizontal = 12.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = { scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) } },
          enabled = pagerState.currentPage > 0,
        ) {
          Icon(
            AppIcons.ArrowBack,
            contentDescription = "上一张",
            tint = if (pagerState.currentPage > 0) Color.White else Color(0x55FFFFFF),
          )
        }
        ActionPill(
          label = "存到相册",
          icon = AppIcons.Export,
          onClick = { onExportImage(cur.index) },
          enabled = cur.state == ImageDownloadState.READY,
          primary = true,
          modifier = Modifier.weight(1f),
        )
        ActionPill(
          label = "分享",
          icon = AppIcons.Share,
          onClick = { onShareImage(cur.index) },
          enabled = cur.state == ImageDownloadState.READY,
          modifier = Modifier.weight(0.8f),
        )
        IconButton(
          onClick = { scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) } },
          enabled = pagerState.currentPage < items.lastIndex,
        ) {
          Icon(
            AppIcons.ChevronRight,
            contentDescription = "下一张",
            tint = if (pagerState.currentPage < items.lastIndex) Color.White else Color(0x55FFFFFF),
          )
        }
      }
    }
  }
}

private const val THUMB_PX = 280
private const val VIEWER_PX = 1440

@Composable
private fun rememberSampledBitmap(path: String, ready: Boolean, targetPx: Int): ImageBitmap? {
  var bmp by remember { mutableStateOf<ImageBitmap?>(null) }
  LaunchedEffect(path, ready, targetPx) {
    bmp = null
    if (!ready || path.isEmpty()) return@LaunchedEffect
    var tries = 0
    while (bmp == null && tries < DECODE_RETRY_MAX) {
      tries++
      val got = withContext(Dispatchers.IO) { decodeSampled(path, targetPx) }
      if (got != null) {
        bmp = got.asImageBitmap()
      } else {
        AppLog.log("画廊解码：第 $tries 次失败，稍后重试（文件可能还在 flush）")
        delay(DECODE_RETRY_DELAY_MS)
      }
    }
  }
  return bmp
}

private const val DECODE_RETRY_MAX = 12
private const val DECODE_RETRY_DELAY_MS = 700L

private fun decodeSampled(path: String, targetPx: Int): Bitmap? =
  try {
    val f = File(path)
    if (!f.isFile || f.length() <= 0L) {
      null
    } else {
      val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeFile(path, bounds)
      if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
        null
      } else {
        val opts = BitmapFactory.Options().apply {
          inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, targetPx)
        }
        BitmapFactory.decodeFile(path, opts)
      }
    }
  } catch (e: Throwable) {
    AppLog.log("画廊解码异常：${e.javaClass.simpleName}: ${e.message}")
    null
  }

private fun computeInSampleSize(width: Int, height: Int, targetPx: Int): Int {
  if (width <= 0 || height <= 0 || targetPx <= 0) return 1
  var sample = 1
  while (width / (sample * 2) >= targetPx && height / (sample * 2) >= targetPx) {
    sample *= 2
  }
  return sample
}
