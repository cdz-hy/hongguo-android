package com.hongguo.download

import com.hongguo.android.DramaCard
import com.hongguo.android.DramaDetail
import com.hongguo.android.Episode
import java.util.Locale

internal enum class DownloadStorageMode(val key: String, val label: String, val summary: String) {
    PUBLIC_DOWNLOADS(
        key = "public_downloads",
        label = "系统下载目录 (Download/hongguo)",
        summary = "保存到手机 Download/hongguo 文件夹，文件管理器可见且卸载不丢失。",
    ),
    APP_EXTERNAL(
        key = "app_external",
        label = "应用专属离线目录",
        summary = "无需额外权限，不混入系统相册，随应用卸载一同清理。",
    ),
    SAF_TREE(
        key = "saf_tree",
        label = "自定义文件夹 (SAF)",
        summary = "通过系统文件选择器授权任意文件夹或扩展存储。",
    );

    companion object {
        fun fromKey(key: String?): DownloadStorageMode =
            entries.firstOrNull { it.key == key } ?: PUBLIC_DOWNLOADS
    }
}

internal enum class DownloadTaskStatus(val label: String) {
    QUEUED("等待中"),
    RESOLVING("解析片源"),
    DOWNLOADING("下载中"),
    PROCESSING("解密封装"),
    EXPORTING("写入目录"),
    PAUSED("已暂停"),
    WAITING_WIFI("等待 Wi-Fi"),
    INSUFFICIENT_SPACE("空间不足"),
    FAILED("缓存失败"),
    COMPLETED("已缓存");

    val isActive: Boolean
        get() = this == RESOLVING || this == DOWNLOADING || this == PROCESSING || this == EXPORTING

    val isQueuedOrActive: Boolean
        get() = this == QUEUED || isActive

    val isIncomplete: Boolean
        get() = this != COMPLETED

    val canResume: Boolean
        get() = this == PAUSED || this == WAITING_WIFI || this == INSUFFICIENT_SPACE || this == FAILED
}

internal data class DownloadSettings(
    val storageMode: DownloadStorageMode = DownloadStorageMode.PUBLIC_DOWNLOADS,
    val safTreeUri: String = "",
    val safTreeLabel: String = "",
    val defaultQuality: String = "",
    val wifiOnly: Boolean = true,
    val confirmCellular: Boolean = true,
    val maxConcurrent: Int = 2,
    val preferLocalPlayback: Boolean = true,
    val prioritizeActivePlayback: Boolean = true,
    val createNomedia: Boolean = true,
    val minFreeSpaceMb: Long = 512L,
    val autoResumeOnLaunch: Boolean = true,
) {
    fun normalized(): DownloadSettings = copy(
        maxConcurrent = maxConcurrent.coerceIn(1, 3),
        minFreeSpaceMb = minFreeSpaceMb.coerceIn(128L, 8192L),
        storageMode = if (storageMode == DownloadStorageMode.SAF_TREE && safTreeUri.isBlank()) {
            DownloadStorageMode.PUBLIC_DOWNLOADS
        } else {
            storageMode
        },
    )
}

internal data class CachedDramaInfo(
    val card: DramaCard,
    val detail: DramaDetail,
    val folderName: String,
    val updatedAt: Long = 0L,
)

