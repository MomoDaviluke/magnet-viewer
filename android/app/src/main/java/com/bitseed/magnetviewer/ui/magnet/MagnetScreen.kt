package com.bitseed.magnetviewer.ui.magnet

import android.Manifest
import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import com.bitseed.magnetviewer.GalleryRoute
import com.bitseed.magnetviewer.IncomingLinkBus
import com.bitseed.magnetviewer.Main
import com.bitseed.magnetviewer.SettingsRoute
import com.bitseed.magnetviewer.TaskDetailRoute
import com.bitseed.magnetviewer.theme.AppIcons
import com.bitseed.magnetviewer.theme.LocalPal
import com.bitseed.magnetviewer.theme.MagnetViewerTheme
import com.bitseed.magnetviewer.ui.components.AddTaskSheet
import com.bitseed.magnetviewer.ui.components.DeleteConfirmSheet
import com.bitseed.magnetviewer.ui.components.isActiveTaskState
import com.bitseed.magnetviewer.ui.gallery.GalleryScreen
import com.bitseed.magnetviewer.ui.settings.SettingsScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val SAMPLE_MAGNET =
  "magnet:?xt=urn:btih:01c137287d6f0ed05a56742dae794f632c79ff3d" +
    "&dn=ubuntu-24.04.4-desktop-amd64.iso"

/**
 * 精简主协调层（托管真正的 Navigation 3 路由栈、单层主题、顶层共享 ExoPlayer 与全局 SnackbarHost）。
 *
 * 拆分后的架构职责：
 * - [TaskListPage]：任务首页；
 * - [TaskDetailPage]：任务详情与文件勾选页；
 * - [VideoPlayerPane.kt]：共享播放器生命周期 + 竖屏内嵌卡 + 横屏沉浸全屏；
 * - [GalleryScreen]：全屏手势图片画廊；
 * - [SettingsScreen]：设置页。
 */
