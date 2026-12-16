package com.bitseed.magnetviewer.ui.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitseed.magnetviewer.core.PREVIEW_CACHE_CONVERT
import com.bitseed.magnetviewer.core.PREVIEW_CACHE_HOLD
import com.bitseed.magnetviewer.data.AppSettings
import com.bitseed.magnetviewer.data.PROXY_TYPE_HTTP
import com.bitseed.magnetviewer.data.PROXY_TYPE_HTTP_LABEL
import com.bitseed.magnetviewer.data.PROXY_TYPE_NONE
import com.bitseed.magnetviewer.data.PROXY_TYPE_NONE_LABEL
import com.bitseed.magnetviewer.data.PROXY_TYPE_SOCKS5
import com.bitseed.magnetviewer.data.PROXY_TYPE_SOCKS5_LABEL
import com.bitseed.magnetviewer.data.THEME_DARK
import com.bitseed.magnetviewer.data.THEME_DARK_LABEL
import com.bitseed.magnetviewer.data.THEME_LIGHT
import com.bitseed.magnetviewer.data.THEME_LIGHT_LABEL
import com.bitseed.magnetviewer.data.THEME_SYSTEM
import com.bitseed.magnetviewer.data.THEME_SYSTEM_LABEL
import com.bitseed.magnetviewer.theme.AppIcons
import com.bitseed.magnetviewer.theme.LocalPal
import com.bitseed.magnetviewer.theme.LocalShapes
import com.bitseed.magnetviewer.ui.components.ActionPill
import com.bitseed.magnetviewer.ui.components.SurfaceCard
import com.bitseed.magnetviewer.ui.components.TintedIconBadge

/**
 * 翻新版设置页：
 * - 全部文案面向用户中文化，彻底清除内部调试/字段名术语；
 * - 代理输入框按需展开（选「不使用代理」时自动收起，页面大幅精简）；
 * - 底部提供「系统后台保活设置」快捷入口与折叠式诊断摘要；
 * - 保留 [onBack] 参数兼容独立路由与底栏 Tab 两种嵌入形态。
 */
