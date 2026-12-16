package com.hongguo.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import com.hongguo.android.DramaCard
import com.hongguo.android.DramaDetail
import com.hongguo.android.Episode
import com.hongguo.android.readableFailure
import com.hongguo.api.service.AppSource
import com.hongguo.api.service.PublicEpisodeSource
import com.hongguo.api.service.Stream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal data class PendingCellularRequest(
    val card: DramaCard,
    val detail: DramaDetail,
    val episodes: List<Episode>,
    val quality: String,
)

internal data class PendingPermissionRequest(
    val card: DramaCard,
    val detail: DramaDetail,
    val episodes: List<Episode>,
    val quality: String,
    val allowCellularOnce: Boolean,
)

internal data class DownloadUiState(
    val dramas: List<CachedDramaGroup> = emptyList(),
    val episodesMap: Map<String, EpisodeDownloadRecord> = emptyMap(),
    val queueTasks: List<EpisodeDownloadRecord> = emptyList(),
    val settings: DownloadSettings = DownloadSettings(),
    val storageSummary: StorageRootSummary = StorageRootSummary(
        mode = DownloadStorageMode.PUBLIC_DOWNLOADS,
        displayPath = "内部存储 / Download / hongguo",
        availableBytes = 0L,
        writable = true,
    ),
    val totalOfflineBytes: Long = 0L,
    val completedSeriesCount: Int = 0,
    val completedEpisodeCount: Int = 0,
    val activeCount: Int = 0,
    val queuedCount: Int = 0,
    val pausedCount: Int = 0,
    val failedCount: Int = 0,
    val totalSpeedBytesPerSec: Long = 0L,
    val overallProgress: Float = 0f,
    val isConnected: Boolean = true,
    val isUnmeteredNetwork: Boolean = true,
    val allowCellularOnce: Boolean = false,
    val migrating: Boolean = false,
    val migrationDone: Int = 0,
    val migrationTotal: Int = 0,
    val storageError: String? = null,
    val notice: String? = null,
    val cellularConfirmationPending: PendingCellularRequest? = null,
    val permissionRequestPending: PendingPermissionRequest? = null,
    val sizeModel: SizeEstimateModel = SizeEstimateModel(),
) {
    fun recordFor(seriesId: String, episodeId: String): EpisodeDownloadRecord? =
        episodesMap[episodeDownloadKey(seriesId, episodeId)]

    fun completedCountForSeries(seriesId: String): Int =
        episodesMap.values.count { it.seriesId == seriesId && it.status == DownloadTaskStatus.COMPLETED }

    fun activeOrQueuedCountForSeries(seriesId: String): Int =
        episodesMap.values.count { it.seriesId == seriesId && it.status.isQueuedOrActive }
}

