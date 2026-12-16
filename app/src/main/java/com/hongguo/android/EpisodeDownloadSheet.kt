package com.hongguo.android

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hongguo.download.DownloadTaskStatus
import com.hongguo.download.DownloadUiState
import com.hongguo.download.DownloadViewModel
import com.hongguo.download.DragSelectRangeMath
import com.hongguo.download.EpisodeDownloadRecord
import com.hongguo.download.estimateDownloadBytes
import com.hongguo.download.matchesRequestedQuality
import com.hongguo.download.normalizeQualityToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val QualityChoices = listOf("" to "自动最佳", "1080p" to "1080P", "720p" to "720P", "480p" to "480P")
private const val QUICK_BATCH_COUNT = 20
private const val EPISODE_SEGMENT_SIZE = 50

private enum class PickerSelectionMode(val label: String) {
    TAP("点选"),
    DRAG("滑动连选"),
    ENDPOINT("端点连选"),
}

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
internal fun DownloadSheetHost(
    card: DramaCard,
    detail: DramaDetail?,
    currentEpisodeIndex: Int = -1,
    onDismiss: () -> Unit,
) {
    val model: HongguoViewModel = viewModel()
    val downloads: DownloadViewModel = viewModel()
    val state by downloads.state.collectAsStateWithLifecycle()
    var loaded by remember(card.id) { mutableStateOf(detail) }
    var error by remember(card.id) { mutableStateOf<String?>(null) }
    var retryTick by remember(card.id) { mutableIntStateOf(0) }
    LaunchedEffect(card.id, detail, retryTick) {
        if (detail != null) {
            loaded = detail
            error = null
        }
        if (loaded == null) {
            error = null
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
        ImmersiveDialogWindow()
        val ready = loaded
        when {
            ready != null -> EpisodeDownloadPicker(card, ready, currentEpisodeIndex, state, downloads, onDismiss)
            error != null -> Column(
                modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(error.orEmpty(), color = Muted, fontSize = 14.sp, textAlign = TextAlign.Center)
                Button(
                    onClick = { retryTick++ },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = OnOrange),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                ) {
                    Text("重试", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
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
    currentEpisodeIndex: Int,
    state: DownloadUiState,
    downloads: DownloadViewModel,
    onDismiss: () -> Unit,
) {
    val episodes = detail.episodes
    val ids = remember(episodes) { episodes.map { it.id } }
    var quality by rememberSaveable(detail.id) { mutableStateOf(normalizeQualityToken(state.settings.defaultQuality)) }
    var selected by remember(detail.id) { mutableStateOf<Set<String>>(emptySet()) }
    var mode by rememberSaveable(detail.id) { mutableStateOf(PickerSelectionMode.TAP) }
    var endpointStart by remember { mutableIntStateOf(-1) }
    var showRange by remember { mutableStateOf(false) }

    val selectable = remember(episodes, state.episodesMap, quality) {
        episodes.filter { isEpisodeDownloadSelectable(state.recordFor(detail.id, it.id), quality) }
            .mapTo(HashSet()) { it.id }
    }
    // Quality changes can make an already-selected episode unavailable.
    val effective = remember(selected, selectable) { selected.filterTo(LinkedHashSet()) { it in selectable } }
    val allSelectablePicked = selectable.isNotEmpty() && effective.size >= selectable.size

    val gridState = rememberLazyGridState()
    val coroutineScope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    var pointer by remember { mutableStateOf<Offset?>(null) }
    var gridHeight by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var anchor by remember { mutableIntStateOf(-1) }
    var lastPos by remember { mutableIntStateOf(-1) }
    var base by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selecting by remember { mutableStateOf(true) }

    val quickMode = mode == PickerSelectionMode.DRAG
    val endpointMode = mode == PickerSelectionMode.ENDPOINT

    // Open near the currently watched episode so long dramas do not require manual scrolling first.
    LaunchedEffect(detail.id) {
        if (currentEpisodeIndex in episodes.indices && currentEpisodeIndex >= 10) {
            gridState.scrollToItem((currentEpisodeIndex - 5).coerceAtLeast(0))
        }
    }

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
    val completedCount = state.completedCountForSeries(detail.id)
    val segments = remember(episodes) {
        if (episodes.size <= EPISODE_SEGMENT_SIZE) emptyList()
        else (0 until episodes.size step EPISODE_SEGMENT_SIZE).map { start ->
            val end = minOf(start + EPISODE_SEGMENT_SIZE - 1, episodes.lastIndex)
            Triple(start, episodes[start].index, episodes[end].index)
        }
    }
    val activeSegment by remember(segments) {
        derivedStateOf {
            if (segments.isEmpty()) -1
            else (gridState.firstVisibleItemIndex / EPISODE_SEGMENT_SIZE).coerceIn(0, segments.lastIndex)
        }
    }
    val wide = isWideLayout()
    val controlsSection: @Composable () -> Unit = {
        // 1. Compact header: drama title + cached ratio
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "缓存《${detail.title.ifBlank { card.title }}》",
                color = Ink,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (completedCount > 0) "已缓存 $completedCount/${episodes.size}" else "共 ${episodes.size} 集",
                color = Muted,
                fontSize = 12.sp,
                maxLines = 1,
            )
        }

        // 2. Quality segmented selector
        val qualityIndicator = rememberTabIndicator()
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("画质", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Cream)
                    .padding(3.dp)
                    .slidingPill(qualityIndicator, quality, CardSurface, corner = 9.dp, border = AccentBorder)
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                QualityChoices.forEach { (key, label) ->
                    SegmentedChoice(
                        label = label,
                        selected = quality == key,
                        modifier = Modifier.weight(1f).tabAnchor(qualityIndicator, key),
                        onClick = { quality = key },
                    )
                }
            }
        }

        // 3. Selection mode segmented control + concise one-line guide
        val modeIndicator = rememberTabIndicator()
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("方式", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Row(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Cream)
                        .padding(3.dp)
                        .slidingPill(modeIndicator, mode, CardSurface, corner = 9.dp, border = AccentBorder)
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    PickerSelectionMode.entries.forEach { entry ->
                        SegmentedChoice(
                            label = entry.label,
                            selected = mode == entry,
                            modifier = Modifier.weight(1f).tabAnchor(modeIndicator, entry),
                            onClick = {
                                mode = entry
                                endpointStart = -1
                            },
                        )
                    }
                }
            }
            val endpointAnchorActive = endpointMode && endpointStart in episodes.indices
            Text(
                text = when {
                    endpointAnchorActive -> "已选起点第 ${episodes[endpointStart].index} 集，请点击终点集数"
                    endpointMode -> "依次点击起点与终点集数，自动选中中间全部"
                    quickMode -> "单指按住拖动即可连选，靠近上下边缘自动滚动"
                    else -> "轻点勾选，长按拖动连选；绿色已缓存，蓝色队列中"
                },
                color = if (endpointAnchorActive) AccentInk else Muted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // 4. Quick batch actions: selection actions on the left, reset (清空) separated on the right
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                QuickActionPill(
                    label = if (allSelectablePicked) "取消全选" else "全选未缓存",
                    highlighted = allSelectablePicked,
                    enabled = selectable.isNotEmpty(),
                ) {
                    selected = if (allSelectablePicked) emptySet() else selectable
                    endpointStart = -1
                }
                QuickActionPill(
                    label = "选 $QUICK_BATCH_COUNT 集",
                    highlighted = false,
                    enabled = selectable.size > effective.size,
                ) {
                    selected = DragSelectRangeMath.pickNextBatch(
                        baseSelected = effective,
                        orderedIds = ids,
                        selectableIds = selectable,
                        startPos = currentEpisodeIndex,
                        count = QUICK_BATCH_COUNT,
                    )
                    endpointStart = -1
                }
                QuickActionPill(
                    label = "按区间",
                    highlighted = false,
                    enabled = selectable.isNotEmpty(),
                ) {
                    showRange = true
                }
            }
            QuickActionPill(
                label = "清空",
                highlighted = false,
                enabled = chosen.isNotEmpty(),
            ) {
                selected = emptySet()
                endpointStart = -1
            }
        }

        // 5. Fast segment navigator for long dramas (> 50 episodes)
        if (segments.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                segments.forEachIndexed { segIdx, (startIdx, fromNum, toNum) ->
                    val current = segIdx == activeSegment
                    val segBg by animateColorAsState(if (current) SoftOrange else Color.Transparent, tween(160), label = "seg_bg_$segIdx")
                    val segBorder by animateColorAsState(if (current) AccentBorder else Line, tween(160), label = "seg_border_$segIdx")
                    val segInk by animateColorAsState(if (current) AccentInk else Muted, tween(160), label = "seg_ink_$segIdx")
                    Surface(
                        shape = CircleShape,
                        color = segBg,
                        modifier = Modifier
                            .revealSelectedHomeFeed(current)
                            .clip(CircleShape)
                            .border(1.dp, segBorder, CircleShape)
                            .clickable {
                                coroutineScope.launch { gridState.animateScrollToItem(startIdx) }
                            },
                    ) {
                        Text(
                            text = "$fromNum-$toNum",
                            color = segInk,
                            fontSize = 11.sp,
                            fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }

    val gridSection: @Composable (Modifier) -> Unit = { gridModifier ->
        LazyVerticalGrid(
            state = gridState,
            columns = if (wide) GridCells.Adaptive(54.dp) else GridCells.Fixed(5),
            userScrollEnabled = !quickMode && !dragging,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 8.dp),
            modifier = gridModifier.fillMaxWidth().onSizeChanged { gridHeight = it.height }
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
            itemsIndexed(episodes, key = { _, ep -> ep.id }) { index, episode ->
                val record = state.recordFor(detail.id, episode.id)
                EpisodeCell(
                    number = episode.index,
                    record = record,
                    selectable = episode.id in selectable,
                    selected = episode.id in effective,
                    anchor = endpointMode && endpointStart == index,
                    currentWatching = index == currentEpisodeIndex,
                    onClick = { onCellTap(index) },
                )
            }
        }
    }

    val confirmBar: @Composable () -> Unit = {
        Surface(
            color = CardSurface,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().border(1.dp, Line, RoundedCornerShape(18.dp)),
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (chosen.isEmpty()) "请选择要缓存的剧集"
                        else "已选 ${chosen.size} 集 · 预计约 ${CacheStorage.formatBytes(estimate)}",
                        color = Ink,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val short = chosen.isNotEmpty() && free > 0 && estimate > free
                    Text(
                        text = if (short) "可用 ${CacheStorage.formatBytes(free)}（空间可能不足）"
                        else "可用 ${CacheStorage.formatBytes(free)} · ${state.storageSummary.displayPath}",
                        color = if (short) StatusWarn else Muted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val ctaBg by animateColorAsState(if (chosen.isEmpty()) Cream else Orange, tween(180), label = "dl_cta_bg")
                val ctaInk by animateColorAsState(if (chosen.isEmpty()) Muted else OnOrange, tween(180), label = "dl_cta_ink")
                Surface(
                    shape = CircleShape,
                    color = ctaBg,
                    modifier = Modifier.clip(CircleShape).testTag("episode_download_confirm")
                        .clickable(enabled = chosen.isNotEmpty()) {
                            downloads.enqueueEpisodes(card, detail, chosen, quality)
                            onDismiss()
                        },
                ) {
                    Text(
                        text = "开始缓存",
                        color = ctaInk,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }

    val safeHorizontal = WindowInsets.displayCutout.union(WindowInsets.navigationBars).only(WindowInsetsSides.Horizontal)
    if (wide) {
        // Two-pane landscape layout keeps the episode grid spacious even on 360dp-tall phones.
        Row(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .windowInsetsPadding(safeHorizontal)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .testTag("episode_download_sheet"),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(
                Modifier.weight(0.45f).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                controlsSection()
            }
            Column(
                Modifier.weight(0.55f).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                gridSection(Modifier.weight(1f))
                confirmBar()
            }
        }
    } else {
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.9f).navigationBarsPadding().padding(horizontal = 16.dp)
                .testTag("episode_download_sheet"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            controlsSection()
            gridSection(Modifier.weight(1f))
            confirmBar()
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
    currentWatching: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val done = record?.status == DownloadTaskStatus.COMPLETED
    val busy = record != null && record.status != DownloadTaskStatus.COMPLETED && record.status.isQueuedOrActive
    val bg by animateColorAsState(
        targetValue = when {
            selected -> Orange
            done -> StatusOkSoft
            busy -> StatusBlueSoft
            else -> Cream
        },
        animationSpec = tween(140),
        label = "ep_cell_bg",
    )
    val fg by animateColorAsState(
        targetValue = when {
            selected -> OnOrange
            done -> StatusOk
            busy -> StatusBlue
            else -> Ink
        },
        animationSpec = tween(140),
        label = "ep_cell_fg",
    )
    Box(
        Modifier.aspectRatio(1f).clip(shape).background(bg)
            .then(
                when {
                    anchor -> Modifier.border(BorderStroke(2.dp, Orange), shape)
                    currentWatching && !selected -> Modifier.border(BorderStroke(1.dp, AccentBorder), shape)
                    else -> Modifier
                },
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = number.toString(),
            color = fg.copy(alpha = if (selectable || selected) 1f else 0.75f),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (done && !selected) {
            Icon(AppIcons.Check, null, tint = StatusOk, modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).size(11.dp))
        }
        if (busy && !selected) {
            Icon(AppIcons.Download, null, tint = StatusBlue, modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).size(11.dp))
        }
        if (currentWatching && !selected) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 4.dp)
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(Orange),
            )
        }
    }
}

@Composable
private fun SegmentedChoice(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(9.dp)
    val labelColor by animatedTabColor(selected, AccentInk, Muted)
    Box(
        modifier = modifier
            .clip(shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = labelColor,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun QuickActionPill(
    label: String,
    highlighted: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val bg by animateColorAsState(
        targetValue = when {
            !enabled -> Cream.copy(alpha = 0.6f)
            highlighted -> SoftOrange
            else -> CardSurface
        },
        animationSpec = tween(160),
        label = "quick_pill_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            !enabled -> Line.copy(alpha = 0.5f)
            highlighted -> Orange
            else -> Line
        },
        animationSpec = tween(160),
        label = "quick_pill_border",
    )
    val textColor by animateColorAsState(
        targetValue = when {
            !enabled -> Muted.copy(alpha = 0.55f)
            highlighted -> AccentInk
            else -> Ink
        },
        animationSpec = tween(160),
        label = "quick_pill_ink",
    )
    Surface(
        shape = CircleShape,
        color = bg,
        modifier = Modifier
            .clip(CircleShape)
            .border(1.dp, borderColor, CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 12.sp,
            fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
        )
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
