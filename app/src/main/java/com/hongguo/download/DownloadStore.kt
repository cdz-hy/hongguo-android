package com.hongguo.download

import android.content.Context
import android.content.SharedPreferences
import android.util.AtomicFile
import com.hongguo.android.CastMember
import com.hongguo.android.DramaCard
import com.hongguo.android.DramaDetail
import com.hongguo.android.Episode
import com.hongguo.api.util.Json
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

internal object DownloadCodec {
    private const val VERSION = 1L
    private const val MAX_JSON_CHARS = 12 * 1024 * 1024

    fun encode(snapshot: DownloadSnapshot): String = Json.stringify(
        linkedMapOf<String, Any>(
            "version" to VERSION,
            "dramas" to snapshot.dramas.values.sortedByDescending { it.updatedAt }.map(::encodeDrama),
            "episodes" to snapshot.episodes.values.sortedBy { it.createdAt }.map(::encodeEpisode),
        )
    )

    fun decodeChecked(json: String?): DownloadSnapshot {
        if (json == null) return DownloadSnapshot()
        require(json.isNotBlank() && json.length <= MAX_JSON_CHARS) { "离线缓存索引文件异常" }
        val root = Json.optObj(Json.parse(json)) ?: error("Invalid download root")
        val ver = Json.optLong(root["version"], 0L)
        require(ver == VERSION) { "不支持的离线缓存索引版本: $ver" }

        val dramas = linkedMapOf<String, CachedDramaInfo>()
        Json.optArr(root["dramas"]).forEach { raw ->
            val obj = Json.optObj(raw) ?: return@forEach
            val drama = decodeDrama(obj) ?: return@forEach
            dramas[drama.card.id] = drama
        }

        val episodes = linkedMapOf<String, EpisodeDownloadRecord>()
        Json.optArr(root["episodes"]).forEach { raw ->
            val obj = Json.optObj(raw) ?: return@forEach
            val record = decodeEpisode(obj) ?: return@forEach
            episodes[record.key] = record
        }
        return DownloadSnapshot(dramas = dramas, episodes = episodes)
    }

    /** On cold start, any previously running task cannot still be running in memory. */
    fun recoverInterruptedOnStartup(
        snapshot: DownloadSnapshot,
        autoResume: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): DownloadSnapshot {
        var changed = false
        val updated = LinkedHashMap<String, EpisodeDownloadRecord>(snapshot.episodes.size)
        for ((key, record) in snapshot.episodes) {
            if (record.status.isActive || (!autoResume && record.status == DownloadTaskStatus.QUEUED)) {
                val recoveredStatus = if (autoResume) DownloadTaskStatus.QUEUED else DownloadTaskStatus.PAUSED
                updated[key] = record.copy(
                    status = recoveredStatus,
                    speedBytesPerSec = 0L,
                    errorMessage = null,
                    updatedAt = nowMs,
                )
                changed = true
            } else if (record.speedBytesPerSec != 0L) {
                updated[key] = record.copy(speedBytesPerSec = 0L)
                changed = true
            } else {
                updated[key] = record
            }
        }
        return if (changed) snapshot.copy(episodes = updated) else snapshot
    }

    private fun encodeDrama(info: CachedDramaInfo): Map<String, Any> = linkedMapOf(
        "id" to info.card.id,
        "title" to info.card.title,
        "cover" to info.card.cover,
        "episode_count" to info.card.episodeCount,
        "summary" to info.card.summary,
        "first_episode_vid" to info.card.firstEpisodeVid,
        "folder_name" to info.folderName,
        "updated_at" to info.updatedAt,
        "heat_text" to info.detail.heatText,
        "hot_score" to info.detail.hotScore,
        "favorites" to info.detail.favorites,
        "episodes" to info.detail.episodes.map { ep ->
            linkedMapOf<String, Any>(
                "id" to ep.id,
                "index" to ep.index,
                "title" to ep.title,
                "comment_count" to ep.commentCount,
            )
        },
        "cast" to info.detail.cast.map { member ->
            linkedMapOf<String, Any>(
                "id" to member.id,
                "name" to member.name,
                "role" to member.role,
                "avatar" to member.avatar,
                "intro" to member.intro,
            )
        },
    )