@Composable
fun MagnetScreen(
  modifier: Modifier = Modifier,
  backStack: NavBackStack<NavKey> = rememberNavBackStack(Main),
) {
  val appContext = LocalContext.current.applicationContext
  val viewModel: MagnetViewModel = viewModel { MagnetViewModel(appContext) }
  val state by viewModel.state.collectAsStateWithLifecycle()
  val incoming by IncomingLinkBus.pending.collectAsStateWithLifecycle()

  val ctx = LocalContext.current
  val activity = ctx as? Activity
  val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
  val uiScope = rememberCoroutineScope()

  var addSheetOpen by rememberSaveable { mutableStateOf(false) }
  var pendingDelete by remember { mutableStateOf<Pair<String, String>?>(null) }
  var playbackSpeed by rememberSaveable { mutableFloatStateOf(1.0f) }

  val currentRoute = backStack.lastOrNull() ?: Main
  val isRootTab = currentRoute is Main || currentRoute is SettingsRoute
  val inFullscreen = landscape && state.previewIndex >= 0 && currentRoute !is GalleryRoute
  val currentPreviewIndex by rememberUpdatedState(state.previewIndex)
  val exitFullscreen: () -> Unit = {
    val act = activity
    act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    uiScope.launch {
      delay(600)
      if (currentPreviewIndex >= 0) act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
    }
  }

  fun pushRoute(route: NavKey) {
    if (backStack.lastOrNull() != route) backStack.add(route)
  }

  fun popToRoot(tab: NavKey) {
    if (state.previewIndex >= 0) viewModel.stopPreview()
    while (backStack.size > 1) backStack.removeLastOrNull()
    if (backStack.lastOrNull() != tab) {
      backStack.clear()
      backStack.add(tab)
    }
  }

  fun popCurrentRoute() {
    if (inFullscreen) {
      exitFullscreen()
      return
    }
    when (currentRoute) {
      is GalleryRoute -> {
        if (state.gallery.position >= 0) {
          viewModel.galleryBackToGrid()
          return
        }
        viewModel.closeGallery()
        if (backStack.size > 1) backStack.removeLastOrNull()
      }
      is TaskDetailRoute -> {
        if (state.previewIndex >= 0) {
          viewModel.stopPreview()
          return
        }
        if (backStack.size > 1) backStack.removeLastOrNull()
      }
      is SettingsRoute -> popToRoot(Main)
      else -> if (backStack.size > 1) backStack.removeLastOrNull()
    }
  }

  // Android 13+ 通知权限（拒绝也能正常运行）
  val notifLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      viewModel.onNotificationPermissionResult(granted)
    }
  LaunchedEffect(Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      val granted =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
          PackageManager.PERMISSION_GRANTED
      if (!granted) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
  }

  // SAF 选择本地 .torrent 种子文件
  val torrentPicker =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
      if (uri != null) {
        viewModel.resolveTorrentUri(uri)
        pushRoute(TaskDetailRoute())
      }
    }

  incoming?.let { link ->
    val cancel = { IncomingLinkBus.dismiss(link) }
    AlertDialog(
      onDismissRequest = cancel,
      title = { Text("解析外部资源？") },
      text = { Text(link.summary() + "\n确认后将读取资源并连接网络。") },
      confirmButton = {
        TextButton(
          enabled = viewModel.settingsReady && !state.busy,
          onClick = {
            if (IncomingLinkBus.confirm(link, viewModel::resolveConfirmedLink)) pushRoute(TaskDetailRoute())
          },
        ) { Text("确认解析") }
      },
      dismissButton = { TextButton(onClick = cancel) { Text("取消") } },
    )
  }

  // 若在画廊路由被外部关闭状态，保持栈一致
  LaunchedEffect(state.gallery.open) {
    if (state.gallery.open && currentRoute !is GalleryRoute) {
      pushRoute(GalleryRoute)
    } else if (!state.gallery.open && currentRoute is GalleryRoute && backStack.size > 1) {
      backStack.removeLastOrNull()
    }
  }

  // 退后台/熄屏时落盘清单与 fastresume
  val lifecycleOwner = LocalLifecycleOwner.current
  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_STOP) viewModel.onAppStop()
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  // 顶层共享 ExoPlayer：跨竖屏/横屏/画廊存活，绝不因切换路由误杀播放器
  val exoPlayer = rememberStreamExoPlayer(
    streamUrl = state.streamUrl,
    previewIndex = state.previewIndex,
    previewPaused = state.previewPaused,
    seekSeq = state.seekSeq,
    seekFraction = state.seekFraction,
    playbackSpeed = playbackSpeed,
    onPausePreview = viewModel::pausePreview,
    onResumePreview = viewModel::resumePreview,
  )

  // 重力感应横竖屏 + 沉浸系统栏
  LaunchedEffect(state.previewIndex) {
    activity?.requestedOrientation =
      if (state.previewIndex >= 0) ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
      else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
  }
  DisposableEffect(Unit) {
    onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
  }
  DisposableEffect(inFullscreen) {
    val window = activity?.window ?: return@DisposableEffect onDispose {}
    val controller = WindowCompat.getInsetsController(window, window.decorView)
    if (inFullscreen) {
      controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
      controller.hide(WindowInsetsCompat.Type.systemBars())
    } else {
      controller.show(WindowInsetsCompat.Type.systemBars())
    }
    onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
  }

  // 系统返回键分级退场（全屏 BackHandler 位于 NavDisplay 之后的 if (inFullscreen) 块内，确保 LIFO 最高优先级）
  BackHandler(enabled = !inFullscreen && (backStack.size > 1 || currentRoute is SettingsRoute || state.previewIndex >= 0)) {
    popCurrentRoute()
  }

  // 全局 SnackbarHost（覆盖全部路由含画廊，确保导出/分享/去重提示永远可见）
  val snackbarHostState = remember { SnackbarHostState() }
  LaunchedEffect(state.toastEvent?.id) {
    val ev = state.toastEvent ?: return@LaunchedEffect
    snackbarHostState.showSnackbar(ev.message)
    viewModel.clearToast(ev.id)
  }
  LaunchedEffect(state.statusText) {
    if (state.statusText.contains("复用既有任务") || state.statusText.contains("已在任务列表")) {
      snackbarHostState.showSnackbar(state.statusText)
    }
  }

  MagnetViewerTheme(themeMode = state.settings.uiTheme) {
    val pal = LocalPal.current
    val activeDownloadingCount = state.taskRows.count { isActiveTaskState(it.state) }

    Box(modifier = modifier.fillMaxSize().background(pal.surfaceSunken)) {
      Scaffold(
        containerColor = pal.surfaceSunken,
        floatingActionButton = {
          if (currentRoute is Main && !inFullscreen) {
            ExtendedFloatingActionButton(
              onClick = { addSheetOpen = true },
              containerColor = pal.accent,
              contentColor = Color.White,
              shape = RoundedCornerShape(16.dp),
              icon = { Icon(AppIcons.Add, contentDescription = null, modifier = Modifier.size(20.dp)) },
              text = { Text("添加", fontWeight = FontWeight.SemiBold) },
            )
          }
        },
        bottomBar = {
          if (isRootTab && !inFullscreen) {
            NavigationBar(
              containerColor = pal.navBarBg,
              tonalElevation = 0.dp,
              modifier = Modifier.border(1.dp, pal.border),
            ) {
              NavigationBarItem(
                selected = currentRoute is Main,
                onClick = { popToRoot(Main) },
                icon = {
                  Box {
                    Icon(AppIcons.Tasks, contentDescription = "任务", modifier = Modifier.size(22.dp))
                    if (activeDownloadingCount > 0) {
                      Box(
                        modifier = Modifier
                          .align(Alignment.TopEnd)
                          .size(8.dp)
                          .clip(CircleShape)
                          .background(pal.accent),
                      )
                    }
                  }
                },
                label = { Text("任务", fontWeight = if (currentRoute is Main) FontWeight.SemiBold else FontWeight.Normal) },
                colors = NavigationBarItemDefaults.colors(
                  selectedIconColor = pal.accent,
                  selectedTextColor = pal.accent,
                  indicatorColor = pal.bgSelected,
                  unselectedIconColor = pal.textMuted,
                  unselectedTextColor = pal.textMuted,
                ),
              )
              NavigationBarItem(
                selected = currentRoute is SettingsRoute,
                onClick = { popToRoot(SettingsRoute) },
                icon = { Icon(AppIcons.Settings, contentDescription = "设置", modifier = Modifier.size(22.dp)) },
                label = { Text("设置", fontWeight = if (currentRoute is SettingsRoute) FontWeight.SemiBold else FontWeight.Normal) },
                colors = NavigationBarItemDefaults.colors(
                  selectedIconColor = pal.accent,
                  selectedTextColor = pal.accent,
                  indicatorColor = pal.bgSelected,
                  unselectedIconColor = pal.textMuted,
                  unselectedTextColor = pal.textMuted,
                ),
              )
            }
          }
        },
      ) { innerPadding ->
        NavDisplay(
          backStack = backStack,
          onBack = { popCurrentRoute() },
          modifier = Modifier.fillMaxSize().padding(if (currentRoute is GalleryRoute) androidx.compose.foundation.layout.PaddingValues(0.dp) else innerPadding),
          entryProvider = entryProvider {
            entry<Main> {
              TaskListPage(
                state = state,
                onOpenDetail = { ih ->
                  viewModel.focusTask(ih)
                  pushRoute(TaskDetailRoute(ih))
                },
                onRetryTask = { ih ->
                  if (viewModel.retryTask(ih)) pushRoute(TaskDetailRoute(ih))
                },
                onPauseTask = viewModel::pauseTask,
                onResumeTask = viewModel::resumeTask,
                onPromoteTask = { ih -> viewModel.promoteTask(ih) },
                onRequestDelete = { ih, name -> pendingDelete = ih to name },
                onSetPriority = viewModel::setTaskPriority,
                onOpenAddSheet = { addSheetOpen = true },
                onResolveSample = {
                  viewModel.onInputChange(SAMPLE_MAGNET)
                  if (viewModel.resolve()) pushRoute(TaskDetailRoute())
                },
              )
            }
            entry<SettingsRoute> {
              val diag = buildString {
                appendLine(state.networkNote)
                if (state.restoreNote.isNotBlank()) append("启动：${state.restoreNote}\n")
                if (state.persistNote.isNotBlank()) append("持久化：${state.persistNote}\n")
                if (state.proxyNote != null) append("代理：${state.proxyNote}")
              }.trim()
              SettingsScreen(
                initial = state.settings,
                note = state.settingsNote,
                cacheUsageText = state.cacheUsageText,
                cacheNote = state.cacheNote,
                diagnosticsText = diag,
                showBackButton = false,
                onClearCache = viewModel::clearCacheNow,
                onSave = viewModel::saveSettings,
              )
            }
            entry<TaskDetailRoute> {
              TaskDetailPage(
                state = state,
                exoPlayer = exoPlayer,
                landscape = landscape,
                playbackSpeed = playbackSpeed,
                onCycleSpeed = {
                  val idx = PLAYBACK_SPEEDS.indexOf(playbackSpeed)
                  playbackSpeed = PLAYBACK_SPEEDS[(idx + 1) % PLAYBACK_SPEEDS.size]
                },
                onBack = { popCurrentRoute() },
                onPreview = viewModel::preview,
                onOpenGallery = { idx ->
                  viewModel.openGallery(idx)
                  pushRoute(GalleryRoute)
                },
                onPausePreview = viewModel::pausePreview,
                onResumePreview = viewModel::resumePreview,
                onStopPreview = viewModel::stopPreview,
                onSeek = viewModel::previewSeek,
                onRetryPreview = viewModel::retryPreview,
                onEnterFullscreen = { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE },
                onOpenExternalPlayer = viewModel::openCurrentInExternalPlayer,
                onToggleFileSelect = viewModel::toggleFileSelection,
                onSelectAllFiles = viewModel::selectAllFiles,
                onSelectVideoFiles = viewModel::selectVideoFiles,
                onClearFileSelection = viewModel::clearFileSelection,
                onPromoteSelected = viewModel::promoteSelectedFiles,
                onExportFile = viewModel::exportFile,
                onShareFile = viewModel::shareFile,
              )
            }
            entry<GalleryRoute> {
              GalleryScreen(
                state = state.gallery,
                onClose = {
                  viewModel.closeGallery()
                  if (backStack.size > 1) backStack.removeLastOrNull()
                },
                onOpenImage = viewModel::galleryOpenImage,
                onBackToGrid = viewModel::galleryBackToGrid,
                onExportImage = viewModel::exportFile,
                onShareImage = viewModel::shareFile,
              )
            }
          },
        )
      }

      if (inFullscreen) {
        BackHandler { exitFullscreen() }
        FullscreenPlayer(
          player = exoPlayer,
          streamUrl = state.streamUrl,
          title = state.previewTitle,
          note = state.previewNote,
          bufferText = state.bufferText,
          paused = state.previewPaused,
          playbackSpeed = playbackSpeed,
          onCycleSpeed = {
            val idx = PLAYBACK_SPEEDS.indexOf(playbackSpeed)
            playbackSpeed = PLAYBACK_SPEEDS[(idx + 1) % PLAYBACK_SPEEDS.size]
          },
          onOpenExternal = viewModel::openCurrentInExternalPlayer,
          onExit = exitFullscreen,
          onPause = viewModel::pausePreview,
          onResume = viewModel::resumePreview,
          onStop = viewModel::stopPreview,
        )
      }

      // 最顶层 SnackbarHost：高于全屏播放器与画廊层，保证外部播放器/导出/分享反馈永远可见
      SnackbarHost(
        hostState = snackbarHostState,
        modifier = Modifier
          .align(Alignment.BottomCenter)
          .navigationBarsPadding()
          .padding(bottom = if (!inFullscreen && (currentRoute is Main || currentRoute is SettingsRoute)) 80.dp else 12.dp),
      )
    }

    if (addSheetOpen) {
      AddTaskSheet(
        input = state.input,
        busy = state.busy,
        errorText = state.errorText,
        history = state.history,
        onInput = viewModel::onInputChange,
        onResolve = {
          val ok = viewModel.resolve()
          if (ok) pushRoute(TaskDetailRoute())
          ok
        },
        onPickTorrent = { torrentPicker.launch(arrayOf("application/x-bittorrent", "application/octet-stream", "*/*")) },
        onPickHistory = { src ->
          viewModel.onInputChange(src)
          if (viewModel.resolve()) pushRoute(TaskDetailRoute())
        },
        onClearHistory = viewModel::clearHistory,
        onDismiss = { addSheetOpen = false },
      )
    }

    pendingDelete?.let { (hash, name) ->
      DeleteConfirmSheet(
        taskName = name,
        onConfirm = { deleteData ->
          if (deleteData != null) {
            viewModel.removeTask(hash, deleteData)
            if (currentRoute is TaskDetailRoute && state.infoHash == hash && backStack.size > 1) {
              backStack.removeLastOrNull()
            }
          }
          pendingDelete = null
        },
        onDismiss = { pendingDelete = null },
      )
    }
  }
}
