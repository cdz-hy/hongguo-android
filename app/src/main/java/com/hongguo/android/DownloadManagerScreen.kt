package com.hongguo.android

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hongguo.download.CachedDramaGroup
import com.hongguo.download.DownloadTaskStatus
import com.hongguo.download.DownloadUiState
import com.hongguo.download.DownloadViewModel
import com.hongguo.download.EpisodeDownloadRecord

private val DownloadMotionEase = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/** Stand-alone 离线缓存 page opened from 我的 / 存储设置 / the download notification. */
@Composable
internal fun DownloadManagerScreen(model: HongguoViewModel, downloads: DownloadViewModel, onBack: () -> Unit) {
    val navClearance = LocalNavClearance.current
    Column(Modifier.fillMaxSize().testTag("downloads_screen").padding(horizontal = 16.dp)) {
        PageHeader("离线缓存", "返回", "downloads_back", onBack)
        OfflineCacheContent(
            model = model,
            downloads = downloads,
            modifier = Modifier.weight(1f),
            bottomPadding = 16.dp + navClearance,
            isActiveTab = true,
            onSelectingChange = {},
        )
    }
}

/** The same manager embedded as the 缓存 tab of 片单. */
@Composable
internal fun OfflineCacheTabContent(
    model: HongguoViewModel,
    downloads: DownloadViewModel,
    modifier: Modifier = Modifier,
    bottomPadding: Dp = 0.dp,
    isActiveTab: Boolean = true,
    onSelectingChange: (Boolean) -> Unit = {},
) {
    OfflineCacheContent(model, downloads, modifier, bottomPadding, isActiveTab, onSelectingChange)
}

@Composable
private fun OfflineCacheContent(
    model: HongguoViewModel,
    downloads: DownloadViewModel,
    modifier: Modifier,
    bottomPadding: Dp,
    isActiveTab: Boolean,
    onSelectingChange: (Boolean) -> Unit,
) {
    val state by downloads.state.collectAsStateWithLifecycle()
    // Open directly on 已缓存 when nothing is currently queued so cached dramas are shown immediately.
    var userPickedTab by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableIntStateOf(if (state.queueTasks.isEmpty() && state.dramas.isNotEmpty()) 1 else 0) }
    LaunchedEffect(state.queueTasks.isEmpty(), state.dramas.isNotEmpty()) {
        if (!userPickedTab && state.queueTasks.isEmpty() && state.dramas.isNotEmpty()) {
            tab = 1
        }
    }
    var openedSeries by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { downloads.reconcileMissingFiles() }
    val group = state.dramas.firstOrNull { it.drama.card.id == openedSeries }
    // Keep the last opened drama alive briefly so exiting DramaOfflineEpisodes animates out cleanly.
    var lastOpenedGroup by remember { mutableStateOf<CachedDramaGroup?>(null) }
    SideEffect {
        if (group != null) lastOpenedGroup = group
    }
    val pageActive = LocalPageActive.current && isActiveTab
    BackHandler(enabled = pageActive && group != null) { openedSeries = null }
    // A drama that lost its last episode disappears from the list; leave its detail view too.
    LaunchedEffect(state.dramas, openedSeries) {
        if (openedSeries != null && group == null) openedSeries = null
    }

    AnimatedContent(
        targetState = group?.drama?.card?.id,
        modifier = modifier.fillMaxWidth(),
        transitionSpec = {
            if (targetState != null && initialState == null) {
                (slideInHorizontally(tween(240, easing = DownloadMotionEase)) { it / 3 } + fadeIn(tween(200)))
                    .togetherWith(slideOutHorizontally(tween(220, easing = DownloadMotionEase)) { -it / 6 } + fadeOut(tween(150)))
            } else if (targetState == null && initialState != null) {
                (slideInHorizontally(tween(220, easing = DownloadMotionEase)) { -it / 6 } + fadeIn(tween(180)))
                    .togetherWith(slideOutHorizontally(tween(220, easing = DownloadMotionEase)) { it / 3 } + fadeOut(tween(150)))
            } else {
                fadeIn(tween(180)).togetherWith(fadeOut(tween(140)))
            }
        },
        label = "offline_cache_drill",
    ) { seriesId ->
        val activeGroup = if (seriesId != null) {
            state.dramas.firstOrNull { it.drama.card.id == seriesId } ?: lastOpenedGroup?.takeIf { it.drama.card.id == seriesId }
        } else null
        if (activeGroup != null) {
            DramaOfflineEpisodes(
                group = activeGroup,
                state = state,
                model = model,
                downloads = downloads,
                bottomPadding = bottomPadding,
                pageActive = pageActive,
                onSelectingChange = onSelectingChange,
                onBack = { openedSeries = null },
            )
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                StorageSummaryCard(state, onSettings = model::openDownloadSettings)
                val hasWifiWaiting = state.queueTasks.any { it.status == DownloadTaskStatus.WAITING_WIFI }
                AnimatedVisibility(
                    visible = hasWifiWaiting,
                    enter = fadeIn(tween(180)) + expandVertically(tween(220, easing = DownloadMotionEase)),
                    exit = fadeOut(tween(140)) + shrinkVertically(tween(180, easing = DownloadMotionEase)),
                ) {
                    WifiWaitingBanner(onAllowCellular = downloads::allowCellularOnceAndResume)
                }
                val tabIndicator = rememberTabIndicator()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(CircleShape)
                        .background(Cream)
                        .padding(3.dp)
                        .slidingPill(tabIndicator, tab, CardSurface, corner = 18.dp)
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    ManagerTab(
                        label = "正在缓存 (${state.queueTasks.size})",
                        selected = tab == 0,
                        tag = "downloads_tab_queue",
                        modifier = Modifier.weight(1f).tabAnchor(tabIndicator, 0),
                    ) {
                        userPickedTab = true
                        tab = 0
                    }
                    ManagerTab(
                        label = "已缓存 (${state.completedSeriesCount} 部)",
                        selected = tab == 1,
                        tag = "downloads_tab_done",
                        modifier = Modifier.weight(1f).tabAnchor(tabIndicator, 1),
                    ) {
                        userPickedTab = true
                        tab = 1
                    }
                }
                AnimatedContent(
                    targetState = tab,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    transitionSpec = {
                        val forward = targetState > initialState
                        val enter = slideInHorizontally(tween(200, easing = DownloadMotionEase)) { if (forward) it / 8 else -it / 8 } +
                            fadeIn(tween(180))
                        val exit = slideOutHorizontally(tween(160, easing = DownloadMotionEase)) { if (forward) -it / 8 else it / 8 } +
                            fadeOut(tween(130))
                        enter.togetherWith(exit)
                    },
                    label = "offline_cache_tab",
                ) { currentTab ->
                    if (currentTab == 0) QueueList(state, downloads, bottomPadding)
                    else CachedList(state, bottomPadding) { openedSeries = it }
                }
            }
        }
    }
}