    private fun decodeDrama(obj: Map<String, Any?>): CachedDramaInfo? {
        val id = Json.optStr(obj["id"], "").trim()
        val title = Json.optStr(obj["title"], "").trim()
        if (id.isBlank() || title.isBlank()) return null
        val cover = Json.optStr(obj["cover"], "")
        val episodeCount = Json.optInt(obj["episode_count"], 0).coerceAtLeast(0)
        val summary = Json.optStr(obj["summary"], "")
        val firstVid = Json.optStr(obj["first_episode_vid"], "")
        val folderName = Json.optStr(obj["folder_name"], "").trim().ifBlank { sanitizeFolderName(title, id) }
        val updatedAt = Json.optLong(obj["updated_at"], 0L).coerceAtLeast(0L)
        val episodes = Json.optArr(obj["episodes"]).mapNotNull { raw ->
            val row = Json.optObj(raw) ?: return@mapNotNull null
            val epId = Json.optStr(row["id"], "").trim()
            if (epId.isBlank()) return@mapNotNull null
            Episode(
                id = epId,
                index = Json.optInt(row["index"], 0),
                title = Json.optStr(row["title"], ""),
                commentCount = Json.optLong(row["comment_count"], 0L),
            )
        }.sortedBy { it.index }
        val cast = Json.optArr(obj["cast"]).mapNotNull { raw ->
            val row = Json.optObj(raw) ?: return@mapNotNull null
            val name = Json.optStr(row["name"], "").trim()
            if (name.isBlank()) return@mapNotNull null
            CastMember(
                id = Json.optStr(row["id"], name),
                name = name,
                role = Json.optStr(row["role"], ""),
                avatar = Json.optStr(row["avatar"], ""),
                intro = Json.optStr(row["intro"], ""),
            )
        }
        val card = DramaCard(
            id = id,
            title = title,
            cover = cover,
            episodeCount = maxOf(episodeCount, episodes.size),
            summary = summary,
            firstEpisodeVid = firstVid,
        )
        val detail = DramaDetail(
            id = id,
            title = title,
            cover = cover,
            summary = summary,
            episodes = episodes,
            cast = cast,
            heatText = Json.optStr(obj["heat_text"], ""),
            hotScore = Json.optLong(obj["hot_score"], 0L),
            favorites = Json.optLong(obj["favorites"], 0L),
        )
        return CachedDramaInfo(card = card, detail = detail, folderName = folderName, updatedAt = updatedAt)
    }

    private fun encodeEpisode(record: EpisodeDownloadRecord): Map<String, Any> = linkedMapOf<String, Any>(
        "series_id" to record.seriesId,
        "episode_id" to record.episodeId,
        "episode_index" to record.episodeIndex,
        "episode_title" to record.episodeTitle,
        "quality" to record.quality,
        "actual_quality_label" to record.actualQualityLabel,
        "status" to record.status.name,
        "downloaded_bytes" to record.downloadedBytes,
        "total_bytes" to record.totalBytes,
        "storage_mode" to record.storageMode.key,
        "file_uri" to record.fileUri,
        "file_path" to record.filePath,
        "file_name" to record.fileName,
        "folder_name" to record.folderName,
        "file_size_bytes" to record.fileSizeBytes,
        "duration_ms" to record.durationMs,
        "created_at" to record.createdAt,
        "updated_at" to record.updatedAt,
        "completed_at" to record.completedAt,
    ).apply {
        record.errorMessage?.let { put("error_message", it) }
    }