internal class DownloadRepository(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> },
    )
    private val settingsStore = DownloadSettingsStore(app)
    private val store = DownloadStore(app) { settingsStore.state.value.autoResumeOnLaunch }
    private val storage = OfflineStorageBackend(app)
    private val tempDir = File(app.cacheDir, "offline-dl-tmp")

    private val runningJobs = ConcurrentHashMap<String, Job>()
    private val replacedRecords = ConcurrentHashMap<String, EpisodeDownloadRecord>()
    /** Provider-advertised episode sizes, keyed by [sizeKey]; only a UI estimate, never a cached file. */
    private val probedBytes = ConcurrentHashMap<String, Long>()
    private val probesInFlight = ConcurrentHashMap<String, Boolean>()
    private val migrationRunning = AtomicBoolean(false)
    private val schedulerLock = Any()
    private val resolveMutex = Mutex()

    @Volatile private var playbackPreparing = false
    @Volatile private var allowCellularOnce = false
    @Volatile private var isConnected = true
    @Volatile private var isUnmetered = true
    @Volatile private var lastResolveAtMs = 0L
    @Volatile private var hadActiveSession = false

    private val extraUiState = MutableStateFlow(ExtraUi())
    private val mutableUiState = MutableStateFlow(DownloadUiState())
    val state: StateFlow<DownloadUiState> = mutableUiState.asStateFlow()

    private data class ExtraUi(
        val isConnected: Boolean = true,
        val isUnmetered: Boolean = true,
        val allowCellularOnce: Boolean = false,
        val migrating: Boolean = false,
        val migrationDone: Int = 0,
        val migrationTotal: Int = 0,
        val notice: String? = null,
        val cellularConfirmationPending: PendingCellularRequest? = null,
        val permissionRequestPending: PendingPermissionRequest? = null,
        val summaryTick: Long = 0L,
    )

    init {
        DownloadServiceBridge.attach(object : DownloadServiceBridge.Listener {
            override fun onPauseAll() = pauseAll()
            override fun onResumeAll() = resumeAll()
            override fun onCancelAll() = clearQueue()
        })

        registerNetworkObserver()

        scope.launch {
            cleanupOrphanTempFiles()
            val snapshot = store.ensureLoaded()
            val completed = snapshot.episodes.values.filter { it.status == DownloadTaskStatus.COMPLETED }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Files hidden from the gallery stay pending on purpose; only drop unclaimed rows.
                storage.cleanupStalePendingDownloads(keepUris = completed.mapTo(HashSet()) { it.fileUri })
            }
            val settings = settingsStore.state.value
            runCatching { storage.applyNomediaPolicy(settings, completed, settings.createNomedia) }
            reconcileMissingFilesInternal()
            pumpQueue()
        }

        scope.launch {
            combine(store.state, settingsStore.state, extraUiState) { snapshot, settings, extra ->
                buildUiState(snapshot, settings, extra)
            }.collect { ui ->
                mutableUiState.value = ui
                syncNotification(ui)
            }
        }
    }

    private fun buildUiState(snapshot: DownloadSnapshot, settings: DownloadSettings, extra: ExtraUi): DownloadUiState {
        val records = snapshot.episodes.values.toList()
        val completedBySeries = records
            .filter { it.status == DownloadTaskStatus.COMPLETED }
            .groupBy { it.seriesId }

        val dramas = snapshot.dramas.values
            .mapNotNull { info ->
                val eps = completedBySeries[info.card.id].orEmpty().sortedBy { it.episodeIndex }
                if (eps.isEmpty()) return@mapNotNull null
                CachedDramaGroup(
                    drama = info,
                    completedEpisodes = eps,
                    totalBytes = eps.sumOf { it.fileSizeBytes.coerceAtLeast(0L) },
                )
            }
            .sortedByDescending { group ->
                maxOf(group.drama.updatedAt, group.completedEpisodes.maxOfOrNull { it.completedAt } ?: 0L)
            }

        val queueTasks = records
            .filter { it.status != DownloadTaskStatus.COMPLETED }
            .sortedWith(
                compareBy<EpisodeDownloadRecord> {
                    when {
                        it.status.isActive -> 0
                        it.status == DownloadTaskStatus.QUEUED -> 1
                        it.status == DownloadTaskStatus.WAITING_WIFI -> 2
                        it.status == DownloadTaskStatus.INSUFFICIENT_SPACE -> 3
                        it.status == DownloadTaskStatus.PAUSED -> 4
                        else -> 5
                    }
                }.thenBy { it.createdAt }.thenBy { it.episodeIndex },
            )

        val activeCount = queueTasks.count { it.status.isActive }
        val queuedCount = queueTasks.count { it.status == DownloadTaskStatus.QUEUED }
        val pausedCount = queueTasks.count {
            it.status == DownloadTaskStatus.PAUSED ||
                it.status == DownloadTaskStatus.WAITING_WIFI ||
                it.status == DownloadTaskStatus.INSUFFICIENT_SPACE
        }
        val failedCount = queueTasks.count { it.status == DownloadTaskStatus.FAILED }
        val completedCount = records.count { it.status == DownloadTaskStatus.COMPLETED }
        val totalOfflineBytes = records
            .filter { it.status == DownloadTaskStatus.COMPLETED }
            .sumOf { it.fileSizeBytes.coerceAtLeast(0L) }
        val totalSpeed = queueTasks.filter { it.status == DownloadTaskStatus.DOWNLOADING }.sumOf { it.speedBytesPerSec }
        val overallProgress = if (queueTasks.isEmpty()) 0f
        else queueTasks.map { it.progressFraction }.average().toFloat().coerceIn(0f, 1f)

        return DownloadUiState(
            dramas = dramas,
            episodesMap = snapshot.episodes,
            queueTasks = queueTasks,
            settings = settings,
            storageSummary = storage.summary(settings),
            totalOfflineBytes = totalOfflineBytes,
            completedSeriesCount = dramas.size,
            completedEpisodeCount = completedCount,
            activeCount = activeCount,
            queuedCount = queuedCount,
            pausedCount = pausedCount,
            failedCount = failedCount,
            totalSpeedBytesPerSec = totalSpeed,
            overallProgress = overallProgress,
            isConnected = extra.isConnected,
            isUnmeteredNetwork = extra.isUnmetered,
            allowCellularOnce = extra.allowCellularOnce,
            migrating = extra.migrating,
            migrationDone = extra.migrationDone,
            migrationTotal = extra.migrationTotal,
            storageError = snapshot.storageError,
            notice = extra.notice,
            cellularConfirmationPending = extra.cellularConfirmationPending,
            permissionRequestPending = extra.permissionRequestPending,
            sizeModel = buildSizeEstimateModel(records, HashMap(probedBytes)),
        )
    }

    /**
     * Samples the provider's advertised byte size for a drama that has nothing cached yet, so the download
     * sheet's 预计体积 is based on the real tracks instead of a per-quality average.
     */
    fun requestSizeEstimate(seriesId: String, quality: String, episodes: List<Episode>) {
        if (episodes.isEmpty()) return
        val key = sizeKey(seriesId, quality)
        if (probedBytes.containsKey(key) || probesInFlight.putIfAbsent(key, true) != null) return
        scope.launch {
            try {
                val cached = store.ensureLoaded().episodes.values.any {
                    it.seriesId == seriesId && it.status == DownloadTaskStatus.COMPLETED && it.fileSizeBytes > 0L
                }
                if (cached) return@launch
                // Episode lengths vary little within a drama; the first and last track size is enough.
                val samples = listOf(episodes.first(), episodes.last()).distinctBy { it.id }
                val sizes = samples.mapNotNull { episode ->
                    try {
                        AppSource.fetch(episode.id, quality, seriesId).size.takeIf { it > 0L }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
                if (sizes.isEmpty()) return@launch
                probedBytes[key] = sizes.sum() / sizes.size
                extraUiState.update { it.copy(summaryTick = it.summaryTick + 1L) }
            } finally {
                probesInFlight.remove(key)
            }
        }
    }

    private fun syncNotification(ui: DownloadUiState) {
        val activeOrWaiting = ui.activeCount + ui.queuedCount
        if (activeOrWaiting > 0) {
            hadActiveSession = true
            val current = ui.queueTasks.firstOrNull { it.status.isActive } ?: ui.queueTasks.firstOrNull()
            val dramaTitle = current?.let { mutableUiState.value.dramas.firstOrNull { g -> g.drama.card.id == it.seriesId }?.drama?.card?.title }
                ?: current?.let { store.state.value.dramas[it.seriesId]?.card?.title }
                ?: "短剧缓存"
            val title = if (current != null) "正在缓存《$dramaTitle》第 ${current.episodeIndex} 集" else "正在缓存短剧"
            val pct = (ui.overallProgress * 100).toInt().coerceIn(0, 100)
            val subtitle = "进行中 ${ui.activeCount} · 等待 ${ui.queuedCount} · 总进度 $pct%"
            DownloadService.sync(
                context = app,
                title = title,
                subtitle = subtitle,
                progressPercent = pct,
                activeCount = activeOrWaiting,
                canStart = true,
            )
        } else {
            DownloadService.stop()
            if (hadActiveSession) {
                hadActiveSession = false
                // Reset one-shot cellular approval once the queued session finishes.
                if (allowCellularOnce) {
                    allowCellularOnce = false
                    extraUiState.update { it.copy(allowCellularOnce = false) }
                }
                if (ui.pausedCount == 0 && ui.failedCount == 0 && ui.completedEpisodeCount > 0) {
                    DownloadService.notifyCompletedSummary(
                        context = app,
                        title = "短剧缓存已完成",
                        text = "共已缓存 ${ui.completedSeriesCount} 部（${ui.completedEpisodeCount} 集），点击查看",
                    )
                }
            }
        }
    }

    fun consumeNotice() {
        extraUiState.update { it.copy(notice = null) }
    }

    fun showNotice(message: String) {
        extraUiState.update { it.copy(notice = message) }
    }

    fun refreshStorageSummary() {
        extraUiState.update { it.copy(summaryTick = it.summaryTick + 1L) }
    }

    fun previewSummary(mode: DownloadStorageMode): StorageRootSummary =
        storage.summary(settingsStore.state.value.copy(storageMode = mode))

    fun setPlaybackPreparing(active: Boolean) {
        if (playbackPreparing == active) return
        playbackPreparing = active
        if (!active) {
            scope.launch { pumpQueue() }
        }
    }

    fun dismissCellularConfirmation() {
        extraUiState.update { it.copy(cellularConfirmationPending = null) }
    }

    fun dismissPermissionRequest() {
        extraUiState.update { it.copy(permissionRequestPending = null) }
    }

    fun enqueueEpisodes(
        card: DramaCard,
        detail: DramaDetail,
        episodes: List<Episode>,
        quality: String = settingsStore.state.value.defaultQuality,
        allowCellularOnce: Boolean = false,
    ) {
        val cleanEpisodes = episodes.distinctBy { it.id }
        if (cleanEpisodes.isEmpty()) return
        val settings = settingsStore.state.value

        if (settings.storageMode == DownloadStorageMode.PUBLIC_DOWNLOADS && !storage.hasPublicDownloadsPermission()) {
            extraUiState.update {
                it.copy(
                    permissionRequestPending = PendingPermissionRequest(
                        card = card,
                        detail = detail,
                        episodes = cleanEpisodes,
                        quality = normalizeQualityToken(quality),
                        allowCellularOnce = allowCellularOnce,
                    ),
                )
            }
            return
        }

        if (settings.storageMode == DownloadStorageMode.SAF_TREE && !storage.summary(settings).writable) {
            extraUiState.update {
                it.copy(notice = "自定义缓存目录权限已失效，请在「下载设置」中重新选择")
            }
            return
        }

        if (!isUnmetered && !allowCellularOnce && !this.allowCellularOnce && settings.confirmCellular) {
            extraUiState.update {
                it.copy(
                    cellularConfirmationPending = PendingCellularRequest(
                        card = card,
                        detail = detail,
                        episodes = cleanEpisodes,
                        quality = normalizeQualityToken(quality),
                    ),
                )
            }
            return
        }

        if (allowCellularOnce) {
            this.allowCellularOnce = true
            extraUiState.update { it.copy(allowCellularOnce = true, cellularConfirmationPending = null) }
        } else {
            extraUiState.update { it.copy(cellularConfirmationPending = null) }
        }

        scope.launch {
            enqueueInternal(
                card = card,
                detail = detail,
                episodes = cleanEpisodes,
                quality = normalizeQualityToken(quality),
                queueAsWaitingWifi = settings.wifiOnly && !isUnmetered && !this@DownloadRepository.allowCellularOnce,
            )
        }
    }

    fun retryPendingAfterPermissionGranted() {
        val pending = extraUiState.value.permissionRequestPending ?: return
        extraUiState.update { it.copy(permissionRequestPending = null) }
        enqueueEpisodes(
            card = pending.card,
            detail = pending.detail,
            episodes = pending.episodes,
            quality = pending.quality,
            allowCellularOnce = pending.allowCellularOnce,
        )
    }

    fun fallbackPendingToAppExternal() {
        val pending = extraUiState.value.permissionRequestPending ?: return
        extraUiState.update { it.copy(permissionRequestPending = null) }
        settingsStore.update { it.copy(storageMode = DownloadStorageMode.APP_EXTERNAL) }
        refreshStorageSummary()
        showNotice("已切换为应用专属离线目录，开始缓存")
        enqueueEpisodes(
            card = pending.card,
            detail = pending.detail,
            episodes = pending.episodes,
            quality = pending.quality,
            allowCellularOnce = pending.allowCellularOnce,
        )
    }

    fun applySafFallbackForPending(safTreeUri: String, safTreeLabel: String) {
        val pending = extraUiState.value.permissionRequestPending ?: return
        extraUiState.update { it.copy(permissionRequestPending = null) }
        settingsStore.update {
            it.copy(
                storageMode = DownloadStorageMode.SAF_TREE,
                safTreeUri = safTreeUri,
                safTreeLabel = safTreeLabel,
            )
        }
        refreshStorageSummary()
        showNotice("已授权自定义目录，开始缓存")
        enqueueEpisodes(
            card = pending.card,
            detail = pending.detail,
            episodes = pending.episodes,
            quality = pending.quality,
            allowCellularOnce = pending.allowCellularOnce,
        )
    }

    fun allowCellularAndContinue() {
        val pending = extraUiState.value.cellularConfirmationPending
        allowCellularOnce = true
        extraUiState.update { it.copy(allowCellularOnce = true, cellularConfirmationPending = null) }
        if (pending != null) {
            enqueueEpisodes(
                card = pending.card,
                detail = pending.detail,
                episodes = pending.episodes,
                quality = pending.quality,
                allowCellularOnce = true,
            )
        } else {
            scope.launch {
                val now = System.currentTimeMillis()
                store.mutate { snapshot ->
                    val updated = snapshot.episodes.mapValues { (_, record) ->
                        if (record.status == DownloadTaskStatus.WAITING_WIFI) {
                            record.copy(status = DownloadTaskStatus.QUEUED, errorMessage = null, updatedAt = now)
                        } else record
                    }
                    snapshot.copy(episodes = updated)
                }
                pumpQueue()
            }
        }
    }

    fun queueWaitingWifiFromPrompt() {
        val pending = extraUiState.value.cellularConfirmationPending ?: return
        extraUiState.update { it.copy(cellularConfirmationPending = null) }
        scope.launch {
            enqueueInternal(
                card = pending.card,
                detail = pending.detail,
                episodes = pending.episodes,
                quality = pending.quality,
                queueAsWaitingWifi = true,
            )
        }
    }

    private suspend fun enqueueInternal(
        card: DramaCard,
        detail: DramaDetail,
        episodes: List<Episode>,
        quality: String,
        queueAsWaitingWifi: Boolean,
    ) {
        val now = System.currentTimeMillis()
        val settings = settingsStore.state.value
        val totalEpisodes = maxOf(detail.episodes.size, card.episodeCount, episodes.maxOfOrNull { it.index } ?: 0)
        var addedCount = 0

        store.mutate { snapshot ->
            val folderName = sanitizeFolderName(detail.title.ifBlank { card.title }, card.id, snapshot.dramas)
            val nextDramas = LinkedHashMap(snapshot.dramas)
            nextDramas[card.id] = CachedDramaInfo(
                card = card.copy(
                    title = detail.title.ifBlank { card.title },
                    cover = detail.cover.ifBlank { card.cover },
                    episodeCount = totalEpisodes,
                    summary = detail.summary.ifBlank { card.summary },
                ),
                detail = detail,
                folderName = folderName,
                updatedAt = now,
            )
            val nextEpisodes = LinkedHashMap(snapshot.episodes)
            episodes.forEachIndexed { idx, ep ->
                val key = episodeDownloadKey(card.id, ep.id)
                val existing = nextEpisodes[key]
                // Skip identical active/completed quality unless upgrading/replacing quality.
                if (existing != null && existing.status == DownloadTaskStatus.COMPLETED &&
                    matchesRequestedQuality(existing, quality) && storage.isReadable(existing)
                ) {
                    return@forEachIndexed
                }
                if (existing != null && existing.status.isQueuedOrActive && existing.quality == quality) {
                    return@forEachIndexed
                }
                if (existing != null && existing.status == DownloadTaskStatus.COMPLETED) {
                    replacedRecords[key] = existing
                } else if (existing?.status?.isActive == true) {
                    runningJobs.remove(key)?.cancel()
                }
                if (existing != null && existing.quality != quality) {
                    deleteTempFilesForKey(key)
                }
                val initialStatus = if (queueAsWaitingWifi) DownloadTaskStatus.WAITING_WIFI else DownloadTaskStatus.QUEUED
                nextEpisodes[key] = EpisodeDownloadRecord(
                    seriesId = card.id,
                    episodeId = ep.id,
                    episodeIndex = ep.index,
                    episodeTitle = ep.title,
                    quality = quality,
                    status = initialStatus,
                    storageMode = settings.storageMode,
                    fileName = formatEpisodeFileName(ep.index, totalEpisodes),
                    folderName = folderName,
                    createdAt = existing?.createdAt ?: (now + idx),
                    updatedAt = now,
                )
                addedCount++
            }
            snapshot.copy(dramas = nextDramas, episodes = nextEpisodes)
        }

        if (addedCount > 0) {
            val msg = if (queueAsWaitingWifi) "已加入 $addedCount 集到队列（等待 Wi-Fi 后自动缓存）"
            else "已添加 $addedCount 集到离线缓存队列"
            showNotice(msg)
        } else {
            showNotice("所选剧集已缓存或在下载队列中")
        }
        pumpQueue()
    }

    fun pauseEpisode(seriesId: String, episodeId: String) {
        val key = episodeDownloadKey(seriesId, episodeId)
        runningJobs.remove(key)?.cancel()
        scope.launch {
            store.mutate { snapshot ->
                val current = snapshot.episodes[key] ?: return@mutate snapshot
                if (current.status == DownloadTaskStatus.COMPLETED) return@mutate snapshot
                snapshot.copy(
                    episodes = snapshot.episodes + (key to current.copy(
                        status = DownloadTaskStatus.PAUSED,
                        speedBytesPerSec = 0L,
                        errorMessage = null,
                        updatedAt = System.currentTimeMillis(),
                    )),
                )
            }
            pumpQueue()
        }
    }

    fun resumeEpisode(seriesId: String, episodeId: String) {
        val key = episodeDownloadKey(seriesId, episodeId)
        val settings = settingsStore.state.value
        val waitingWifi = settings.wifiOnly && !isUnmetered && !allowCellularOnce
        scope.launch {
            store.mutate { snapshot ->
                val current = snapshot.episodes[key] ?: return@mutate snapshot
                if (current.status == DownloadTaskStatus.COMPLETED) return@mutate snapshot
                snapshot.copy(
                    episodes = snapshot.episodes + (key to current.copy(
                        status = if (waitingWifi) DownloadTaskStatus.WAITING_WIFI else DownloadTaskStatus.QUEUED,
                        errorMessage = null,
                        updatedAt = System.currentTimeMillis(),
                    )),
                )
            }
            pumpQueue()
        }
    }

    fun pauseAll() {
        val activeKeys = runningJobs.keys.toList()
        activeKeys.forEach { key -> runningJobs.remove(key)?.cancel() }
        scope.launch {
            val now = System.currentTimeMillis()
            store.mutate { snapshot ->
                val updated = snapshot.episodes.mapValues { (_, record) ->
                    if (record.status.isQueuedOrActive || record.status == DownloadTaskStatus.WAITING_WIFI) {
                        record.copy(
                            status = DownloadTaskStatus.PAUSED,
                            speedBytesPerSec = 0L,
                            updatedAt = now,
                        )
                    } else record
                }
                snapshot.copy(episodes = updated)
            }
        }
    }

    fun resumeAll() {
        val settings = settingsStore.state.value
        val waitingWifi = settings.wifiOnly && !isUnmetered && !allowCellularOnce
        scope.launch {
            val now = System.currentTimeMillis()
            store.mutate { snapshot ->
                val updated = snapshot.episodes.mapValues { (_, record) ->
                    if (record.status.canResume) {
                        record.copy(
                            status = if (waitingWifi) DownloadTaskStatus.WAITING_WIFI else DownloadTaskStatus.QUEUED,
                            errorMessage = null,
                            updatedAt = now,
                        )
                    } else record
                }
                snapshot.copy(episodes = updated)
            }
            pumpQueue()
        }
    }

    fun retryFailed(seriesId: String? = null) {
        val settings = settingsStore.state.value
        val waitingWifi = settings.wifiOnly && !isUnmetered && !allowCellularOnce
        scope.launch {
            val now = System.currentTimeMillis()
            store.mutate { snapshot ->
                val updated = snapshot.episodes.mapValues { (_, record) ->
                    val matchesSeries = seriesId == null || record.seriesId == seriesId
                    if (matchesSeries && (record.status == DownloadTaskStatus.FAILED || record.status == DownloadTaskStatus.INSUFFICIENT_SPACE)) {
                        deleteTaskTempFiles(record.key)
                        record.copy(
                            status = if (waitingWifi) DownloadTaskStatus.WAITING_WIFI else DownloadTaskStatus.QUEUED,
                            errorMessage = null,
                            downloadedBytes = 0L,
                            totalBytes = -1L,
                            speedBytesPerSec = 0L,
                            updatedAt = now,
                        )
                    } else record
                }
                snapshot.copy(episodes = updated)
            }
            pumpQueue()
        }
    }

    fun pauseSeries(seriesId: String) {
        val prefix = "$seriesId:"
        runningJobs.keys.filter { it.startsWith(prefix) }.forEach { key -> runningJobs.remove(key)?.cancel() }
        scope.launch {
            val now = System.currentTimeMillis()
            store.mutate { snapshot ->
                val updated = snapshot.episodes.mapValues { (_, record) ->
                    if (record.seriesId == seriesId && (record.status.isQueuedOrActive || record.status == DownloadTaskStatus.WAITING_WIFI)) {
                        record.copy(status = DownloadTaskStatus.PAUSED, speedBytesPerSec = 0L, updatedAt = now)
                    } else record
                }
                snapshot.copy(episodes = updated)
            }
            pumpQueue()
        }
    }

    fun resumeSeries(seriesId: String) {
        val settings = settingsStore.state.value
        val waitingWifi = settings.wifiOnly && !isUnmetered && !allowCellularOnce
        scope.launch {
            val now = System.currentTimeMillis()
            store.mutate { snapshot ->
                val updated = snapshot.episodes.mapValues { (_, record) ->
                    if (record.seriesId == seriesId && record.status.canResume) {
                        record.copy(
                            status = if (waitingWifi) DownloadTaskStatus.WAITING_WIFI else DownloadTaskStatus.QUEUED,
                            errorMessage = null,
                            updatedAt = now,
                        )
                    } else record
                }
                snapshot.copy(episodes = updated)
            }
            pumpQueue()
        }
    }

    fun allowCellularOnceAndResume() {
        allowCellularOnce = true
        extraUiState.update { it.copy(allowCellularOnce = true) }
        scope.launch {
            val now = System.currentTimeMillis()
            store.mutate { snapshot ->
                val updated = snapshot.episodes.mapValues { (_, record) ->
                    if (record.status == DownloadTaskStatus.WAITING_WIFI) {
                        record.copy(status = DownloadTaskStatus.QUEUED, errorMessage = null, updatedAt = now)
                    } else record
                }
                snapshot.copy(episodes = updated)
            }
            pumpQueue()
        }
    }

    fun cancelAndRemoveTask(seriesId: String, episodeId: String) {
        val key = episodeDownloadKey(seriesId, episodeId)
        runningJobs.remove(key)?.cancel()
        scope.launch {
            val replaced = replacedRecords.remove(key)
            deleteTaskTempFiles(key)
            store.mutate { snapshot ->
                val nextEpisodes = LinkedHashMap(snapshot.episodes)
                if (replaced != null && storage.isReadable(replaced)) {
                    nextEpisodes[key] = replaced
                } else {
                    nextEpisodes.remove(key)
                }
                val nextDramas = pruneUnusedDramas(snapshot.dramas, nextEpisodes)
                snapshot.copy(dramas = nextDramas, episodes = nextEpisodes)
            }
            pumpQueue()
        }
    }

    fun clearQueue() {
        val keysToStop = runningJobs.keys.toList()
        keysToStop.forEach { key -> runningJobs.remove(key)?.cancel() }
        scope.launch {
            store.mutate { snapshot ->
                val nextEpisodes = LinkedHashMap<String, EpisodeDownloadRecord>()
                for ((key, record) in snapshot.episodes) {
                    if (record.status == DownloadTaskStatus.COMPLETED) {
                        nextEpisodes[key] = record
                    } else {
                        deleteTaskTempFiles(key)
                        val old = replacedRecords.remove(key)
                        if (old != null && storage.isReadable(old)) {
                            nextEpisodes[key] = old
                        }
                    }
                }
                snapshot.copy(
                    dramas = pruneUnusedDramas(snapshot.dramas, nextEpisodes),
                    episodes = nextEpisodes,
                )
            }
        }
    }

    fun deleteCompletedEpisodes(seriesId: String, episodeIds: Set<String>) {
        if (episodeIds.isEmpty()) return
        scope.launch {
            val targets = episodeIds.map { episodeDownloadKey(seriesId, it) }
            targets.forEach { key ->
                runningJobs.remove(key)?.cancel()
                replacedRecords.remove(key)
                deleteTaskTempFiles(key)
            }
            val current = store.ensureLoaded()
            targets.forEach { key ->
                current.episodes[key]?.let { storage.deleteRecordFile(it) }
            }
            store.mutate { snapshot ->
                val nextEpisodes = LinkedHashMap(snapshot.episodes)
                targets.forEach { nextEpisodes.remove(it) }
                snapshot.copy(
                    dramas = pruneUnusedDramas(snapshot.dramas, nextEpisodes),
                    episodes = nextEpisodes,
                )
            }
            refreshStorageSummary()
            showNotice("已删除 ${episodeIds.size} 集离线缓存")
        }
    }

    fun deleteSeries(seriesId: String) {
        scope.launch {
            val snapshot = store.ensureLoaded()
            val matching = snapshot.episodes.values.filter { it.seriesId == seriesId }
            matching.forEach { record ->
                runningJobs.remove(record.key)?.cancel()
                replacedRecords.remove(record.key)
                deleteTaskTempFiles(record.key)
                storage.deleteRecordFile(record)
            }
            store.mutate { current ->
                val nextEpisodes = current.episodes.filterValues { it.seriesId != seriesId }
                val nextDramas = current.dramas.filterKeys { it != seriesId }
                current.copy(dramas = nextDramas, episodes = nextEpisodes)
            }
            refreshStorageSummary()
            showNotice("已删除该剧的全部离线缓存")
        }
    }

    fun updateSettings(transform: (DownloadSettings) -> DownloadSettings) {
        val previous = settingsStore.state.value
        val updated = settingsStore.update(transform)
        if (updated.createNomedia != previous.createNomedia) applyNomediaPolicy(updated.createNomedia)
        scope.launch {
            if (!updated.wifiOnly && previous.wifiOnly) {
                val now = System.currentTimeMillis()
                store.mutate { snapshot ->
                    val nextEpisodes = snapshot.episodes.mapValues { (_, record) ->
                        if (record.status == DownloadTaskStatus.WAITING_WIFI) {
                            record.copy(status = DownloadTaskStatus.QUEUED, updatedAt = now)
                        } else record
                    }
                    snapshot.copy(episodes = nextEpisodes)
                }
            }
            pumpQueue()
        }
    }

    /** Applies the 隐藏出相册 switch to files that already exist, not only to future downloads. */
    fun applyNomediaPolicy(enabled: Boolean = settingsStore.state.value.createNomedia) {
        scope.launch {
            val settings = settingsStore.state.value.copy(createNomedia = enabled)
            val records = store.ensureLoaded().episodes.values.filter { it.status == DownloadTaskStatus.COMPLETED }
            val changed = runCatching { storage.applyNomediaPolicy(settings, records, enabled) }.getOrDefault(false)
            showNotice(
                when {
                    !changed -> "暂时无法切换相册隐藏状态，请稍后重试"
                    enabled -> "已隐藏缓存视频，相册将不再显示"
                    else -> "已取消隐藏，相册将重新显示缓存视频"
                },
            )
            refreshStorageSummary()
        }
    }

    fun applyStorageLocation(
        mode: DownloadStorageMode,
        safTreeUri: String = "",
        safTreeLabel: String = "",
        migrateExisting: Boolean,
    ) {
        if (mode == DownloadStorageMode.PUBLIC_DOWNLOADS && !storage.hasPublicDownloadsPermission()) {
            showNotice("未授予外部存储写入权限，无法切换到 Download/hongguo")
            return
        }
        val targetSettings = settingsStore.update {
            it.copy(
                storageMode = mode,
                safTreeUri = if (mode == DownloadStorageMode.SAF_TREE) safTreeUri else it.safTreeUri,
                safTreeLabel = if (mode == DownloadStorageMode.SAF_TREE) safTreeLabel else it.safTreeLabel,
            )
        }
        refreshStorageSummary()
        if (!migrateExisting) {
            showNotice("已更改缓存位置为：${storage.summary(targetSettings).displayPath}")
            return
        }
        if (!migrationRunning.compareAndSet(false, true)) {
            showNotice("已有迁移任务正在进行，请稍候")
            return
        }
        scope.launch {
            try {
                val completed = store.ensureLoaded().episodes.values.filter { it.status == DownloadTaskStatus.COMPLETED }
                if (completed.isEmpty()) {
                    showNotice("已切换缓存位置")
                    return@launch
                }
                extraUiState.update { it.copy(migrating = true, migrationDone = 0, migrationTotal = completed.size) }
                var moved = 0
                var failed = 0
                completed.forEachIndexed { index, record ->
                    try {
                        val migrated = storage.migrateRecord(record, targetSettings)
                        var kept = false
                        store.mutate { snapshot ->
                            if (migrated.key !in snapshot.episodes) return@mutate snapshot
                            kept = true
                            snapshot.copy(episodes = snapshot.episodes + (migrated.key to migrated))
                        }
                        if (kept) {
                            moved++
                        } else {
                            // Record was deleted while migrating; remove the newly copied file rather than resurrecting it.
                            storage.deleteRecordFile(migrated)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failed++
                    }
                    extraUiState.update { it.copy(migrationDone = index + 1) }
                }
                extraUiState.update {
                    it.copy(
                        migrating = false,
                        migrationDone = 0,
                        migrationTotal = 0,
                        notice = if (failed == 0) "已将 $moved 集离线缓存迁移到新目录" else "已迁移 $moved 集，$failed 集迁移失败（保留在原位置）",
                    )
                }
                refreshStorageSummary()
            } finally {
                migrationRunning.set(false)
                extraUiState.update { if (it.migrating) it.copy(migrating = false, migrationDone = 0, migrationTotal = 0) else it }
            }
        }
    }

    fun reconcileMissingFiles() {
        scope.launch {
            val removed = reconcileMissingFilesInternal()
            if (removed > 0) {
                showNotice("检测到 $removed 集缓存文件已被外部移除，已更新列表")
            }
        }
    }

    private fun reconcileMissingFilesInternal(): Int {
        val snapshot = store.ensureLoaded()
        val missingKeys = snapshot.episodes.values
            .filter { it.status == DownloadTaskStatus.COMPLETED && !storage.isReadable(it) }
            .map { it.key }
        if (missingKeys.isEmpty()) return 0
        store.mutate { current ->
            val nextEpisodes = LinkedHashMap(current.episodes)
            missingKeys.forEach { key ->
                val item = nextEpisodes[key]
                if (item != null && item.status == DownloadTaskStatus.COMPLETED && !storage.isReadable(item)) {
                    nextEpisodes.remove(key)
                }
            }
            current.copy(
                dramas = pruneUnusedDramas(current.dramas, nextEpisodes),
                episodes = nextEpisodes,
            )
        }
        refreshStorageSummary()
        return missingKeys.size
    }

    fun findPlayableOffline(seriesId: String, episodeId: String, requestedQuality: String): EpisodeDownloadRecord? {
        val settings = settingsStore.state.value
        val snapshot = store.ensureLoaded()
        val record = snapshot.episodes[episodeDownloadKey(seriesId, episodeId)] ?: return null
        if (record.status != DownloadTaskStatus.COMPLETED) return null
        val wantExact = normalizeQualityToken(requestedQuality).isNotEmpty()
        if (!settings.preferLocalPlayback && isConnected) {
            return null
        }
        if (wantExact && !matchesRequestedQuality(record, requestedQuality) && isConnected) {
            return null
        }
        if (!storage.isReadable(record)) {
            scope.launch { reconcileMissingFilesInternal() }
            return null
        }
        return record
    }

    fun findOfflineDetail(seriesId: String): DramaDetail? {
        val snapshot = store.ensureLoaded()
        val drama = snapshot.dramas[seriesId] ?: return null
        val hasCompleted = snapshot.episodes.values.any { it.seriesId == seriesId && it.status == DownloadTaskStatus.COMPLETED }
        return if (hasCompleted) drama.detail else null
    }

    private fun pumpQueue() {
        synchronized(schedulerLock) {
            val settings = settingsStore.state.value
            if (settings.prioritizeActivePlayback && playbackPreparing) return
            val snapshot = store.ensureLoaded()
            val maxWorkers = settings.maxConcurrent.coerceIn(1, 3)

            // Prune finished jobs from active map
            runningJobs.entries.removeIf { !it.value.isActive }
            val availableSlots = (maxWorkers - runningJobs.size).coerceAtLeast(0)
            if (availableSlots == 0) return

            if (settings.wifiOnly && !isUnmetered && !allowCellularOnce) {
                val hasQueued = snapshot.episodes.values.any { it.status == DownloadTaskStatus.QUEUED }
                if (hasQueued) {
                    val now = System.currentTimeMillis()
                    store.mutate { current ->
                        val updated = current.episodes.mapValues { (_, r) ->
                            if (r.status == DownloadTaskStatus.QUEUED) r.copy(status = DownloadTaskStatus.WAITING_WIFI, updatedAt = now) else r
                        }
                        current.copy(episodes = updated)
                    }
                }
                return
            }

            val candidates = snapshot.episodes.values
                .filter { it.status == DownloadTaskStatus.QUEUED && !runningJobs.containsKey(it.key) }
                .sortedWith(compareBy<EpisodeDownloadRecord> { it.createdAt }.thenBy { it.episodeIndex })
                .take(availableSlots)

            for (task in candidates) {
                // Register the job before it can start reading, so its isCancelled() probe sees an active job.
                val job = scope.launch(start = CoroutineStart.LAZY) { executeTask(task) }
                runningJobs[task.key] = job
                job.start()
            }
        }
    }

    private suspend fun executeTask(initial: EpisodeDownloadRecord) {
        val key = initial.key
        val selfJob = currentCoroutineContext()[Job]
        val settings = settingsStore.state.value
        val freeBytes = storage.availableBytesFor(settings)
        val minBytes = settings.minFreeSpaceMb * 1024L * 1024L
        if (freeBytes in 0L until minBytes) {
            markTaskStatus(key, DownloadTaskStatus.INSUFFICIENT_SPACE, error = "可用存储空间不足 ${settings.minFreeSpaceMb} MB，已暂停缓存")
            return
        }

        val safeKey = key.replace(':', '_')
        tempDir.mkdirs()
        val partialFile = File(tempDir, "$safeKey.enc.tmp")
        val readyFile = File(tempDir, "$safeKey.ready.tmp")
        try {
            if (readyFile.exists()) readyFile.delete()

            val exportedTemp = exportWithTransientRetry(initial, key, selfJob, readyFile, partialFile)
            currentCoroutineContext().ensureActive()

            updateTaskProgress(
                key = key,
                status = DownloadTaskStatus.EXPORTING,
                done = exportedTemp.sizeBytes,
                total = exportedTemp.sizeBytes,
                speed = 0L,
            )

            val latestRecord = store.state.value.episodes[key] ?: return
            if (latestRecord.status == DownloadTaskStatus.PAUSED || latestRecord.status == DownloadTaskStatus.WAITING_WIFI) {
                return
            }
            val replaceOld = replacedRecords[key]
            val exported = storage.exportFile(
                sourceFile = readyFile,
                folderName = latestRecord.folderName,
                fileName = latestRecord.fileName,
                settings = settings,
                replaceRecord = replaceOld,
                isCancelled = { selfJob?.isActive != true },
            )
            runCatching { partialFile.delete() }

            val now = System.currentTimeMillis()
            var committed = false
            store.mutate { snapshot ->
                if (selfJob?.isActive != true) return@mutate snapshot
                val current = snapshot.episodes[key] ?: return@mutate snapshot
                if (current.status == DownloadTaskStatus.PAUSED ||
                    current.status == DownloadTaskStatus.WAITING_WIFI ||
                    current.quality != initial.quality
                ) {
                    return@mutate snapshot
                }
                committed = true
                val completed = current.copy(
                    actualQualityLabel = exportedTemp.qualityLabel.ifBlank { current.quality.uppercase() },
                    status = DownloadTaskStatus.COMPLETED,
                    downloadedBytes = exported.fileSizeBytes,
                    totalBytes = exported.fileSizeBytes,
                    speedBytesPerSec = 0L,
                    errorMessage = null,
                    storageMode = exported.storageMode,
                    fileUri = exported.fileUri,
                    filePath = exported.filePath,
                    fileName = exported.fileName,
                    fileSizeBytes = exported.fileSizeBytes,
                    durationMs = (exportedTemp.durationSeconds * 1000.0).toLong().coerceAtLeast(0L),
                    updatedAt = now,
                    completedAt = now,
                )
                snapshot.copy(episodes = snapshot.episodes + (key to completed))
            }
            if (committed) {
                replacedRecords.remove(key)
            } else {
                // Task was cancelled, deleted, or paused while exporting; discard the unreferenced file.
                storage.deleteRecordFile(
                    latestRecord.copy(
                        storageMode = exported.storageMode,
                        fileUri = exported.fileUri,
                        filePath = exported.filePath,
                        fileName = exported.fileName,
                    ),
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (perm: StoragePermissionRequiredException) {
            markTaskStatus(key, DownloadTaskStatus.PAUSED, error = perm.message)
        } catch (saf: SafTreeUnavailableException) {
            markTaskStatus(key, DownloadTaskStatus.PAUSED, error = saf.message)
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            val currentStatus = store.state.value.episodes[key]?.status
            if (currentStatus == null || currentStatus == DownloadTaskStatus.PAUSED || currentStatus == DownloadTaskStatus.WAITING_WIFI) {
                return
            }
            val friendly = if (error is AppSource.PlaybackRejectedException) {
                error.message ?: "片源服务限制访问，已暂停等待重试"
            } else {
                readableFailure(error, "缓存")
            }
            markTaskStatus(key, DownloadTaskStatus.FAILED, error = friendly)
        } finally {
            runCatching { readyFile.delete() }
            if (selfJob != null) runningJobs.remove(key, selfJob) else runningJobs.remove(key)
            pumpQueue()
        }
    }

    /**
     * Serializes consecutive episode track resolutions via [resolveMutex] to avoid burst rate limits,
     * and automatically retries transient CDN / network / truncated-stream failures with clean temp files.
     */
    private suspend fun exportWithTransientRetry(
        initial: EpisodeDownloadRecord,
        key: String,
        selfJob: Job?,
        readyFile: File,
        partialFile: File,
    ): Stream.ExportResult {
        var attempt = 0
        while (true) {
            resolveMutex.withLock {
                val nowMs = SystemClock.elapsedRealtime()
                val elapsed = nowMs - lastResolveAtMs
                if (lastResolveAtMs > 0L && elapsed in 0 until RESOLVE_SPACING_MS) {
                    delay(RESOLVE_SPACING_MS - elapsed)
                }
                lastResolveAtMs = SystemClock.elapsedRealtime()
            }

            var lastSpeedAt = SystemClock.elapsedRealtime()
            var lastSpeedBytes = 0L
            var smoothedSpeed = 0L
            var lastUiPushAt = 0L

            val progressListener = object : Stream.Progress {
                override fun update(stage: String, done: Long, total: Long) {
                    val nowElapsed = SystemClock.elapsedRealtime()
                    val status = when (stage) {
                        "resolving", "waiting" -> DownloadTaskStatus.RESOLVING
                        "downloading" -> DownloadTaskStatus.DOWNLOADING
                        "processing" -> DownloadTaskStatus.PROCESSING
                        "ready", "cached" -> DownloadTaskStatus.EXPORTING
                        else -> DownloadTaskStatus.DOWNLOADING
                    }
                    if (stage == "downloading" && done > lastSpeedBytes) {
                        val dt = (nowElapsed - lastSpeedAt).coerceAtLeast(1L)
                        if (dt >= 400L) {
                            val instant = ((done - lastSpeedBytes) * 1000L) / dt
                            smoothedSpeed = if (smoothedSpeed == 0L) instant else (smoothedSpeed * 3 + instant) / 4
                            lastSpeedAt = nowElapsed
                            lastSpeedBytes = done
                        }
                    }
                    val stageChanged = store.state.value.episodes[key]?.status != status
                    if (!stageChanged && nowElapsed - lastUiPushAt < 250L) return
                    lastUiPushAt = nowElapsed
                    updateTaskProgress(
                        key = key,
                        status = status,
                        done = done,
                        total = total,
                        speed = if (status == DownloadTaskStatus.DOWNLOADING) smoothedSpeed else 0L,
                    )
                }

                override fun isCancelled(): Boolean =
                    Thread.currentThread().isInterrupted || selfJob?.isActive != true
            }

            try {
                return withContext(Dispatchers.IO) {
                    Stream.exportDecrypted(
                        initial.episodeId,
                        initial.quality,
                        initial.seriesId,
                        readyFile.toPath(),
                        partialFile.toPath(),
                        progressListener,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                val currentStatus = store.state.value.episodes[key]?.status
                val settings = settingsStore.state.value
                val blockedByWifi = settings.wifiOnly && !isUnmetered && !allowCellularOnce
                if (currentStatus == null ||
                    currentStatus == DownloadTaskStatus.PAUSED ||
                    currentStatus == DownloadTaskStatus.WAITING_WIFI ||
                    blockedByWifi ||
                    !isTransientDownloadFailure(error) ||
                    attempt >= MAX_TRANSIENT_RETRIES
                ) {
                    throw error
                }
                attempt++
                runCatching { partialFile.delete() }
                runCatching { readyFile.delete() }
                updateTaskProgress(
                    key = key,
                    status = DownloadTaskStatus.RESOLVING,
                    done = 0L,
                    total = -1L,
                    speed = 0L,
                    note = "网络波动，自动重试 ($attempt/$MAX_TRANSIENT_RETRIES)…",
                )
                delay(TRANSIENT_RETRY_BASE_MS * attempt)
            }
        }
    }

    private fun isTransientDownloadFailure(error: Throwable): Boolean {
        val chain = generateSequence(error) { it.cause }.take(8).toList()
        if (chain.any {
                it is StoragePermissionRequiredException ||
                    it is SafTreeUnavailableException ||
                    it is AppSource.PlaybackRejectedException ||
                    it is PublicEpisodeSource.GuestUnavailableException ||
                    it is IllegalArgumentException
            }) {
            return false
        }
        val hint = chain.joinToString(" ") { it.message.orEmpty() }.lowercase()
        if (hint.contains("bytevc2") || hint.contains("no space") || hint.contains("enospc") ||
            hint.contains("暂不支持") || hint.contains("超出支持的大小限制")
        ) {
            return false
        }
        return true
    }

    private fun deleteTempFilesForKey(key: String) {
        val safeKey = key.replace(':', '_')
        runCatching { File(tempDir, "$safeKey.enc.tmp").delete() }
        runCatching { File(tempDir, "$safeKey.ready.tmp").delete() }
    }

    private fun updateTaskProgress(
        key: String,
        status: DownloadTaskStatus,
        done: Long,
        total: Long,
        speed: Long,
        note: String? = null,
    ) {
        store.mutate(persist = false) { snapshot ->
            val current = snapshot.episodes[key] ?: return@mutate snapshot
            if (current.status == DownloadTaskStatus.COMPLETED || current.status == DownloadTaskStatus.PAUSED) {
                return@mutate snapshot
            }
            val next = current.copy(
                status = status,
                downloadedBytes = if (done >= 0L) done else current.downloadedBytes,
                totalBytes = if (total > 0L) total else current.totalBytes,
                speedBytesPerSec = speed,
                errorMessage = note,
                updatedAt = System.currentTimeMillis(),
            )
            snapshot.copy(episodes = snapshot.episodes + (key to next))
        }
    }

    private fun markTaskStatus(key: String, status: DownloadTaskStatus, error: String? = null) {
        store.mutate { snapshot ->
            val current = snapshot.episodes[key] ?: return@mutate snapshot
            if (current.status == DownloadTaskStatus.COMPLETED) return@mutate snapshot
            snapshot.copy(
                episodes = snapshot.episodes + (key to current.copy(
                    status = status,
                    speedBytesPerSec = 0L,
                    errorMessage = error,
                    updatedAt = System.currentTimeMillis(),
                )),
            )
        }
    }

    private fun deleteTaskTempFiles(safeOrRawKey: String) {
        val safeKey = safeOrRawKey.replace(':', '_')
        runCatching { File(tempDir, "$safeKey.enc.tmp").delete() }
        runCatching { File(tempDir, "$safeKey.ready.tmp").delete() }
    }

    private fun cleanupOrphanTempFiles() {
        if (!tempDir.isDirectory) return
        val activeKeys = store.ensureLoaded().episodes.values
            .filter { it.status.isIncomplete }
            .mapTo(HashSet()) { it.key.replace(':', '_') }
        tempDir.listFiles()?.forEach { file ->
            val name = file.name
            if (name.endsWith(".ready.tmp")) {
                runCatching { file.delete() }
            } else if (name.endsWith(".enc.tmp")) {
                val base = name.removeSuffix(".enc.tmp")
                if (base !in activeKeys) runCatching { file.delete() }
            }
        }
    }

    private fun pruneUnusedDramas(
        dramas: Map<String, CachedDramaInfo>,
        episodes: Map<String, EpisodeDownloadRecord>,
    ): Map<String, CachedDramaInfo> {
        val referenced = episodes.values.mapTo(HashSet()) { it.seriesId }
        return dramas.filterKeys { it in referenced }
    }

    private fun registerNetworkObserver() {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        refreshNetworkFlags(cm)
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = refreshNetworkAndPump(cm)
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
                    refreshNetworkAndPump(cm)
                override fun onLost(network: Network) = refreshNetworkAndPump(cm)
            })
        }
    }

    private fun refreshNetworkFlags(cm: ConnectivityManager) {
        val active = cm.activeNetwork
        val caps = active?.let { cm.getNetworkCapabilities(it) }
        isConnected = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        isUnmetered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        extraUiState.update { it.copy(isConnected = isConnected, isUnmetered = isUnmetered) }
    }

    private fun refreshNetworkAndPump(cm: ConnectivityManager) {
        refreshNetworkFlags(cm)
        scope.launch {
            if (isUnmetered && allowCellularOnce) {
                allowCellularOnce = false
                extraUiState.update { it.copy(allowCellularOnce = false) }
            }
            val settings = settingsStore.state.value
            val now = System.currentTimeMillis()
            if (settings.wifiOnly && !allowCellularOnce) {
                if (!isUnmetered) {
                    val activeOrQueued = store.ensureLoaded().episodes.values.filter { it.status.isQueuedOrActive }
                    activeOrQueued.forEach { runningJobs.remove(it.key)?.cancel() }
                    if (activeOrQueued.isNotEmpty()) {
                        store.mutate { snapshot ->
                            val updated = snapshot.episodes.mapValues { (_, r) ->
                                if (r.status.isQueuedOrActive) r.copy(status = DownloadTaskStatus.WAITING_WIFI, speedBytesPerSec = 0L, updatedAt = now)
                                else r
                            }
                            snapshot.copy(episodes = updated)
                        }
                    }
                } else {
                    val waiting = store.ensureLoaded().episodes.values.any { it.status == DownloadTaskStatus.WAITING_WIFI }
                    if (waiting) {
                        store.mutate { snapshot ->
                            val updated = snapshot.episodes.mapValues { (_, r) ->
                                if (r.status == DownloadTaskStatus.WAITING_WIFI) r.copy(status = DownloadTaskStatus.QUEUED, errorMessage = null, updatedAt = now)
                                else r
                            }
                            snapshot.copy(episodes = updated)
                        }
                    }
                    pumpQueue()
                }
            } else if (isConnected) {
                pumpQueue()
            }
        }
    }

    private companion object {
        const val RESOLVE_SPACING_MS = 450L
        const val MAX_TRANSIENT_RETRIES = 2
        const val TRANSIENT_RETRY_BASE_MS = 1_200L
    }
}