@Composable
private fun WifiWaitingBanner(onAllowCellular: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(SoftOrange)
            .border(1.dp, AccentBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(AppIcons.Wifi, null, Modifier.size(18.dp), tint = AccentInk)
        Text("当前为移动网络，已按设置等待 Wi-Fi", color = Ink, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Surface(
            shape = CircleShape,
            color = CardSurface,
            modifier = Modifier.clip(CircleShape).clickable(onClick = onAllowCellular),
        ) {
            Text(
                "流量继续",
                color = AccentInk,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
    }
}

@Composable
private fun StorageSummaryCard(state: DownloadUiState, onSettings: () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Surface(color = CardSurface, shape = shape, modifier = Modifier.fillMaxWidth().border(1.dp, Line, shape)) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        colors = listOf(SoftOrange.copy(alpha = 0.35f), CardSurface, CardSurface),
                    ),
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("离线缓存占用", color = Muted, fontSize = 12.sp)
                    Text(
                        CacheStorage.formatBytes(state.totalOfflineBytes),
                        color = Ink, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold,
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = Cream,
                    modifier = Modifier.clip(CircleShape).testTag("downloads_settings").clickable(onClick = onSettings),
                ) {
                    Row(
                        Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(AppIcons.Settings, contentDescription = null, tint = Ink, modifier = Modifier.size(15.dp))
                        Text("下载设置", color = Ink, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
            // Totals stay on one line so the card keeps the same height while a queue runs.
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                SummaryStat("已缓存", "${state.completedEpisodeCount} 集")
                SummaryStat("进行中", "${state.activeCount + state.queuedCount}")
                SummaryStat("剧集", "${state.completedSeriesCount} 部")
            }
            AnimatedVisibility(
                visible = state.activeCount + state.queuedCount > 0,
                enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                exit = fadeOut(tween(140)) + shrinkVertically(tween(180)),
            ) {
                val animatedOverall by animateFloatAsState(
                    targetValue = state.overallProgress.coerceIn(0f, 1f),
                    animationSpec = tween(220),
                    label = "downloads_overall_progress",
                )
                LinearProgressIndicator(
                    progress = { animatedOverall },
                    color = Orange,
                    trackColor = Cream,
                    gapSize = 0.dp,
                    drawStopIndicator = {},
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(AppIcons.Folder, contentDescription = null, tint = Muted, modifier = Modifier.size(14.dp))
                Text(
                    "${state.storageSummary.displayPath} · 可用 ${CacheStorage.formatBytes(state.storageSummary.availableBytes)}",
                    color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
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
    val labelColor by animatedTabColor(selected, Ink, Muted)
    Box(
        modifier = modifier
            .clip(CircleShape)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, color = labelColor, fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp),
        )
    }
}

@Composable
private fun EmptyHint(icon: ImageVector, title: String, subtitle: String) {
    Column(
        Modifier.fillMaxWidth().padding(top = 56.dp, start = 20.dp, end = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier.size(60.dp).clip(CircleShape).background(Cream),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = Muted, modifier = Modifier.size(28.dp))
        }
        Text(title, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text(subtitle, color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun QueueList(state: DownloadUiState, downloads: DownloadViewModel, bottomPadding: Dp) {
    var confirmClear by remember { mutableStateOf(false) }
    if (state.queueTasks.isEmpty()) {
        EmptyHint(AppIcons.Download, "没有正在缓存的剧集", "在剧集详情页或播放页「更多设置」中可选择集数缓存")
        return
    }
    val hasRunning = state.queueTasks.any { it.status.isQueuedOrActive }
    val hasPaused = state.queueTasks.any { it.status == DownloadTaskStatus.PAUSED || it.status == DownloadTaskStatus.WAITING_WIFI }
    val failedCount = state.queueTasks.count { it.status == DownloadTaskStatus.FAILED || it.status == DownloadTaskStatus.INSUFFICIENT_SPACE }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val speed = if (state.totalSpeedBytesPerSec > 0) " · ${CacheStorage.formatBytes(state.totalSpeedBytesPerSec)}/s" else ""
            Text(
                "共 ${state.queueTasks.size} 项$speed",
                color = Muted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            DangerAction("清空") { confirmClear = true }
        }
        if (hasRunning || hasPaused || failedCount > 0) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasRunning) SmallAction("全部暂停", downloads::pauseAll)
                if (hasPaused) SmallAction("全部继续", downloads::resumeAll)
                if (failedCount > 0) {
                    Surface(
                        shape = CircleShape,
                        color = SoftOrange,
                        modifier = Modifier.clip(CircleShape).clickable { downloads.retryFailed() },
                    ) {
                        Text(
                            "重试失败($failedCount)",
                            color = AccentInk,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.queueTasks, key = { it.key }) { task ->
                QueueRow(task, downloads, Modifier.animateItem())
            }
        }
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("清空缓存队列？") },
        text = { Text("未完成的任务将被取消，已缓存完成的剧集不受影响。") },
        confirmButton = { TextButton(onClick = { confirmClear = false; downloads.clearQueue() }) { Text("清空", color = DangerRed) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
    )
}

@Composable
private fun QueueRow(task: EpisodeDownloadRecord, downloads: DownloadViewModel, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(16.dp)
    val running = task.status.isQueuedOrActive
    val failed = task.status == DownloadTaskStatus.FAILED || task.status == DownloadTaskStatus.INSUFFICIENT_SPACE
    val progressColor by animateColorAsState(
        targetValue = when {
            failed -> DangerRed
            task.status == DownloadTaskStatus.RESOLVING -> StatusBlue
            running -> Orange
            else -> Muted.copy(alpha = 0.55f)
        },
        animationSpec = tween(180),
        label = "queue_progress_color",
    )
    val animatedProgress by animateFloatAsState(
        targetValue = task.progressFraction.coerceIn(0f, 1f),
        animationSpec = tween(220),
        label = "queue_progress",
    )
    Surface(color = CardSurface, shape = shape, modifier = modifier.fillMaxWidth().border(1.dp, Line, shape)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "${task.folderName} · 第${task.episodeIndex}集",
                        color = Ink,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val detail = buildString {
                        append(task.status.label)
                        if (task.status == DownloadTaskStatus.DOWNLOADING && task.totalBytes > 0) {
                            append(" · ${CacheStorage.formatBytes(task.downloadedBytes)}/${CacheStorage.formatBytes(task.totalBytes)}")
                            if (task.speedBytesPerSec > 0) append(" · ${CacheStorage.formatBytes(task.speedBytesPerSec)}/s")
                        }
                        task.errorMessage?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
                    }
                    Text(
                        detail,
                        color = when {
                            failed -> StatusWarn
                            task.errorMessage?.contains("自动重试") == true -> StatusBlue
                            else -> Muted
                        },
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val actionLabel = when {
                    running -> "暂停"
                    failed -> "重试"
                    else -> "继续"
                }
                SmallAction(actionLabel) {
                    if (running) downloads.pauseEpisode(task.seriesId, task.episodeId)
                    else downloads.resumeEpisode(task.seriesId, task.episodeId)
                }
                SmallAction("取消") { downloads.cancelAndRemoveTask(task.seriesId, task.episodeId) }
            }
            LinearProgressIndicator(
                progress = { animatedProgress },
                color = progressColor,
                trackColor = Cream,
                gapSize = 0.dp,
                drawStopIndicator = {},
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
            )
        }
    }
}

@Composable
private fun SmallAction(label: String, onClick: () -> Unit) {
    Surface(shape = CircleShape, color = Cream, modifier = Modifier.clip(CircleShape).clickable(onClick = onClick)) {
        Text(label, color = Ink, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp))
    }
}

/** Red follows the palette's darkness so delete actions stay legible in every theme and in dark mode. */
private val DangerRed: Color @Composable get() =
    if (Canvas.luminance() < 0.45f) Color(0xFFFF7A75) else Color(0xFFD92D20)

private val DangerRedFill: Color @Composable get() =
    if (Canvas.luminance() < 0.45f) Color(0xFFD93830) else Color(0xFFD92D20)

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
    bottomPadding: Dp,
    onOpen: (String) -> Unit,
) {
    if (state.dramas.isEmpty()) {
        EmptyHint(AppIcons.DownloadDone, "暂无已缓存短剧", "在详情页或播放页点击「缓存」后，离线也能随时观看")
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(state.dramas, key = { it.drama.card.id }) { group ->
            val seriesId = group.drama.card.id
            val totalEpisodes = maxOf(group.drama.card.episodeCount, group.drama.detail.episodes.size, group.completedEpisodes.size)
            val completionRatio = if (totalEpisodes > 0) (group.completedEpisodes.size.toFloat() / totalEpisodes).coerceIn(0f, 1f) else 0f
            val animatedRatio by animateFloatAsState(completionRatio, tween(240), label = "cached_ratio_$seriesId")
            val seriesQueue = state.queueTasks.filter { it.seriesId == seriesId }
            val seriesActive = seriesQueue.count { it.status.isQueuedOrActive }
            val seriesFailed = seriesQueue.count { it.status == DownloadTaskStatus.FAILED || it.status == DownloadTaskStatus.INSUFFICIENT_SPACE }
            val seriesPaused = seriesQueue.count { it.status == DownloadTaskStatus.PAUSED || it.status == DownloadTaskStatus.WAITING_WIFI }
            val statusSummary = buildList {
                if (seriesActive > 0) add("缓存中 $seriesActive")
                if (seriesPaused > 0) add("已暂停 $seriesPaused")
                if (seriesFailed > 0) add("失败 $seriesFailed")
            }.joinToString(" · ")

            val shape = RoundedCornerShape(18.dp)
            Surface(
                color = CardSurface,
                shape = shape,
                modifier = Modifier
                    .fillMaxWidth()
                    .animateItem()
                    .border(1.dp, Line, shape)
                    .clip(shape)
                    .clickable(role = Role.Button) { onOpen(seriesId) },
            ) {
                Row(
                    Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Cover(
                        url = group.drama.card.cover,
                        title = group.drama.card.title,
                        modifier = Modifier
                            .width(62.dp)
                            .aspectRatio(DramaPosterRatio)
                            .clip(RoundedCornerShape(11.dp)),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            group.drama.card.title,
                            color = Ink,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "已缓存 ${group.completedEpisodes.size}/$totalEpisodes 集 · ${CacheStorage.formatBytes(group.totalBytes)}",
                            color = Muted,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        LinearProgressIndicator(
                            progress = { animatedRatio },
                            color = if (seriesActive > 0) Orange else StatusOk.copy(alpha = 0.85f),
                            trackColor = Cream,
                            gapSize = 0.dp,
                            drawStopIndicator = {},
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                        )
                        if (statusSummary.isNotEmpty()) {
                            Text(
                                statusSummary,
                                color = when {
                                    seriesFailed > 0 -> StatusWarn
                                    seriesActive > 0 -> AccentInk
                                    else -> Muted
                                },
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Icon(AppIcons.ChevronRight, contentDescription = null, tint = Muted, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun DramaOfflineEpisodes(
    group: CachedDramaGroup,
    state: DownloadUiState,
    model: HongguoViewModel,
    downloads: DownloadViewModel,
    bottomPadding: Dp,
    pageActive: Boolean,
    onSelectingChange: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val card = group.drama.card
    val detail = group.drama.detail
    var selecting by rememberSaveable(card.id) { mutableStateOf(false) }
    var gridView by rememberSaveable { mutableStateOf(false) }
    var picked by remember(card.id) { mutableStateOf<Set<String>>(emptySet()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmDeleteSeries by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }

    val episodes = remember(group.completedEpisodes) { group.completedEpisodes.sortedBy { it.episodeIndex } }
    val episodeIds = remember(episodes) { episodes.mapTo(HashSet()) { it.episodeId } }
    // Drop any IDs whose files were deleted externally so multi-select counts stay accurate.
    LaunchedEffect(episodeIds) {
        val pruned = picked.filterTo(LinkedHashSet()) { it in episodeIds }
        if (pruned.size != picked.size) picked = pruned
    }
    LaunchedEffect(selecting) { onSelectingChange(selecting) }
    DisposableEffect(Unit) { onDispose { onSelectingChange(false) } }
    // Exit multi-select mode first on system Back before leaving the drama's episode list.
    BackHandler(enabled = pageActive && selecting && !confirmDelete && !confirmDeleteSeries) {
        selecting = false
        picked = emptySet()
    }

    val totalEpisodes = maxOf(card.episodeCount, detail.episodes.size, episodes.size)
    val seriesQueue = remember(state.queueTasks, card.id) { state.queueTasks.filter { it.seriesId == card.id } }
    val seriesActive = seriesQueue.count { it.status.isQueuedOrActive }
    val seriesPaused = seriesQueue.count { it.status == DownloadTaskStatus.PAUSED || it.status == DownloadTaskStatus.WAITING_WIFI }
    val seriesFailed = seriesQueue.count { it.status == DownloadTaskStatus.FAILED || it.status == DownloadTaskStatus.INSUFFICIENT_SPACE }

    fun playRecord(record: EpisodeDownloadRecord) {
        val pos = detail.episodes.indexOfFirst { it.id == record.episodeId }.coerceAtLeast(0)
        model.openOfflineDrama(card, detail, pos)
    }

    fun togglePicked(episodeId: String) {
        picked = if (episodeId in picked) picked - episodeId else picked + episodeId
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Top bar
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallAction("返回", onBack)
            Text(
                card.title,
                color = Ink,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            SmallAction(if (selecting) "退出多选" else "多选") {
                selecting = !selecting
                picked = emptySet()
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(top = 2.dp, bottom = if (selecting) 12.dp else bottomPadding),
        ) {
            // Hero summary card
            item(key = "series_hero") {
                Box(Modifier.padding(bottom = 12.dp)) {
                    SeriesDetailHeroCard(
                        card = card,
                        cachedCount = episodes.size,
                        totalEpisodes = totalEpisodes,
                        totalBytes = group.totalBytes,
                        firstEpisodeIndex = episodes.firstOrNull()?.episodeIndex,
                        activeCount = seriesActive,
                        pausedCount = seriesPaused,
                        failedCount = seriesFailed,
                        onPlayFirst = { episodes.firstOrNull()?.let(::playRecord) },
                        onDownloadMore = { showAdd = true },
                        onPauseSeries = { downloads.pauseSeries(card.id) },
                        onResumeSeries = { downloads.resumeSeries(card.id) },
                        onRetryFailed = { downloads.retryFailed(card.id) },
                        onDeleteSeries = { confirmDeleteSeries = true },
                    )
                }
            }

            // Section header + list / grid switcher
            item(key = "section_header") {
                val modeIndicator = rememberTabIndicator()
                Row(
                    Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("已缓存剧集", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "${episodes.size} 集 · ${CacheStorage.formatBytes(group.totalBytes)}",
                            color = Muted,
                            fontSize = 12.sp,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Cream)
                            .padding(2.dp)
                            .slidingPill(modeIndicator, gridView, CardSurface, corner = 14.dp)
                            .selectableGroup(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ViewModePill(
                            icon = AppIcons.FormatListBulleted,
                            selected = !gridView,
                            contentDescription = "列表视图",
                            modifier = Modifier.tabAnchor(modeIndicator, false),
                            onClick = { gridView = false },
                        )
                        ViewModePill(
                            icon = AppIcons.Grid,
                            selected = gridView,
                            contentDescription = "网格视图",
                            modifier = Modifier.tabAnchor(modeIndicator, true),
                            onClick = { gridView = true },
                        )
                    }
                }
            }

            if (gridView) {
                val rows = episodes.chunked(4)
                itemsIndexed(rows, key = { _, r -> "grid_${r.first().episodeId}" }) { rowIdx, rowItems ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateItem()
                            .padding(bottom = if (rowIdx < rows.lastIndex) 8.dp else 0.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rowItems.forEach { record ->
                            val on = record.episodeId in picked
                            EpisodeGridTile(
                                record = record,
                                selecting = selecting,
                                checked = on,
                                modifier = Modifier.weight(1f),
                                onClick = { if (selecting) togglePicked(record.episodeId) else playRecord(record) },
                            )
                        }
                        repeat(4 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            } else {
                // Virtualized grouped card so 300+ episode dramas stay fluid without eager Column layout.
                itemsIndexed(episodes, key = { _, r -> "list_${r.episodeId}" }) { idx, record ->
                    val on = record.episodeId in picked
                    val isFirst = idx == 0
                    val isLast = idx == episodes.lastIndex
                    val itemShape = when {
                        isFirst && isLast -> RoundedCornerShape(18.dp)
                        isFirst -> RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
                        isLast -> RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp)
                        else -> RectangleShape
                    }
                    val borderColor = Line
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateItem()
                            .clip(itemShape)
                            .background(CardSurface, itemShape)
                            .groupedCardBorder(isFirst, isLast, borderColor, 18.dp),
                    ) {
                        EpisodeListRow(
                            record = record,
                            selecting = selecting,
                            checked = on,
                            onClick = { if (selecting) togglePicked(record.episodeId) else playRecord(record) },
                        )
                        if (!isLast) {
                            HorizontalDivider(
                                color = Line.copy(alpha = 0.55f),
                                modifier = Modifier.padding(start = 54.dp, end = 14.dp),
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = selecting,
            enter = fadeIn(tween(180)) + expandVertically(tween(220, easing = DownloadMotionEase)),
            exit = fadeOut(tween(140)) + shrinkVertically(tween(180, easing = DownloadMotionEase)),
        ) {
            val allPicked = episodes.isNotEmpty() && picked.size >= episodes.size
            Surface(
                color = CardSurface,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = bottomPadding)
                    .border(1.dp, Line, RoundedCornerShape(16.dp)),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    SmallAction(if (allPicked) "取消全选" else "全选") {
                        picked = if (allPicked) emptySet() else episodes.mapTo(LinkedHashSet()) { it.episodeId }
                    }
                    Button(
                        enabled = picked.isNotEmpty(),
                        onClick = { confirmDelete = true },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = DangerRedFill,
                            contentColor = Color.White,
                            disabledContainerColor = Cream,
                            disabledContentColor = Muted,
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Icon(AppIcons.Delete, null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            if (picked.isEmpty()) "删除所选" else "删除所选 (${picked.size} 集)",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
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
                picked = emptySet()
                selecting = false
            }) { Text("删除", color = DangerRed) }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
    )

    if (confirmDeleteSeries) AlertDialog(
        onDismissRequest = { confirmDeleteSeries = false },
        title = { Text("删除《${card.title}》的全部缓存？") },
        text = { Text("将删除已缓存的 ${episodes.size} 集视频文件，释放 ${CacheStorage.formatBytes(group.totalBytes)}。") },
        confirmButton = {
            TextButton(onClick = {
                confirmDeleteSeries = false
                downloads.deleteSeries(card.id)
                onBack()
            }) { Text("全部删除", color = DangerRed) }
        },
        dismissButton = { TextButton(onClick = { confirmDeleteSeries = false }) { Text("取消") } },
    )

    if (showAdd) DownloadSheetHost(card, detail) { showAdd = false }
}

@Composable
private fun SeriesDetailHeroCard(
    card: DramaCard,
    cachedCount: Int,
    totalEpisodes: Int,
    totalBytes: Long,
    firstEpisodeIndex: Int?,
    activeCount: Int,
    pausedCount: Int,
    failedCount: Int,
    onPlayFirst: () -> Unit,
    onDownloadMore: () -> Unit,
    onPauseSeries: () -> Unit,
    onResumeSeries: () -> Unit,
    onRetryFailed: () -> Unit,
    onDeleteSeries: () -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    val ratio = if (totalEpisodes > 0) (cachedCount.toFloat() / totalEpisodes).coerceIn(0f, 1f) else 0f
    val queueSummary = buildList {
        if (activeCount > 0) add("缓存中 $activeCount")
        if (pausedCount > 0) add("已暂停 $pausedCount")
        if (failedCount > 0) add("失败 $failedCount")
    }.joinToString(" · ")

    Surface(shape = shape, color = CardSurface, modifier = Modifier.fillMaxWidth().border(1.dp, Line, shape)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        colors = listOf(SoftOrange.copy(alpha = 0.5f), CardSurface, CardSurface),
                    ),
                )
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Cover(
                    url = card.cover,
                    title = card.title,
                    modifier = Modifier
                        .width(70.dp)
                        .aspectRatio(DramaPosterRatio)
                        .clip(RoundedCornerShape(12.dp))
                        .border(1.dp, Line.copy(alpha = 0.7f), RoundedCornerShape(12.dp)),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        card.title,
                        color = Ink,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "已缓存 $cachedCount/$totalEpisodes 集 · ${CacheStorage.formatBytes(totalBytes)}",
                        color = Muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                    val animatedRatio by animateFloatAsState(ratio, tween(240), label = "series_hero_ratio")
                    LinearProgressIndicator(
                        progress = { animatedRatio },
                        color = if (activeCount > 0) Orange else StatusOk,
                        trackColor = Line.copy(alpha = 0.7f),
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                    )
                    if (queueSummary.isNotEmpty()) {
                        Text(
                            queueSummary,
                            color = if (failedCount > 0) StatusWarn else AccentInk,
                            fontSize = 11.sp,
                            maxLines = 1,
                        )
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (firstEpisodeIndex != null) {
                    Button(
                        onClick = onPlayFirst,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = OnOrange),
                        modifier = Modifier.weight(1.15f).height(40.dp),
                    ) {
                        Icon(AppIcons.PlayFilled, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("播放第 $firstEpisodeIndex 集", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(SoftOrange)
                        .clickable(role = Role.Button, onClick = onDownloadMore),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(AppIcons.Add, null, Modifier.size(16.dp), tint = AccentInk)
                    Spacer(Modifier.width(4.dp))
                    Text("缓存更多", color = AccentInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(DangerRedSoft)
                        .clickable(role = Role.Button, onClickLabel = "删除整剧", onClick = onDeleteSeries),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(AppIcons.Delete, contentDescription = "删除整剧", tint = DangerRed, modifier = Modifier.size(18.dp))
                }
            }

            if (activeCount > 0 || pausedCount > 0 || failedCount > 0) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (activeCount > 0) SeriesQueueChip("暂停本剧", AppIcons.Pause, Ink, onPauseSeries)
                    else if (pausedCount > 0) SeriesQueueChip("继续本剧", AppIcons.Play, AccentInk, onResumeSeries)
                    if (failedCount > 0) SeriesQueueChip("重试失败($failedCount)", AppIcons.Refresh, StatusWarn, onRetryFailed)
                }
            }
        }
    }
}

@Composable
private fun SeriesQueueChip(label: String, icon: ImageVector, tint: Color, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(CardSurface)
            .border(1.dp, Line, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(icon, null, Modifier.size(13.dp), tint = tint)
        Text(label, color = tint, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun ViewModePill(
    icon: ImageVector,
    selected: Boolean,
    contentDescription: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val tint by animatedTabColor(selected, AccentInk, Muted)
    Box(
        modifier = modifier
            .size(28.dp)
            .clip(CircleShape)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(15.dp))
    }
}

/** Draws a continuous 1.dp grouped-card perimeter across lazy list items without double horizontal seams. */
private fun Modifier.groupedCardBorder(
    isFirst: Boolean,
    isLast: Boolean,
    color: Color,
    corner: Dp,
): Modifier = drawWithContent {
    drawContent()
    val stroke = 1.dp.toPx()
    val half = stroke / 2f
    val r = corner.toPx()
    when {
        isFirst && isLast -> drawRoundRect(
            color = color,
            topLeft = Offset(half, half),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius((r - half).coerceAtLeast(0f)),
            style = Stroke(stroke),
        )
        isFirst -> clipRect(top = 0f, left = 0f, right = size.width, bottom = size.height) {
            drawRoundRect(
                color = color,
                topLeft = Offset(half, half),
                size = Size(size.width - stroke, size.height + r),
                cornerRadius = CornerRadius((r - half).coerceAtLeast(0f)),
                style = Stroke(stroke),
            )
        }
        isLast -> clipRect(top = 0f, left = 0f, right = size.width, bottom = size.height) {
            drawRoundRect(
                color = color,
                topLeft = Offset(half, -r),
                size = Size(size.width - stroke, size.height + r - half),
                cornerRadius = CornerRadius((r - half).coerceAtLeast(0f)),
                style = Stroke(stroke),
            )
        }
        else -> {
            drawLine(color, Offset(half, 0f), Offset(half, size.height), stroke)
            drawLine(color, Offset(size.width - half, 0f), Offset(size.width - half, size.height), stroke)
        }
    }
}

@Composable
private fun EpisodeListRow(
    record: EpisodeDownloadRecord,
    selecting: Boolean,
    checked: Boolean,
    onClick: () -> Unit,
) {
    val rowBg by animateColorAsState(
        targetValue = if (selecting && checked) SoftOrange.copy(alpha = 0.65f) else Color.Transparent,
        animationSpec = tween(150),
        label = "episode_row_bg",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (selecting) {
            SelectionCircle(checked)
        } else {
            Box(
                modifier = Modifier.size(28.dp).clip(CircleShape).background(SoftOrange),
                contentAlignment = Alignment.Center,
            ) {
                Icon(AppIcons.PlayFilled, null, tint = AccentInk, modifier = Modifier.size(13.dp))
            }
        }
        Text(
            "第 ${record.episodeIndex} 集",
            color = Ink,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        Text(
            listOf(record.actualQualityLabel.ifBlank { record.quality }, CacheStorage.formatBytes(record.fileSizeBytes))
                .filter { it.isNotBlank() }
                .joinToString(" · "),
            color = Muted,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun EpisodeGridTile(
    record: EpisodeDownloadRecord,
    selecting: Boolean,
    checked: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val active = selecting && checked
    val bg by animateColorAsState(if (active) SoftOrange else CardSurface, tween(150), label = "grid_tile_bg")
    val border by animateColorAsState(if (active) Orange else Line, tween(150), label = "grid_tile_border")
    val titleColor by animateColorAsState(if (active) AccentInk else Ink, tween(150), label = "grid_tile_ink")
    Surface(
        shape = shape,
        color = bg,
        modifier = modifier
            .clip(shape)
            .border(1.dp, border, shape)
            .clickable(onClick = onClick),
    ) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 10.dp)) {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    "${record.episodeIndex}",
                    color = titleColor,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    CacheStorage.formatBytes(record.fileSizeBytes),
                    color = Muted,
                    fontSize = 10.sp,
                    maxLines = 1,
                )
            }
            if (selecting) {
                Box(Modifier.align(Alignment.TopEnd)) {
                    SelectionCircle(checked, size = 16.dp)
                }
            }
        }
    }
}

@Composable
private fun SelectionCircle(checked: Boolean, size: Dp = 20.dp) {
    val bg by animateColorAsState(if (checked) Orange else Color.Transparent, tween(150), label = "sel_bg")
    val border by animateColorAsState(if (checked) Orange else Muted.copy(alpha = 0.55f), tween(150), label = "sel_border")
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(bg)
            .border(1.5.dp, border, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) Icon(AppIcons.Check, null, tint = OnOrange, modifier = Modifier.size(size * 0.65f))
    }
}
