package com.hongguo.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.hongguo.download.CachedDramaGroup
import com.hongguo.download.DownloadTaskStatus
import com.hongguo.download.DownloadUiState
import com.hongguo.download.DownloadViewModel
import com.hongguo.download.EpisodeDownloadRecord

/** Stand-alone 离线缓存 page opened from 我的 / 存储设置 / the download notification. */
@Composable
internal fun DownloadManagerScreen(model: HongguoViewModel, downloads: DownloadViewModel, onBack: () -> Unit) {
    val navClearance = LocalNavClearance.current
    Column(Modifier.fillMaxSize().testTag("downloads_screen").padding(start = 16.dp, end = 16.dp, bottom = 12.dp + navClearance)) {
        PageHeader("离线缓存", "返回", "downloads_back", onBack)
        OfflineCacheContent(model, downloads, Modifier.weight(1f), bottomPadding = 16.dp)
    }
}

/** The same manager embedded as the third 缓存 tab of 片单. */
@Composable
internal fun OfflineCacheTabContent(
    model: HongguoViewModel,
    downloads: DownloadViewModel,
    modifier: Modifier = Modifier,
    bottomPadding: Dp = 0.dp,
) {
    OfflineCacheContent(model, downloads, modifier, bottomPadding)
}

@Composable
private fun OfflineCacheContent(
    model: HongguoViewModel,
    downloads: DownloadViewModel,
    modifier: Modifier,
    bottomPadding: Dp,
) {
    val state by downloads.state.collectAsStateWithLifecycle()
    // Open directly on 已缓存 when nothing is currently queued so cached dramas are shown immediately.
    var userPickedTab by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(if (state.queueTasks.isEmpty() && state.dramas.isNotEmpty()) 1 else 0) }
    LaunchedEffect(state.queueTasks.isEmpty(), state.dramas.isNotEmpty()) {
        if (!userPickedTab && state.queueTasks.isEmpty() && state.dramas.isNotEmpty()) {
            tab = 1
        }
    }
    var openedSeries by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { downloads.reconcileMissingFiles() }
    val group = state.dramas.firstOrNull { it.drama.card.id == openedSeries }
    BackHandler(enabled = group != null) { openedSeries = null }
    // A drama that lost its last episode disappears from the list; leave its detail view too.
    LaunchedEffect(state.dramas, openedSeries) {
        if (openedSeries != null && group == null) openedSeries = null
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (group != null) {
            DramaOfflineEpisodes(group, model, downloads, bottomPadding) { openedSeries = null }
            return@Column
        }
        StorageSummaryCard(state, onSettings = model::openDownloadSettings)
        Surface(
            shape = CircleShape, color = Cream,
            modifier = Modifier.fillMaxWidth().clip(CircleShape),
        ) {
            Row(Modifier.padding(3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                ManagerTab("正在缓存 (${state.queueTasks.size})", tab == 0, "downloads_tab_queue", Modifier.weight(1f)) {
                    userPickedTab = true
                    tab = 0
                }
                ManagerTab("已缓存 (${state.completedSeriesCount} 部)", tab == 1, "downloads_tab_done", Modifier.weight(1f)) {
                    userPickedTab = true
                    tab = 1
                }
            }
        }
        if (tab == 0) QueueList(state, downloads, bottomPadding)
        else CachedList(state, downloads, bottomPadding) { openedSeries = it }
    }
}

@Composable
private fun StorageSummaryCard(state: DownloadUiState, onSettings: () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Surface(color = CardSurface, shape = shape, modifier = Modifier.fillMaxWidth().border(1.dp, Line, shape)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("离线缓存占用", color = Muted, fontSize = 12.sp)
                    Text(
                        CacheStorage.formatBytes(state.totalOfflineBytes),
                        color = Ink, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold,
                    )
                }
                IconButton(onClick = onSettings, modifier = Modifier.testTag("downloads_settings")) {
                    Icon(AppIcons.Settings, contentDescription = "下载设置", tint = Ink, modifier = Modifier.size(20.dp))
                }
            }
            // Totals stay on one line so the card keeps the same height while a queue runs.
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                SummaryStat("已缓存", "${state.completedEpisodeCount} 集")
                SummaryStat("进行中", "${state.activeCount + state.queuedCount}")
                SummaryStat("剧集", "${state.completedSeriesCount} 部")
            }
            if (state.activeCount + state.queuedCount > 0) {
                LinearProgressIndicator(
                    progress = { state.overallProgress }, color = Orange, trackColor = Cream,
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(AppIcons.Folder, contentDescription = null, tint = Muted, modifier = Modifier.size(14.dp))
                Text(
                    "${state.storageSummary.displayPath} · 剩余 ${CacheStorage.formatBytes(state.storageSummary.availableBytes)}",
                    color = Muted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            if (state.migrating) Text("正在迁移 ${state.migrationDone}/${state.migrationTotal}", color = StatusBlue, fontSize = 11.sp)
            if (!state.isConnected) Text("当前无网络，仅可观看已缓存内容", color = StatusWarn, fontSize = 11.sp)
        }
    }
}

