package com.hongguo.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.withFrameMillis
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hongguo.download.DownloadSettings
import com.hongguo.download.DownloadTaskStatus
import com.hongguo.download.DownloadUiState
import com.hongguo.download.DownloadViewModel
import com.hongguo.download.DragSelectRangeMath
import com.hongguo.download.EpisodeDownloadRecord
import com.hongguo.download.estimateDownloadBytes
import com.hongguo.download.matchesRequestedQuality
import com.hongguo.download.normalizeQualityToken
import kotlinx.coroutines.CancellationException

private val QualityChoices = listOf("" to "自动最佳", "1080p" to "1080P", "720p" to "720P", "480p" to "480P")

/** An episode can be picked unless it is already cached at the requested quality or queued at it. */
internal fun isEpisodeDownloadSelectable(record: EpisodeDownloadRecord?, quality: String): Boolean = when {
    record == null -> true
    record.status == DownloadTaskStatus.COMPLETED -> !matchesRequestedQuality(record, quality)
    record.status.isQueuedOrActive -> normalizeQualityToken(record.quality) != normalizeQualityToken(quality)
    else -> true
}

/**
 * Bottom sheet that lets the user pick episodes to cache. Loads the episode list when [detail] is not yet known
 * (feed rail, search results) and hands the final selection to [DownloadViewModel].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadSheetHost(card: DramaCard, detail: DramaDetail?, onDismiss: () -> Unit) {
    val model: HongguoViewModel = viewModel()
    val downloads: DownloadViewModel = viewModel()
    val state by downloads.state.collectAsStateWithLifecycle()
    var loaded by remember(card.id) { mutableStateOf(detail) }
    var error by remember(card.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(card.id, detail) {
        if (detail != null) loaded = detail
        if (loaded == null) {
            try {
                loaded = model.loadDetailForDownload(card)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = readableFailure(failure, "获取剧集")
            }
        }
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = Canvas) {
        val ready = loaded
        when {
            ready != null -> EpisodeDownloadPicker(card, ready, state, downloads, onDismiss)
            error != null -> Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
                Text(error.orEmpty(), color = Muted, fontSize = 14.sp)
            }
            else -> Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Orange, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
            }
        }
    }
}

@Composable
private fun EpisodeDownloadPicker(
    card: DramaCard,
    detail: DramaDetail,
    state: DownloadUiState,
    downloads: DownloadViewModel,
    onDismiss: () -> Unit,
) {
    val episodes = detail.episodes
    val ids = remember(episodes) { episodes.map { it.id } }
    var quality by remember { mutableStateOf(normalizeQualityToken(state.settings.defaultQuality)) }
    var selected by remember(detail.id) { mutableStateOf<Set<String>>(emptySet()) }
    var quickMode by remember { mutableStateOf(false) }
    var endpointMode by remember { mutableStateOf(false) }
    var endpointStart by remember { mutableIntStateOf(-1) }
    var showRange by remember { mutableStateOf(false) }

    val selectable = remember(episodes, state.episodesMap, quality) {
        episodes.filter { isEpisodeDownloadSelectable(state.recordFor(detail.id, it.id), quality) }
            .mapTo(HashSet()) { it.id }
    }
    // Quality changes can make an already-selected episode unavailable.
    val effective = remember(selected, selectable) { selected.filterTo(LinkedHashSet()) { it in selectable } }

    val gridState = rememberLazyGridState()
    val haptics = LocalHapticFeedback.current
    var pointer by remember { mutableStateOf<Offset?>(null) }
    var gridHeight by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var anchor by remember { mutableIntStateOf(-1) }
    var lastPos by remember { mutableIntStateOf(-1) }
    var base by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selecting by remember { mutableStateOf(true) }

    fun indexAt(point: Offset): Int? = gridState.layoutInfo.visibleItemsInfo.firstOrNull {
        point.x >= it.offset.x && point.x < it.offset.x + it.size.width &&
            point.y >= it.offset.y && point.y < it.offset.y + it.size.height
    }?.index

    fun applyDrag(position: Int) {
        if (position == lastPos || anchor < 0) return
        lastPos = position
        selected = DragSelectRangeMath.applyDragRange(base, ids, selectable, anchor, position, selecting)
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    }

    fun beginDrag(point: Offset) {
        val index = indexAt(point) ?: return
        if (ids[index] !in selectable) return
        dragging = true
        pointer = point
        anchor = index
        lastPos = -1
        base = effective
        selecting = ids[index] !in effective
        applyDrag(index)
    }

    fun endDrag() {
        dragging = false
        pointer = null
        anchor = -1
        lastPos = -1
    }

    fun onCellTap(index: Int) {
        val id = ids[index]
        if (id !in selectable) return
        if (endpointMode) {
            if (endpointStart < 0) {
                endpointStart = index
                selected = effective + id
            } else {
                selected = DragSelectRangeMath.applyEndpointRange(effective, ids, selectable, endpointStart, index)
                endpointStart = -1
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            }
        } else {
            selected = if (id in effective) effective - id else effective + id
        }
    }

    LaunchedEffect(dragging) {
        if (!dragging) return@LaunchedEffect
        while (true) {
            withFrameMillis { }
            val point = pointer ?: continue
            val edge = 72f
            val speed = when {
                point.y < edge -> -(6f + 24f * ((edge - point.y) / edge).coerceIn(0f, 1f))
                point.y > gridHeight - edge -> 6f + 24f * ((point.y - (gridHeight - edge)) / edge).coerceIn(0f, 1f)
                else -> 0f
            }
            if (speed != 0f) {
                gridState.scrollBy(speed)
                indexAt(point)?.let(::applyDrag)
            }
        }
    }

    // Measure the provider's real track size once per drama/quality so 预计 mirrors actual files.
    LaunchedEffect(detail.id, quality) {
        downloads.requestSizeEstimate(detail.id, quality, episodes)
    }

    val chosen = remember(effective, episodes) { episodes.filter { it.id in effective } }
    val estimate = estimateDownloadBytes(chosen, detail.id, quality, state.sizeModel)
    val free = state.storageSummary.availableBytes

    Column(
        Modifier.fillMaxWidth().fillMaxHeight(0.9f).navigationBarsPadding().padding(horizontal = 16.dp)
            .testTag("episode_download_sheet"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("缓存《${detail.title.ifBlank { card.title }}》", color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Text(
            "共 ${episodes.size} 集 · 已缓存 ${state.completedCountForSeries(detail.id)} 集 · 保存到 ${state.storageSummary.displayPath}",
            color = Muted, fontSize = 12.sp, maxLines = 2,
        )
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QualityChoices.forEach { (key, label) ->
                SelectChip(label, quality == key) { quality = key }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectChip("全选未缓存", false) { selected = selectable; endpointStart = -1 }
            SelectChip("按区间", false) { showRange = true }
            SelectChip("清空", false) { selected = emptySet(); endpointStart = -1 }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ModeSwitch("滑动连选", quickMode, Modifier.weight(1f)) { quickMode = it; if (it) { endpointMode = false; endpointStart = -1 } }
            ModeSwitch("端点连选", endpointMode, Modifier.weight(1f)) { endpointMode = it; endpointStart = -1; if (it) quickMode = false }
        }
        Text(
            when {
                endpointMode && endpointStart >= 0 -> "已选起点第 ${episodes[endpointStart].index} 集，再点一集即选中整段"
                endpointMode -> "依次点击起点和终点集数，自动选中中间全部"
                quickMode -> "单指按住拖动即可连选，靠近上下边缘自动滚动"
                else -> "长按某一集后拖动连选，往回拖可取消；也可直接点选"
            },
            color = Muted, fontSize = 11.sp,
        )
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(54.dp),
            userScrollEnabled = !quickMode && !dragging,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 8.dp),
            modifier = Modifier.weight(1f).fillMaxWidth().onSizeChanged { gridHeight = it.height }
                .pointerInput(quickMode, selectable) {
                    if (quickMode) {
                        detectDragGestures(
                            onDragStart = { beginDrag(it) },
                            onDragEnd = { endDrag() },
                            onDragCancel = { endDrag() },
                        ) { change, _ ->
                            change.consume()
                            pointer = change.position
                            if (dragging) indexAt(change.position)?.let(::applyDrag)
                        }
                    } else {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { beginDrag(it) },
                            onDragEnd = { endDrag() },
                            onDragCancel = { endDrag() },
                        ) { change, _ ->
                            change.consume()
                            pointer = change.position
                            if (dragging) indexAt(change.position)?.let(::applyDrag)
                        }
                    }
                }
                .testTag("episode_download_grid"),
        ) {
            items(episodes, key = { it.id }) { episode ->
                val record = state.recordFor(detail.id, episode.id)
                val index = ids.indexOf(episode.id)
                EpisodeCell(
                    number = episode.index,
                    record = record,
                    selectable = episode.id in selectable,
                    selected = episode.id in effective,
                    anchor = endpointMode && endpointStart == index,
                    onClick = { onCellTap(index) },
                )
            }
        }
        Surface(color = CardSurface, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().border(1.dp, Line, RoundedCornerShape(18.dp))) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (chosen.isEmpty()) "未选择剧集" else "已选 ${chosen.size} 集 · 预计约 ${CacheStorage.formatBytes(estimate)}",
                        color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    )
                    val short = chosen.isNotEmpty() && free > 0 && estimate > free
                    Text(
                        "可用空间 ${CacheStorage.formatBytes(free)}" + if (short) "，可能不足" else "",
                        color = if (short) StatusWarn else Muted, fontSize = 11.sp,
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = if (chosen.isEmpty()) Cream else Orange,
                    modifier = Modifier.clip(CircleShape).testTag("episode_download_confirm")
                        .clickable(enabled = chosen.isNotEmpty()) {
                            downloads.enqueueEpisodes(card, detail, chosen, quality)
                            onDismiss()
                        },
                ) {
                    Text(
                        "开始缓存", color = if (chosen.isEmpty()) Muted else OnOrange, fontSize = 14.sp,
                        fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }

    if (showRange) RangeInputDialog(
        total = episodes.lastOrNull()?.index ?: episodes.size,
        onDismiss = { showRange = false },
        onConfirm = { from, to ->
            showRange = false
            val start = episodes.indexOfFirst { it.index >= from }.takeIf { it >= 0 } ?: return@RangeInputDialog
            val end = episodes.indexOfLast { it.index <= to }.takeIf { it >= start } ?: return@RangeInputDialog
            selected = DragSelectRangeMath.applyEndpointRange(effective, ids, selectable, start, end)
        },
    )
}

@Composable
private fun EpisodeCell(
    number: Int,
    record: EpisodeDownloadRecord?,
    selectable: Boolean,
    selected: Boolean,
    anchor: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val done = record?.status == DownloadTaskStatus.COMPLETED
    val busy = record != null && record.status != DownloadTaskStatus.COMPLETED && record.status.isQueuedOrActive
    val bg = when {
        selected -> Orange
        done -> StatusOkSoft
        busy -> StatusBlueSoft
        else -> Cream
    }
    val fg = when {
        selected -> OnOrange
        done -> StatusOk
        busy -> StatusBlue
        else -> Ink
    }
    Box(
        Modifier.aspectRatio(1f).clip(shape).background(bg)
            .then(if (anchor) Modifier.border(BorderStroke(2.dp, Orange), shape) else Modifier)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(number.toString(), color = fg.copy(alpha = if (selectable || selected) 1f else 0.75f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (done && !selected) Icon(AppIcons.Check, null, tint = StatusOk, modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).size(11.dp))
        if (busy && !selected) Icon(AppIcons.Download, null, tint = StatusBlue, modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).size(11.dp))
    }
}

@Composable
private fun SelectChip(label: String, active: Boolean, onClick: () -> Unit) {
    Surface(
        shape = CircleShape,
        color = if (active) SoftOrange else CardSurface,
        modifier = Modifier.clip(CircleShape).border(1.dp, if (active) Orange else Line, CircleShape).clickable(onClick = onClick),
    ) {
        Text(
            label, color = if (active) AccentInk else Ink, fontSize = 13.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun ModeSwitch(label: String, checked: Boolean, modifier: Modifier, onChange: (Boolean) -> Unit) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Ink, fontSize = 13.sp)
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.heightIn(max = 28.dp))
    }
}

@Composable
private fun RangeInputDialog(total: Int, onDismiss: () -> Unit, onConfirm: (Int, Int) -> Unit) {
    var from by remember { mutableStateOf("1") }
    var to by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("按区间选择") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("结束集数留空表示直到最后一集（共 $total 集）", color = Muted, fontSize = 12.sp)
                OutlinedTextField(
                    from, { from = it.filter(Char::isDigit).take(4) }, singleLine = true, label = { Text("起始集") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    to, { to = it.filter(Char::isDigit).take(4) }, singleLine = true, label = { Text("结束集") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val start = from.toIntOrNull()?.coerceAtLeast(1) ?: 1
                val end = to.toIntOrNull() ?: total
                onConfirm(minOf(start, end), maxOf(start, end))
            }) { Text("选择") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