    private fun decodeEpisode(obj: Map<String, Any?>): EpisodeDownloadRecord? {
        val seriesId = Json.optStr(obj["series_id"], "").trim()
        val episodeId = Json.optStr(obj["episode_id"], "").trim()
        if (seriesId.isBlank() || episodeId.isBlank()) return null
        val statusName = Json.optStr(obj["status"], "")
        val status = DownloadTaskStatus.entries.firstOrNull { it.name == statusName } ?: DownloadTaskStatus.FAILED
        return EpisodeDownloadRecord(
            seriesId = seriesId,
            episodeId = episodeId,
            episodeIndex = Json.optInt(obj["episode_index"], 0),
            episodeTitle = Json.optStr(obj["episode_title"], ""),
            quality = normalizeQualityToken(Json.optStr(obj["quality"], "")),
            actualQualityLabel = Json.optStr(obj["actual_quality_label"], ""),
            status = status,
            downloadedBytes = Json.optLong(obj["downloaded_bytes"], 0L).coerceAtLeast(0L),
            totalBytes = Json.optLong(obj["total_bytes"], -1L),
            speedBytesPerSec = 0L,
            errorMessage = obj["error_message"] as? String,
            storageMode = DownloadStorageMode.fromKey(Json.optStr(obj["storage_mode"], null)),
            fileUri = Json.optStr(obj["file_uri"], ""),
            filePath = Json.optStr(obj["file_path"], ""),
            fileName = Json.optStr(obj["file_name"], ""),
            folderName = Json.optStr(obj["folder_name"], ""),
            fileSizeBytes = Json.optLong(obj["file_size_bytes"], 0L).coerceAtLeast(0L),
            durationMs = Json.optLong(obj["duration_ms"], 0L).coerceAtLeast(0L),
            createdAt = Json.optLong(obj["created_at"], 0L).coerceAtLeast(0L),
            updatedAt = Json.optLong(obj["updated_at"], 0L).coerceAtLeast(0L),
            completedAt = Json.optLong(obj["completed_at"], 0L).coerceAtLeast(0L),
        )
    }
}

internal interface DownloadPersistence {
    fun load(): DownloadSnapshot
    fun save(snapshot: DownloadSnapshot)
}

internal class FileDownloadPersistence(directory: File) : DownloadPersistence {
    private val dir = directory.apply { mkdirs() }
    private val file = AtomicFile(File(dir, "downloads-v1.json"))

    override fun load(): DownloadSnapshot {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) {
            return DownloadSnapshot()
        }
        val bytes = file.openRead().use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > 12 * 1024 * 1024) throw IOException("离线缓存索引过大")
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
        return DownloadCodec.decodeChecked(String(bytes, Charsets.UTF_8))
    }

    override fun save(snapshot: DownloadSnapshot) {
        val bytes = DownloadCodec.encode(snapshot).toByteArray(Charsets.UTF_8)
        var output: java.io.FileOutputStream? = null
        try {
            dir.mkdirs()
            output = file.startWrite()
            output.write(bytes)
            output.fd.sync()
            file.finishWrite(output)
        } catch (error: Exception) {
            output?.let { file.failWrite(it) }
            throw IOException("保存离线缓存索引失败", error)
        }
    }
}

internal class DownloadStore(
    private val persistence: DownloadPersistence,
    private val autoResumeOnLaunch: () -> Boolean = { true },
) {
    constructor(context: Context, autoResumeOnLaunch: () -> Boolean = { true }) : this(
        FileDownloadPersistence(File(context.applicationContext.noBackupFilesDir, "downloads")),
        autoResumeOnLaunch,
    )

    private val lock = Any()
    private val mutableState = MutableStateFlow(DownloadSnapshot())
    val state: StateFlow<DownloadSnapshot> = mutableState.asStateFlow()
    @Volatile private var loaded = false

    fun ensureLoaded(): DownloadSnapshot = synchronized(lock) {
        if (!loaded) loadLocked()
        mutableState.value
    }

    fun reload(): DownloadSnapshot = synchronized(lock) { loadLocked() }

    private fun loadLocked(): DownloadSnapshot {
        return try {
            val decoded = persistence.load()
            val recovered = DownloadCodec.recoverInterruptedOnStartup(decoded, autoResumeOnLaunch())
            mutableState.value = recovered
            loaded = true
            if (recovered != decoded) {
                // Best-effort persistence on cold start so a full disk never hides already-cached dramas.
                runCatching { persistence.save(recovered) }
            }
            recovered
        } catch (_: Exception) {
            val errored = mutableState.value.copy(storageError = "离线缓存索引读取失败，原有缓存文件已保留。")
            mutableState.value = errored
            loaded = true
            errored
        }
    }

    fun mutate(persist: Boolean = true, transform: (DownloadSnapshot) -> DownloadSnapshot): DownloadSnapshot {
        synchronized(lock) {
            if (!loaded) loadLocked()
            val current = mutableState.value
            if (current.storageError != null) return current
            val next = transform(current)
            if (next == current) return current
            if (persist) {
                runCatching { persistence.save(next) }
            }
            mutableState.value = next
            return next
        }
    }
}

