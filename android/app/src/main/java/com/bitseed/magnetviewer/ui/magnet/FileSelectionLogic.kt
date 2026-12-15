package com.bitseed.magnetviewer.ui.magnet

/**
 * 任务详情页文件勾选纯逻辑（JVM 可测，与 Compose 和 ViewModel 解耦）。
 */
object FileSelectionLogic {
  fun toggle(current: Set<String>, path: String): Set<String> =
    if (path in current) current - path else current + path

  fun selectAll(files: List<MagnetFileItem>): Set<String> =
    files.map { it.path }.toSet()

  fun selectVideos(files: List<MagnetFileItem>): Set<String> {
    val videos = files.filter { it.isVideo }.map { it.path }.toSet()
    return videos.ifEmpty { selectAll(files) }
  }

  fun initialSelection(savedSelected: List<String>, files: List<MagnetFileItem>): Set<String> {
    val validPaths = files.map { it.path }.toSet()
    val kept = savedSelected.filter { it in validPaths }.toSet()
    return kept.ifEmpty { validPaths }
  }
}