@Composable
fun SettingsScreen(
  initial: AppSettings,
  note: String,
  cacheUsageText: String = "",
  cacheNote: String = "",
  diagnosticsText: String = "",
  onRefreshTrackers: () -> Unit = {},
  showBackButton: Boolean = true,
  onClearCache: () -> Unit = {},
  onSave: (AppSettings) -> Unit,
  onBack: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val pal = LocalPal.current
  val ctx = LocalContext.current
  var draft by remember(initial) { mutableStateOf(initial) }
  var portText by remember(initial) { mutableStateOf(initial.proxyPort.toString()) }
  var rateText by remember(initial) { mutableStateOf(initial.downloadRateLimit.toString()) }
  var timeoutText by remember(initial) { mutableStateOf(initial.metadataTimeout.toString()) }
  var cacheText by remember(initial) { mutableStateOf(initial.cacheLimitMb.toString()) }
  var showDiag by remember { mutableStateOf(true) }

  val portVal = portText.trim().toIntOrNull()
  val rateVal = rateText.trim().toIntOrNull()
  val timeoutVal = timeoutText.trim().toIntOrNull()
  val cacheVal = cacheText.trim().toIntOrNull()

  val portError: String? =
    if (draft.proxyType != PROXY_TYPE_NONE && (portVal == null || portVal !in 1..65535)) "须为 1 ~ 65535 整数" else null
  val rateError: String? =
    if (rateVal == null || rateVal < 0) "须为非负整数（0 不限）" else null
  val timeoutError: String? =
    if (timeoutVal == null || timeoutVal <= 0) "须为正整数（默认 90）" else null
  val cacheError: String? =
    if (cacheVal == null || cacheVal < 0) "须为非负整数（0 不限）" else null

  val validationError: String? =
    when {
      draft.proxyType != PROXY_TYPE_NONE && draft.proxyHost.isBlank() -> "请填写代理服务器地址"
      portError != null -> "代理端口：$portError"
      rateError != null -> "下载限速：$rateError"
      timeoutError != null -> "解析超时：$timeoutError"
      cacheError != null -> "缓存上限：$cacheError"
      else -> null
    }

  fun collected(): AppSettings =
    draft.copy(
      proxyPort = portVal ?: draft.proxyPort,
      downloadRateLimit = rateVal ?: draft.downloadRateLimit,
      metadataTimeout = timeoutVal ?: draft.metadataTimeout,
      cacheLimitMb = cacheVal ?: draft.cacheLimitMb,
    )

  val hasChanges = validationError == null && collected().sanitized() != initial.sanitized()

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(pal.surfaceSunken),
  ) {
    Column(
      modifier = Modifier
        .weight(1f)
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 16.dp, vertical = 14.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      // ---- 顶栏 ----
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (showBackButton) {
          ActionPill(label = "返回", icon = AppIcons.ArrowBack, onClick = onBack, outlined = true)
          Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
          Text("设置", style = MaterialTheme.typography.titleLarge, color = pal.text, fontWeight = FontWeight.Bold)
          Text("修改后点击底部「保存并生效」即可实时应用", style = MaterialTheme.typography.labelMedium, color = pal.textMuted)
        }
      }

      // ---- 1. 外观与体验 ----
      SettingsGroupCard(icon = AppIcons.Magnet, title = "外观主题", subtitle = "浅色清爽白卡 · 深色暗夜模式") {
        ChoiceRow(
          options = listOf(
            THEME_LIGHT to THEME_LIGHT_LABEL,
            THEME_DARK to THEME_DARK_LABEL,
            THEME_SYSTEM to THEME_SYSTEM_LABEL,
          ),
          selected = draft.uiTheme,
          onSelect = { draft = draft.copy(uiTheme = it) },
        )
      }

      // ---- 2. 下载加速与网络 ----
      SettingsGroupCard(icon = AppIcons.Bolt, title = "下载加速与连接", subtitle = "默认已开启 IPv6 双栈与节点发现加速") {
        SwitchRow(
          label = "自动端口映射（UPnP / NAT-PMP）",
          hint = "Wi-Fi 环境下自动打通路由器入站端口，显著提升连接节点数",
          checked = draft.portMapping,
        ) { draft = draft.copy(portMapping = it) }
        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = pal.border)
        SwitchRow(
          label = "启用公共加速 Tracker 与动态订阅",
          hint = "会向公共服务器通告任务哈希，追求隐私时可关闭或配合代理",
          checked = draft.extraTrackers,
        ) { draft = draft.copy(extraTrackers = it) }
        androidx.compose.material3.TextButton(
          onClick = onRefreshTrackers,
          enabled = initial.canRefreshTrackers() && draft.canRefreshTrackers(),
        ) { Text("立即更新公共 Tracker") }
        Text("传输协议模式")
        ChoiceRow(
          options = listOf("auto" to "TCP 优先 + 抗抖动 uTP", "tcp_only" to "纯 TCP 加速"),
          selected = draft.transportMode,
          onSelect = { draft = draft.copy(transportMode = it) },
        )
        Text("运营商限制 UDP 时可试用纯 TCP。代理模式下暂停订阅更新。", style = MaterialTheme.typography.bodySmall)
        SwitchRow("反吸血屏蔽（推荐国内开启）", "屏蔽命中标识且下行不足 4 KB/s 的节点", draft.antiLeech) {
          draft = draft.copy(antiLeech = it)
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          Field(
            label = "下载限速（KB/s，0 不限）",
            value = rateText,
            onChange = { rateText = it },
            placeholder = "0",
            numeric = true,
            errorText = rateError,
            modifier = Modifier.weight(1f),
          )
          Field(
            label = "解析超时（秒）",
            value = timeoutText,
            onChange = { timeoutText = it },
            placeholder = "90",
            numeric = true,
            errorText = timeoutError,
            modifier = Modifier.weight(1f),
          )
        }
        if ((rateText.trim().toIntOrNull() ?: 0) > 0) {
          Spacer(Modifier.height(4.dp))
          Text(
            "提示：对大块种子设置较低限速可能导致缓冲缓慢，遇到卡顿建议改为 0（不限速）",
            style = MaterialTheme.typography.labelMedium,
            color = pal.warn,
          )
        }
      }

      // ---- 3. 代理设置（未启用时自动收起表单，清爽不冗长） ----
      SettingsGroupCard(icon = AppIcons.Link, title = "网络代理", subtitle = "支持 SOCKS5 与 HTTP 代理") {
        ChoiceRow(
          options = listOf(
            PROXY_TYPE_NONE to PROXY_TYPE_NONE_LABEL,
            PROXY_TYPE_SOCKS5 to PROXY_TYPE_SOCKS5_LABEL,
            PROXY_TYPE_HTTP to PROXY_TYPE_HTTP_LABEL,
          ),
          selected = draft.proxyType,
          onSelect = { draft = draft.copy(proxyType = it) },
        )
        AnimatedVisibility(visible = draft.proxyType != PROXY_TYPE_NONE) {
          Column(modifier = Modifier.padding(top = 10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
              Field("服务器地址", draft.proxyHost, { draft = draft.copy(proxyHost = it) }, "127.0.0.1", modifier = Modifier.weight(1.5f))
              Field("端口", portText, { portText = it }, "1080", numeric = true, errorText = portError, modifier = Modifier.weight(0.8f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
              Field("用户名（选填）", draft.proxyUser, { draft = draft.copy(proxyUser = it) }, "可留空", modifier = Modifier.weight(1f))
              Field("密码（选填）", draft.proxyPass, { draft = draft.copy(proxyPass = it) }, "可留空", password = true, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(6.dp))
            Text("启用后节点和 Tracker 均走代理，暂停 DHT、局域网发现和端口映射。")
          }
        }
      }

      // ---- 4. 缓存与存储 ----
      SettingsGroupCard(icon = AppIcons.Folder, title = "预览缓存与存储", subtitle = "自动管理临时预览空间，防止占满手机") {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clip(LocalShapes.current.shapeButton)
            .background(pal.altRow)
            .padding(horizontal = 14.dp, vertical = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text("当前预览缓存占用", style = MaterialTheme.typography.labelMedium, color = pal.textMuted)
            Spacer(Modifier.height(2.dp))
            Text(
              text = cacheUsageText.ifEmpty { "正在统计…" },
              style = MaterialTheme.typography.bodyLarge,
              color = pal.text,
              fontWeight = FontWeight.SemiBold,
            )
          }
          ActionPill(label = "清理缓存", icon = AppIcons.Delete, onClick = onClearCache, danger = true)
        }
        if (cacheNote.isNotEmpty()) {
          Spacer(Modifier.height(6.dp))
          Text(cacheNote, style = MaterialTheme.typography.labelMedium, color = pal.ok)
        }
        Spacer(Modifier.height(10.dp))
        Field("缓存空间上限（MB，0 = 不限）", cacheText, { cacheText = it }, "2048", numeric = true, errorText = cacheError)
        Spacer(Modifier.height(10.dp))
        Text("停止视频预览后", style = MaterialTheme.typography.bodySmall, color = pal.textMuted, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        ChoiceRow(
          options = listOf(
            PREVIEW_CACHE_CONVERT to "后台继续缓冲",
            PREVIEW_CACHE_HOLD to "立即暂停释放带宽",
          ),
          selected = draft.previewCacheMode,
          onSelect = { draft = draft.copy(previewCacheMode = it) },
        )
      }

      // ---- 5. 后台保活与诊断 ----
      SettingsGroupCard(icon = AppIcons.Info, title = "后台保活与诊断", subtitle = "熄屏下载防清理与运行日志") {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text("电池优化白名单", style = MaterialTheme.typography.bodyLarge, color = pal.text)
            Text("若熄屏后下载被系统中断，建议在系统设置中允许后台无限制运行", style = MaterialTheme.typography.labelMedium, color = pal.textMuted)
          }
          Spacer(Modifier.width(10.dp))
          ActionPill(
            label = "去设置",
            icon = AppIcons.OpenInNew,
            onClick = {
              runCatching {
                val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                  data = Uri.fromParts("package", ctx.packageName, null)
                  addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(i)
              }
            },
            outlined = true,
          )
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = pal.border)
        SwitchRow(
          label = "记录运行日志",
          hint = "排查问题时开启，关闭后不输出日志",
          checked = draft.loggingEnabled,
        ) { draft = draft.copy(loggingEnabled = it) }

        if (diagnosticsText.isNotBlank()) {
          Spacer(Modifier.height(8.dp))
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clip(LocalShapes.current.shapeButton)
              .clickable { showDiag = !showDiag }
              .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = if (showDiag) "收起运行诊断信息" else "查看运行诊断信息",
              style = MaterialTheme.typography.labelMedium,
              color = pal.accent,
              fontWeight = FontWeight.Medium,
            )
          }
          AnimatedVisibility(visible = showDiag) {
            Text(
              text = diagnosticsText,
              style = MaterialTheme.typography.labelMedium,
              color = pal.textDim,
              modifier = Modifier
                .fillMaxWidth()
                .clip(LocalShapes.current.shapeButton)
                .background(pal.altRow)
                .padding(10.dp),
            )
          }
        }
      }

      Spacer(Modifier.height(8.dp))
    }

    // ---- 吸底保存栏 ----
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .background(pal.panel)
        .border(1.dp, pal.border)
        .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
      if (validationError != null) {
        Text(
          text = validationError,
          style = MaterialTheme.typography.labelMedium,
          color = pal.danger,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
      } else if (note.isNotEmpty()) {
        Text(
          text = note,
          style = MaterialTheme.typography.labelMedium,
          color = if (note.startsWith("已保存")) pal.ok else pal.danger,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
      }
      ActionPill(
        label = if (hasChanges) "保存并立即生效" else "保存设置",
        icon = AppIcons.Check,
        onClick = { onSave(collected()) },
        enabled = validationError == null,
        primary = true,
        modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
      )
    }
  }
}