internal class DownloadSettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
    private val mutableState = MutableStateFlow(read())
    val state: StateFlow<DownloadSettings> = mutableState.asStateFlow()

    private fun read(): DownloadSettings = DownloadSettings(
        storageMode = DownloadStorageMode.fromKey(prefs.getString(KEY_STORAGE_MODE, null)),
        safTreeUri = prefs.getString(KEY_SAF_TREE_URI, "").orEmpty(),
        safTreeLabel = prefs.getString(KEY_SAF_TREE_LABEL, "").orEmpty(),
        defaultQuality = normalizeQualityToken(prefs.getString(KEY_DEFAULT_QUALITY, "").orEmpty()),
        wifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, true),
        confirmCellular = prefs.getBoolean(KEY_CONFIRM_CELLULAR, true),
        maxConcurrent = prefs.getInt(KEY_MAX_CONCURRENT, 2),
        preferLocalPlayback = prefs.getBoolean(KEY_PREFER_LOCAL, true),
        prioritizeActivePlayback = prefs.getBoolean(KEY_PRIORITIZE_PLAYBACK, true),
        createNomedia = prefs.getBoolean(KEY_CREATE_NOMEDIA, true),
        minFreeSpaceMb = prefs.getLong(KEY_MIN_FREE_MB, 512L),
        autoResumeOnLaunch = prefs.getBoolean(KEY_AUTO_RESUME, true),
    ).normalized()

    fun update(transform: (DownloadSettings) -> DownloadSettings): DownloadSettings {
        val next = transform(mutableState.value).normalized()
        prefs.edit()
            .putString(KEY_STORAGE_MODE, next.storageMode.key)
            .putString(KEY_SAF_TREE_URI, next.safTreeUri)
            .putString(KEY_SAF_TREE_LABEL, next.safTreeLabel)
            .putString(KEY_DEFAULT_QUALITY, next.defaultQuality)
            .putBoolean(KEY_WIFI_ONLY, next.wifiOnly)
            .putBoolean(KEY_CONFIRM_CELLULAR, next.confirmCellular)
            .putInt(KEY_MAX_CONCURRENT, next.maxConcurrent)
            .putBoolean(KEY_PREFER_LOCAL, next.preferLocalPlayback)
            .putBoolean(KEY_PRIORITIZE_PLAYBACK, next.prioritizeActivePlayback)
            .putBoolean(KEY_CREATE_NOMEDIA, next.createNomedia)
            .putLong(KEY_MIN_FREE_MB, next.minFreeSpaceMb)
            .putBoolean(KEY_AUTO_RESUME, next.autoResumeOnLaunch)
            .apply()
        mutableState.value = next
        return next
    }

    companion object {
        private const val PREFS_FILE = "hongguo_downloads_settings"
        private const val KEY_STORAGE_MODE = "storage_mode"
        private const val KEY_SAF_TREE_URI = "saf_tree_uri"
        private const val KEY_SAF_TREE_LABEL = "saf_tree_label"
        private const val KEY_DEFAULT_QUALITY = "default_quality"
        private const val KEY_WIFI_ONLY = "wifi_only"
        private const val KEY_CONFIRM_CELLULAR = "confirm_cellular"
        private const val KEY_MAX_CONCURRENT = "max_concurrent"
        private const val KEY_PREFER_LOCAL = "prefer_local"
        private const val KEY_PRIORITIZE_PLAYBACK = "prioritize_playback"
        private const val KEY_CREATE_NOMEDIA = "create_nomedia"
        private const val KEY_MIN_FREE_MB = "min_free_mb"
        private const val KEY_AUTO_RESUME = "auto_resume"
    }
}