internal data class EpisodeDownloadRecord(
    val seriesId: String,
    val episodeId: String,
    val episodeIndex: Int,
    val episodeTitle: String = "",
    val quality: String = "",
    val actualQualityLabel: String = "",
    val status: DownloadTaskStatus = DownloadTaskStatus.QUEUED,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val speedBytesPerSec: Long = 0L,
    val errorMessage: String? = null,
    val storageMode: DownloadStorageMode = DownloadStorageMode.PUBLIC_DOWNLOADS,
    val fileUri: String = "",
    val filePath: String = "",
    val fileName: String = "",
    val folderName: String = "",
    val fileSizeBytes: Long = 0L,
    val durationMs: Long = 0L,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val completedAt: Long = 0L,
) {
    val key: String get() = episodeDownloadKey(seriesId, episodeId)

    val progressFraction: Float
        get() = when {
            status == DownloadTaskStatus.COMPLETED -> 1f
            status == DownloadTaskStatus.EXPORTING -> 0.96f
            status == DownloadTaskStatus.PROCESSING -> 0.88f
            status == DownloadTaskStatus.DOWNLOADING && totalBytes > 0L ->
                (0.04f + 0.80f * (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
            else -> 0f
        }
}

internal data class DownloadSnapshot(
    val dramas: Map<String, CachedDramaInfo> = emptyMap(),
    val episodes: Map<String, EpisodeDownloadRecord> = emptyMap(),
    val storageError: String? = null,
)

internal data class CachedDramaGroup(
    val drama: CachedDramaInfo,
    val completedEpisodes: List<EpisodeDownloadRecord>,
    val totalBytes: Long,
)

internal data class StorageRootSummary(
    val mode: DownloadStorageMode,
    val displayPath: String,
    val availableBytes: Long,
    val writable: Boolean,
    val permissionRequired: Boolean = false,
)

internal fun episodeDownloadKey(seriesId: String, episodeId: String): String = "$seriesId:$episodeId"

internal fun formatEpisodeFileName(episodeIndex: Int, totalEpisodes: Int): String {
    val safeIndex = episodeIndex.coerceAtLeast(1)
    val digits = maxOf(2, maxOf(totalEpisodes, safeIndex).toString().length)
    return "第${safeIndex.toString().padStart(digits, '0')}集.mp4"
}

internal fun sanitizeFolderName(
    title: String,
    seriesId: String,
    existingDramas: Map<String, CachedDramaInfo> = emptyMap(),
): String {
    existingDramas[seriesId]?.folderName?.takeIf { it.isNotBlank() }?.let { return it }

    val cleaned = buildString(title.length) {
        for (ch in title.trim()) {
            when {
                ch.code < 32 || ch == '\u007F' -> Unit
                ch in charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|') -> append('_')
                else -> append(ch)
            }
        }
    }.trim('.', ' ').take(56).trim('.', ' ').ifBlank { "剧集_${seriesId.takeLast(6)}" }

    val reservedNames = setOf(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
    )
    val base = if (cleaned.uppercase(Locale.ROOT) in reservedNames) "${cleaned}_剧集" else cleaned

    val takenByOther = existingDramas.values
        .filter { it.card.id != seriesId }
        .mapTo(HashSet()) { it.folderName.lowercase(Locale.ROOT) }
    if (base.lowercase(Locale.ROOT) !in takenByOther) return base

    val suffix = "_${seriesId.takeLast(4).ifBlank { "1" }}"
    val candidate = "${base.take(56 - suffix.length)}$suffix"
    if (candidate.lowercase(Locale.ROOT) !in takenByOther) return candidate

    var counter = 2
    while (true) {
        val next = "${base.take(50)}_$counter"
        if (next.lowercase(Locale.ROOT) !in takenByOther) return next
        counter++
    }
}

internal fun normalizeQualityToken(quality: String): String {
    val q = quality.trim().lowercase(Locale.ROOT)
    return when {
        q.isEmpty() || q == "auto" || q == "best" || q == "自动" -> ""
        q.endsWith("p") -> q
        q.all { it.isDigit() } -> "${q}p"
        else -> q
    }
}

internal fun matchesRequestedQuality(record: EpisodeDownloadRecord, requestedQuality: String): Boolean {
    val wanted = normalizeQualityToken(requestedQuality)
    if (wanted.isEmpty()) return true
    val recReq = normalizeQualityToken(record.quality)
    if (recReq == wanted) return true
    val recActual = normalizeQualityToken(record.actualQualityLabel)
    return recActual == wanted
}

/**
 * What one cached episode is expected to weigh, learned from files already on this device.
 * Completed downloads are exact; files currently downloading contribute their advertised content length.
 */
internal data class SizeEstimateModel(
    /** Average bytes per episode for one drama at one quality, from completed files. */
    val seriesQualityBytes: Map<String, Long> = emptyMap(),
    /** Average bytes per episode for one drama across every quality, used when the quality changed. */
    val seriesBytes: Map<String, Long> = emptyMap(),
    /** Average bytes per episode for one quality across every drama. */
    val qualityBytes: Map<String, Long> = emptyMap(),
    /** Advertised remote sizes sampled from the provider for a drama/quality with nothing cached yet. */
    val probedBytes: Map<String, Long> = emptyMap(),
) {
    fun bytesPerEpisode(seriesId: String, quality: String): Long {
        val wanted = normalizeQualityToken(quality)
        seriesQualityBytes[sizeKey(seriesId, wanted)]?.let { return it }
        probedBytes[sizeKey(seriesId, wanted)]?.let { return it }
        seriesBytes[seriesId]?.let { return it }
        qualityBytes[wanted]?.let { return it }
        qualityBytes[""]?.let { return it }
        return fallbackBytesPerEpisode(wanted)
    }
}

internal fun sizeKey(seriesId: String, quality: String): String =
    "$seriesId|${normalizeQualityToken(quality)}"

/** Deliberately low fallback for 1–3 minute short-drama episodes; replaced as soon as a real file exists. */
internal fun fallbackBytesPerEpisode(quality: String): Long = when (normalizeQualityToken(quality)) {
    "1080p" -> 12L * MIB
    "720p" -> 7L * MIB
    "480p" -> 4L * MIB
    else -> 9L * MIB
}

private const val MIB = 1024L * 1024L

/**
 * Averages every completed download, and any partially downloaded one whose content length is known,
 * so the sheet's 预计体积 tracks what this device really produces instead of a hard-coded table.
 */
internal fun buildSizeEstimateModel(
    records: Collection<EpisodeDownloadRecord>,
    probed: Map<String, Long> = emptyMap(),
): SizeEstimateModel {
    val measured = records.mapNotNull { record ->
        val bytes = when {
            record.status == DownloadTaskStatus.COMPLETED && record.fileSizeBytes > 0L -> record.fileSizeBytes
            record.status == DownloadTaskStatus.DOWNLOADING && record.totalBytes > 0L -> record.totalBytes
            else -> 0L
        }
        if (bytes <= 0L) return@mapNotNull null
        val quality = normalizeQualityToken(
            record.actualQualityLabel.ifBlank { record.quality },
        )
        Triple(record.seriesId, quality, bytes)
    }
    val seriesAverages = measured
        .groupBy { sizeKey(it.first, it.second) }
        .mapValues { (_, group) -> group.sumOf { it.third } / group.size }
    val dramaAverages = measured
        .groupBy { it.first }
        .mapValues { (_, group) -> group.sumOf { it.third } / group.size }
    val qualityAverages = measured
        .groupBy { it.second }
        .mapValues { (_, group) -> group.sumOf { it.third } / group.size }
    return SizeEstimateModel(
        seriesQualityBytes = seriesAverages,
        seriesBytes = dramaAverages,
        qualityBytes = qualityAverages,
        probedBytes = probed,
    )
}

/** Total expected size for [episodes] of [seriesId]; the caller shows it as 预计. */
internal fun estimateDownloadBytes(
    episodes: List<Episode>,
    seriesId: String,
    quality: String,
    model: SizeEstimateModel,
): Long = episodes.size.toLong() * model.bytesPerEpisode(seriesId, quality)

/**
 * Pure selection helpers for gallery-style drag multi-select and endpoint range selection.
 */
internal object DragSelectRangeMath {
    fun applyDragRange(
        baseSelected: Set<String>,
        orderedIds: List<String>,
        selectableIds: Set<String>,
        anchorPos: Int,
        currentPos: Int,
        select: Boolean,
    ): Set<String> {
        if (orderedIds.isEmpty() || anchorPos !in orderedIds.indices || currentPos !in orderedIds.indices) {
            return baseSelected
        }
        val from = minOf(anchorPos, currentPos)
        val to = maxOf(anchorPos, currentPos)
        val result = LinkedHashSet(baseSelected)
        for (idx in from..to) {
            val id = orderedIds[idx]
            if (id !in selectableIds) continue
            if (select) result.add(id) else result.remove(id)
        }
        return result
    }

    fun applyEndpointRange(
        baseSelected: Set<String>,
        orderedIds: List<String>,
        selectableIds: Set<String>,
        startPos: Int,
        endPos: Int,
    ): Set<String> = applyDragRange(
        baseSelected = baseSelected,
        orderedIds = orderedIds,
        selectableIds = selectableIds,
        anchorPos = startPos,
        currentPos = endPos,
        select = true,
    )

    /** Picks up to [count] unselected, selectable episodes starting from [startPos], wrapping if needed. */
    fun pickNextBatch(
        baseSelected: Set<String>,
        orderedIds: List<String>,
        selectableIds: Set<String>,
        startPos: Int,
        count: Int,
    ): Set<String> {
        if (orderedIds.isEmpty() || count <= 0) return baseSelected
        val from = if (startPos in orderedIds.indices) startPos else 0
        val result = LinkedHashSet(baseSelected)
        var added = 0
        for (idx in from until orderedIds.size) {
            val id = orderedIds[idx]
            if (id in selectableIds && result.add(id)) {
                if (++added >= count) return result
            }
        }
        for (idx in 0 until from) {
            val id = orderedIds[idx]
            if (id in selectableIds && result.add(id)) {
                if (++added >= count) return result
            }
        }
        return result
    }
}
