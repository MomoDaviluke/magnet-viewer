package com.bitseed.magnetviewer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitseed.magnetviewer.data.HistoryItem
import com.bitseed.magnetviewer.data.HistoryStore
import com.bitseed.magnetviewer.theme.AppIcons
import com.bitseed.magnetviewer.theme.LocalPal
import com.bitseed.magnetviewer.theme.LocalShapes

/**
 * 添加资源底部弹窗（已修 P1-6）：
 * - 剪贴板仅在弹窗打开时经 `LaunchedEffect(Unit)` 读取一次，告别 Android 12+ 每敲一字弹粘贴提示；
 * - [onResolve] 返回 `true`（输入校验通过）才关闭弹窗，输入非法时就地保留红字提示；
 * - IME 搜索按钮同步校验 `!busy && input.isNotBlank()`。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddTaskSheet(
  input: String,
  busy: Boolean,
  errorText: String?,
  history: List<HistoryItem>,
  onInput: (String) -> Unit,
  onResolve: () -> Boolean,
  onPickTorrent: () -> Unit,
  onPickHistory: (String) -> Unit,
  onClearHistory: () -> Unit,
  onDismiss: () -> Unit,
) {
  val pal = LocalPal.current
  val shapes = LocalShapes.current
  @Suppress("DEPRECATION")
  val clipboard = LocalClipboardManager.current
  var clipMagnet by remember { mutableStateOf<String?>(null) }

  // 仅在弹窗打开瞬间读取一次剪贴板，绝不在每次重组/键入时重复读取
  LaunchedEffect(Unit) {
    val clipText = runCatching { clipboard.getText()?.text }.getOrNull()
    clipMagnet = HistoryStore.extractMagnetFromText(clipText)
  }

  fun submitIfValid() {
    if (busy || input.isBlank()) return
    if (onResolve()) onDismiss()
  }

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    containerColor = pal.panel,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 20.dp)
        .padding(bottom = 28.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        TintedIconBadge(
          icon = AppIcons.Link,
          tint = pal.accent,
          background = pal.bgSelected,
          size = 36.dp,
          iconSize = 18.dp,
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text("添加资源", style = MaterialTheme.typography.titleMedium, color = pal.text)
          Text("支持磁力链接与本地 .torrent 种子文件", style = MaterialTheme.typography.labelMedium, color = pal.textMuted)
        }
      }

      val detected = clipMagnet
      if (detected != null && detected != input.trim()) {
        Spacer(Modifier.height(14.dp))
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clip(shapes.shapeButton)
            .background(pal.bgSelected)
            .border(1.dp, pal.accent.copy(alpha = 0.4f), shapes.shapeButton)
            .clickable(enabled = !busy) {
              onInput(detected)
              if (onResolve()) onDismiss()
            }
            .padding(horizontal = 14.dp, vertical = 11.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(AppIcons.Clipboard, contentDescription = null, tint = pal.accent, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(10.dp))
          Column(modifier = Modifier.weight(1f)) {
            Text("检测到剪贴板磁力链 · 点击立即解析", style = MaterialTheme.typography.bodySmall, color = pal.accent, fontWeight = FontWeight.SemiBold)
            Text(
              HistoryStore.extractDisplayName(detected),
              style = MaterialTheme.typography.labelMedium,
              color = pal.textMuted,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }

      Spacer(Modifier.height(14.dp))
      OutlinedTextField(
        value = input,
        onValueChange = onInput,
        modifier = Modifier.fillMaxWidth(),
        minLines = 2,
        maxLines = 4,
        enabled = !busy,
        isError = errorText != null,
        shape = shapes.shapeInput,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = pal.text),
        placeholder = {
          Text("粘贴磁力链接 magnet:?xt=urn:btih:…", style = MaterialTheme.typography.bodySmall, color = pal.textDim)
        },
        trailingIcon = {
          if (input.isNotEmpty()) {
            IconButton(onClick = { onInput("") }) {
              Icon(AppIcons.Close, contentDescription = "清空", tint = pal.textDim, modifier = Modifier.size(18.dp))
            }
          }
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { submitIfValid() }),
      )

      if (errorText != null) {
        Spacer(Modifier.height(6.dp))
        Text(errorText, style = MaterialTheme.typography.labelMedium, color = pal.danger)
      }

      Spacer(Modifier.height(14.dp))
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        ActionPill(
          label = "选本地种子",
          icon = AppIcons.Folder,
          onClick = {
            onDismiss()
            onPickTorrent()
          },
          outlined = true,
          modifier = Modifier.weight(1f),
        )
        ActionPill(
          label = if (busy) "解析中…" else "开始解析",
          icon = AppIcons.Bolt,
          onClick = { submitIfValid() },
          enabled = !busy && input.isNotBlank(),
          primary = true,
          modifier = Modifier.weight(1.2f),
        )
      }

      if (history.isNotEmpty()) {
        Spacer(Modifier.height(18.dp))
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(AppIcons.History, contentDescription = null, tint = pal.textMuted, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(6.dp))
          Text("最近解析", style = MaterialTheme.typography.bodySmall, color = pal.textMuted, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
          TextButton(onClick = onClearHistory) {
            Text("清空", style = MaterialTheme.typography.labelMedium, color = pal.textDim)
          }
        }
        LazyColumn(
          modifier = Modifier.fillMaxWidth().height((history.size.coerceAtMost(4) * 52).dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          items(history, key = { it.source }) { item ->
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .clip(shapes.shapeButton)
                .background(pal.altRow)
                .clickable(enabled = !busy) {
                  onPickHistory(item.source)
                  onDismiss()
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(AppIcons.Magnet, contentDescription = null, tint = pal.accent, modifier = Modifier.size(16.dp))
              Spacer(Modifier.width(10.dp))
              Text(
                text = item.title,
                style = MaterialTheme.typography.bodySmall,
                color = pal.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
              )
              Icon(AppIcons.ChevronRight, contentDescription = null, tint = pal.textDim, modifier = Modifier.size(16.dp))
            }
          }
        }
      }
    }
  }
}