@Composable
private fun SummaryStat(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(value, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Text(label, color = Muted, fontSize = 11.sp)
    }
}

@Composable
private fun ManagerTab(
    label: String,
    selected: Boolean,
    tag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        shape = CircleShape, color = if (selected) CardSurface else Color.Transparent,
        modifier = modifier.clip(CircleShape).testTag(tag).clickable(onClick = onClick),
    ) {
        Text(
            label, color = if (selected) Ink else Muted, fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(vertical = 8.dp),
        )
    }
}

@Composable
private fun EmptyHint(icon: ImageVector, text: String) {
    Column(Modifier.fillMaxWidth().padding(top = 60.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, tint = Muted, modifier = Modifier.size(40.dp))
        Text(text, color = Muted, fontSize = 14.sp)
    }
}

@Composable
private fun QueueList(state: DownloadUiState, downloads: DownloadViewModel, bottomPadding: Dp) {
    var confirmClear by remember { mutableStateOf(false) }
    if (state.queueTasks.isEmpty()) {
        EmptyHint(AppIcons.Download, "没有正在缓存的剧集")
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        val speed = if (state.totalSpeedBytesPerSec > 0) " · ${CacheStorage.formatBytes(state.totalSpeedBytesPerSec)}/s" else ""
        Text(
            "共 ${state.queueTasks.size} 项$speed",
            color = Muted,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        val hasRunning = state.queueTasks.any { it.status.isQueuedOrActive }
        val hasResumable = state.queueTasks.any { it.status.canResume }
        if (hasRunning) SmallAction("全部暂停", downloads::pauseAll)
        if (hasResumable) SmallAction("全部继续", downloads::resumeAll)
        DangerAction("清空") { confirmClear = true }
    }
    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(state.queueTasks, key = { it.key }) { task -> QueueRow(task, downloads) }
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("清空缓存队列？") },
        text = { Text("未完成的任务将被取消，已缓存完成的剧集不受影响。") },
        confirmButton = { TextButton(onClick = { confirmClear = false; downloads.clearQueue() }) { Text("清空") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
    )
}

@Composable
private fun QueueRow(task: EpisodeDownloadRecord, downloads: DownloadViewModel) {
    val shape = RoundedCornerShape(16.dp)
    val running = task.status.isQueuedOrActive
    Surface(color = CardSurface, shape = shape, modifier = Modifier.fillMaxWidth().border(1.dp, Line, shape)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${task.folderName} 第${task.episodeIndex}集", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val detail = buildString {
                        append(task.status.label)
                        if (task.status == DownloadTaskStatus.DOWNLOADING && task.totalBytes > 0) {
                            append(" · ${CacheStorage.formatBytes(task.downloadedBytes)}/${CacheStorage.formatBytes(task.totalBytes)}")
                            if (task.speedBytesPerSec > 0) append(" · ${CacheStorage.formatBytes(task.speedBytesPerSec)}/s")
                        }
                        task.errorMessage?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
                    }
                    Text(detail, color = if (task.status == DownloadTaskStatus.FAILED || task.status == DownloadTaskStatus.INSUFFICIENT_SPACE) StatusWarn else Muted, fontSize = 11.sp, maxLines = 2)
                }
                SmallAction(if (running) "暂停" else "继续") {
                    if (running) downloads.pauseEpisode(task.seriesId, task.episodeId) else downloads.resumeEpisode(task.seriesId, task.episodeId)
                }
                Spacer(Modifier.width(6.dp))
                SmallAction("取消") { downloads.cancelAndRemoveTask(task.seriesId, task.episodeId) }
            }
            LinearProgressIndicator(
                progress = { task.progressFraction }, color = Orange, trackColor = Cream,
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
            )
        }
    }
}

@Composable
private fun SmallAction(label: String, onClick: () -> Unit) {
    Surface(shape = CircleShape, color = Cream, modifier = Modifier.clip(CircleShape).clickable(onClick = onClick)) {
        Text(label, color = Ink, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp))
    }
}

/** Red follows the palette's darkness so delete actions stay legible in every theme and in dark mode. */
private val DangerRed: Color @Composable get() =
    if (Canvas.luminance() < 0.45f) Color(0xFFFF7A75) else Color(0xFFD92D20)

private val DangerRedSoft: Color @Composable get() =
    if (Canvas.luminance() < 0.45f) Color(0x33FF7A75) else Color(0x14D92D20)