@Composable
private fun SettingsGroupCard(
  icon: ImageVector,
  title: String,
  subtitle: String,
  content: @Composable () -> Unit,
) {
  val pal = LocalPal.current
  SurfaceCard(padding = 16.dp) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      TintedIconBadge(
        icon = icon,
        tint = pal.accent,
        background = pal.bgSelected,
        size = 34.dp,
        iconSize = 17.dp,
      )
      Spacer(Modifier.width(10.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = pal.text)
        Text(subtitle, style = MaterialTheme.typography.labelMedium, color = pal.textMuted)
      }
    }
    Spacer(Modifier.height(14.dp))
    content()
  }
}

@Composable
private fun Field(
  label: String,
  value: String,
  onChange: (String) -> Unit,
  placeholder: String,
  numeric: Boolean = false,
  password: Boolean = false,
  errorText: String? = null,
  modifier: Modifier = Modifier,
) {
  val pal = LocalPal.current
  val shapes = LocalShapes.current
  Column(modifier = modifier.padding(vertical = 3.dp)) {
    Text(label, style = MaterialTheme.typography.labelMedium, color = if (errorText != null) pal.danger else pal.textMuted)
    Spacer(Modifier.height(4.dp))
    OutlinedTextField(
      value = value,
      onValueChange = onChange,
      modifier = Modifier.fillMaxWidth(),
      singleLine = true,
      isError = errorText != null,
      shape = shapes.shapeInput,
      textStyle = MaterialTheme.typography.bodyMedium.copy(color = pal.text),
      keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text),
      visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
      placeholder = { Text(placeholder, style = MaterialTheme.typography.bodySmall, color = pal.textDim) },
    )
    if (errorText != null) {
      Spacer(Modifier.height(3.dp))
      Text(errorText, style = MaterialTheme.typography.labelSmall, color = pal.danger)
    }
  }
}

@Composable
private fun SwitchRow(label: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
  val pal = LocalPal.current
  Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
      Text(label, style = MaterialTheme.typography.bodyLarge, color = pal.text, fontWeight = FontWeight.Medium)
      if (hint.isNotEmpty()) {
        Spacer(Modifier.height(2.dp))
        Text(hint, style = MaterialTheme.typography.labelMedium, color = pal.textMuted)
      }
    }
    Switch(checked = checked, onCheckedChange = onChange)
  }
}

@Composable
private fun ChoiceRow(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
  val pal = LocalPal.current
  val shapes = LocalShapes.current
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    options.forEach { (value, label) ->
      val on = value == selected
      Box(
        modifier = Modifier
          .weight(1f)
          .heightIn(min = 44.dp)
          .clip(shapes.shapeButton)
          .background(if (on) pal.bgSelected else pal.altRow)
          .border(if (on) 1.5.dp else 1.dp, if (on) pal.accent else pal.border, shapes.shapeButton)
          .clickable { onSelect(value) }
          .padding(horizontal = 8.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = label,
          style = MaterialTheme.typography.bodySmall,
          color = if (on) pal.accent else pal.textMuted,
          fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}
