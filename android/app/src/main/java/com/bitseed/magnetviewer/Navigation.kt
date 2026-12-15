package com.bitseed.magnetviewer

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation3.runtime.rememberNavBackStack
import com.bitseed.magnetviewer.ui.magnet.MagnetScreen

/**
 * 应用顶层导航宿主：建立真正的 Navigation 3 路由栈（[Main] / [SettingsRoute] /
 * [TaskDetailRoute] / [GalleryRoute]），交由 [MagnetScreen] 统一渲染单层主题、
 * 顶层共享 ExoPlayer、全路由可见的 SnackbarHost 与 NavDisplay。
 */
@Composable
fun MainNavigation() {
  val backStack = rememberNavBackStack(Main)
  MagnetScreen(backStack = backStack, modifier = Modifier.fillMaxSize())
}