@Composable
private fun DangerAction(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val bg = if (enabled) DangerRedSoft else Cream.copy(alpha = 0.6f)
    val fg = if (enabled) DangerRed else Muted.copy(alpha = 0.55f)
    Surface(shape = CircleShape, color = bg, modifier = Modifier.clip(CircleShape).clickable(enabled = enabled, onClick = onClick)) {
        Row(
            Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(AppIcons.Delete, null, tint = fg, modifier = Modifier.size(13.dp))
            Text(label, color = fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun CachedList(
    state: DownloadUiState,
    downloads: DownloadViewModel,
    bottomPadding: Dp,
    onOpen: (String) -> Unit,
) {
    var deleting by remember { mutableStateOf<CachedDramaGroup?>(null) }
    if (state.dramas.isEmpty()) {
        EmptyHint(AppIcons.DownloadDone, "还没有缓存的短剧，在详情页或播放页点「缓存」即可")
        return
    }
    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(state.dramas, key = { it.drama.card.id }) { group ->
            val shape = RoundedCornerShape(16.dp)
            Surface(color = CardSurface, shape = shape, modifier = Modifier.fillMaxWidth().border(1.dp, Line, shape).clip(shape).clickable { onOpen(group.drama.card.id) }) {
                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current).data(group.drama.card.cover).crossfade(true).build(),
                        contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.width(60.dp).aspectRatio(3f / 4f).clip(RoundedCornerShape(10.dp)).background(Cream),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(group.drama.card.title, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val totalEpisodes = maxOf(group.drama.card.episodeCount, group.drama.detail.episodes.size, group.completedEpisodes.size)
                        Text(
                            "已缓存 ${group.completedEpisodes.size}/$totalEpisodes 集 · ${CacheStorage.formatBytes(group.totalBytes)}",
                            color = Muted, fontSize = 12.sp,
                        )
                    }
                    DangerAction("删除") { deleting = group }
                }
            }
        }
    }
    deleting?.let { group ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除《${group.drama.card.title}》的缓存？") },
            text = { Text("将删除 ${group.completedEpisodes.size} 集视频文件，释放 ${CacheStorage.formatBytes(group.totalBytes)}。") },
            confirmButton = { TextButton(onClick = { deleting = null; downloads.deleteSeries(group.drama.card.id) }) { Text("删除", color = DangerRed) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun DramaOfflineEpisodes(
    group: CachedDramaGroup,
    model: HongguoViewModel,
    downloads: DownloadViewModel,
    bottomPadding: Dp,
    onBack: () -> Unit,
) {
    val card = group.drama.card
    val detail = group.drama.detail
    var selecting by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    val episodes = group.completedEpisodes.sortedBy { it.episodeIndex }
    val totalEpisodes = maxOf(card.episodeCount, detail.episodes.size, episodes.size)

    Row(verticalAlignment = Alignment.CenterVertically) {
        SmallAction("返回", onBack)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(card.title, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "已缓存 ${episodes.size}/$totalEpisodes 集 · ${CacheStorage.formatBytes(group.totalBytes)}",
                color = Muted,
                fontSize = 11.sp,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(8.dp))
        SmallAction(if (selecting) "退出多选" else "多选") {
            selecting = !selecting
            picked = emptySet()
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!selecting) {
            SmallAction("继续缓存更多") { showAdd = true }
        } else {
            // 全选 flips to 取消全选 once every episode is picked, so the same button undoes it.
            val allPicked = episodes.isNotEmpty() && picked.size >= episodes.size
            SmallAction(if (allPicked) "取消全选" else "全选") {
                picked = if (allPicked) emptySet() else episodes.mapTo(LinkedHashSet()) { it.episodeId }
            }
            Spacer(Modifier.weight(1f))
            DangerAction(
                label = if (picked.isEmpty()) "删除所选" else "删除所选 (${picked.size})",
                enabled = picked.isNotEmpty(),
            ) {
                confirmDelete = true
            }
        }
    }
    LazyColumn(
        contentPadding = PaddingValues(bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(episodes, key = { it.episodeId }) { record ->
            val on = record.episodeId in picked
            val shape = RoundedCornerShape(14.dp)
            Surface(
                color = if (on) SoftOrange else CardSurface, shape = shape,
                modifier = Modifier.fillMaxWidth().border(1.dp, if (on) Orange else Line, shape).clip(shape).clickable {
                    if (selecting) picked = if (on) picked - record.episodeId else picked + record.episodeId
                    else model.openOfflineDrama(card, detail, detail.episodes.indexOfFirst { it.id == record.episodeId }.coerceAtLeast(0))
                },
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (selecting) {
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(if (on) Orange else Color.Transparent)
                                .border(1.5.dp, if (on) Orange else Muted.copy(alpha = 0.55f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (on) Icon(AppIcons.Check, null, tint = OnOrange, modifier = Modifier.size(13.dp))
                        }
                    }
                    Text("第${record.episodeIndex}集", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text(
                        listOf(record.actualQualityLabel.ifBlank { record.quality }, CacheStorage.formatBytes(record.fileSizeBytes)).filter { it.isNotBlank() }.joinToString(" · "),
                        color = Muted, fontSize = 12.sp,
                    )
                }
            }
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("删除 ${picked.size} 集缓存？") },
        text = { Text("视频文件将从缓存目录中删除，无法恢复。") },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                downloads.deleteCompletedEpisodes(card.id, picked)
                picked = emptySet(); selecting = false
            }) { Text("删除", color = DangerRed) }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
    )
    if (showAdd) DownloadSheetHost(card, detail) { showAdd = false }
}
