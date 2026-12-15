package com.bitseed.magnetviewer

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/**
 * Navigation 3 强类型路由表：
 * - [Main]：首页任务列表 Tab；
 * - [SettingsRoute]：设置 Tab；
 * - [TaskDetailRoute]：独立任务详情与文件勾选页；
 * - [GalleryRoute]：独立全屏手势图片画廊页。
 */
@Serializable data object Main : NavKey

@Serializable data object SettingsRoute : NavKey

@Serializable data class TaskDetailRoute(val infoHash: String = "") : NavKey

@Serializable data object GalleryRoute : NavKey
