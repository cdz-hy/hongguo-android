package com.hongguo.android

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hongguo.download.DownloadSettings
import com.hongguo.download.DownloadStorageMode
import com.hongguo.download.DownloadViewModel
import com.hongguo.download.normalizeQualityToken

private data class PendingLocation(val mode: DownloadStorageMode, val safUri: String = "", val safLabel: String = "")

/** 下载设置: cache location (Download/hongguo, app-private or custom SAF folder), network, quality and queue rules. */
@Composable
internal fun DownloadSettingsScreen(downloads: DownloadViewModel, onBack: () -> Unit) {
    val state by downloads.state.collectAsStateWithLifecycle()
    val settings = state.settings
    var pending by remember { mutableStateOf<PendingLocation?>(null) }
    val pickFolder = rememberSafFolderPicker { uri, label -> pending = PendingLocation(DownloadStorageMode.SAF_TREE, uri, label) }

    fun choose(mode: DownloadStorageMode) {
        if (mode == settings.storageMode && mode != DownloadStorageMode.SAF_TREE) return
        if (mode == DownloadStorageMode.SAF_TREE) pickFolder() else pending = PendingLocation(mode)
    }

    val navClearance = LocalNavClearance.current
    Column(
        Modifier.fillMaxSize().testTag("download_settings_screen").verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 28.dp + navClearance),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        PageHeader("下载设置", "返回", "download_settings_back", onBack)
        SettingsCard("缓存位置") {
            Column(Modifier.selectableGroup()) {
                DownloadStorageMode.entries.forEachIndexed { idx, mode ->
                    if (idx > 0) SettingsDivider()
                    val active = settings.storageMode == mode
                    Row(
                        Modifier.fillMaxWidth().selectable(active, role = Role.RadioButton) { choose(mode) }.padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = active, onClick = null)
                        Column(Modifier.padding(start = 10.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(mode.label, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (active && mode == DownloadStorageMode.SAF_TREE) settings.safTreeLabel.ifBlank { mode.summary } else mode.summary,
                                color = Muted, fontSize = 12.sp, lineHeight = 18.sp,
                            )
                        }
                    }
                }
            }
            SettingsDivider()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(AppIcons.Folder, contentDescription = null, tint = Muted, modifier = Modifier.size(16.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(state.storageSummary.displayPath, color = Ink, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    Text("可用空间 ${CacheStorage.formatBytes(state.storageSummary.availableBytes)}", color = Muted, fontSize = 11.sp)
                }
            }
        }
        SettingsCard("默认清晰度") {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf("" to "自动最佳", "1080p" to "1080P", "720p" to "720P", "480p" to "480P").forEach { (key, label) ->
                    OptionChip(label, normalizeQualityToken(settings.defaultQuality) == key) { downloads.updateSettings { it.copy(defaultQuality = key) } }
                }
            }
        }
        SettingsCard("网络与队列") {
            SwitchRow("仅 Wi-Fi 下缓存", "移动网络下自动暂停并等待 Wi-Fi", settings.wifiOnly) { v -> downloads.updateSettings { it.copy(wifiOnly = v) } }
            SettingsDivider()
            SwitchRow(
                title = "流量缓存前确认",
                subtitle = if (settings.wifiOnly) "非 Wi-Fi 时先弹窗询问（关闭仅 Wi-Fi 后生效）" else "非 Wi-Fi 时加入任务先弹窗询问",
                checked = settings.confirmCellular,
            ) { v -> downloads.updateSettings { it.copy(confirmCellular = v) } }
            SettingsDivider()
            SwitchRow("播放优先", "正在加载播放时暂缓下载，让出带宽", settings.prioritizeActivePlayback) { v -> downloads.updateSettings { it.copy(prioritizeActivePlayback = v) } }
            SettingsDivider()
            SwitchRow("优先使用本地缓存播放", "已缓存的剧集直接离线播放", settings.preferLocalPlayback) { v -> downloads.updateSettings { it.copy(preferLocalPlayback = v) } }
            SettingsDivider()
            SwitchRow("启动时自动继续", "重新打开应用后恢复未完成任务", settings.autoResumeOnLaunch) { v -> downloads.updateSettings { it.copy(autoResumeOnLaunch = v) } }
            SettingsDivider()
            LabeledChips("同时下载数", listOf(1, 2, 3).map { it to "$it 集" }, settings.maxConcurrent) { n -> downloads.updateSettings { it.copy(maxConcurrent = n) } }
            SettingsDivider()
            LabeledChips("最低保留空间", listOf(256L, 512L, 1024L, 2048L).map { it to if (it >= 1024) "${it / 1024} GB" else "$it MB" }, settings.minFreeSpaceMb) { n -> downloads.updateSettings { it.copy(minFreeSpaceMb = n) } }
        }
        SettingsCard("文件") {
            SwitchRow("隐藏出相册 (.nomedia)", "避免剧集视频出现在系统相册/视频库", settings.createNomedia) { v -> downloads.updateSettings { it.copy(createNomedia = v) } }
        }
    }

    pending?.let { target ->
        val hasFiles = state.completedEpisodeCount > 0
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("更改缓存位置") },
            text = { Text(if (hasFiles) "已缓存的 ${state.completedEpisodeCount} 集是否一并迁移到新位置？迁移需要一些时间。" else "新的缓存将保存到「${target.mode.label}」。") },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    downloads.applyStorageLocation(target.mode, target.safUri, target.safLabel, migrateExisting = hasFiles)
                }) { Text(if (hasFiles) "迁移旧文件" else "确定") }
            },
            dismissButton = {
                Row {
                    if (hasFiles) TextButton(onClick = {
                        pending = null
                        downloads.applyStorageLocation(target.mode, target.safUri, target.safLabel, migrateExisting = false)
                    }) { Text("仅新下载") }
                    TextButton(onClick = { pending = null }) { Text("取消") }
                }
            },
        )
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(color = Line.copy(alpha = 0.55f), modifier = Modifier.padding(horizontal = 16.dp))
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, color = Muted, fontSize = 12.sp, modifier = Modifier.padding(start = 6.dp))
        Surface(color = CardSurface, shape = shape, modifier = Modifier.fillMaxWidth().border(1.dp, Line, shape)) {
            Column { content() }
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = Muted, fontSize = 12.sp, lineHeight = 19.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                uncheckedThumbColor = Muted,
                uncheckedBorderColor = Muted,
                uncheckedTrackColor = Cream,
            ),
        )
    }
}

@Composable
private fun <T> LabeledChips(title: String, options: List<Pair<T, String>>, current: T, onSelect: (T) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Row(
            Modifier.horizontalScroll(rememberScrollState()).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (value, label) -> OptionChip(label, value == current) { onSelect(value) } }
        }
    }
}

@Composable
private fun OptionChip(label: String, active: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(if (active) SoftOrange else Cream, tween(160), label = "dl_chip_bg")
    val border by animateColorAsState(if (active) Orange else Line, tween(160), label = "dl_chip_border")
    val ink by animateColorAsState(if (active) AccentInk else Ink, tween(160), label = "dl_chip_ink")
    Surface(
        shape = CircleShape,
        color = bg,
        modifier = Modifier
            .clip(CircleShape)
            .border(1.dp, border, CircleShape)
            .selectable(selected = active, role = Role.RadioButton, onClick = onClick),
    ) {
        Text(
            label, color = ink, fontSize = 13.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
        )
    }
}
