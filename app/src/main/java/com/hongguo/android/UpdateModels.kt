package com.hongguo.android

import com.hongguo.api.util.Json
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Comparable release version supporting 2–4 dot-separated numeric parts and optional prerelease tags
 * (`-alpha.N`, `-beta.N`, `-rc.N`), where `alpha < beta < rc < stable`.
 */
data class ReleaseVersion(
    val numbers: List<Int>,
    val prereleaseLabel: String? = null,
    val prereleaseNumber: Int = 0,
) : Comparable<ReleaseVersion> {
    val isPrerelease: Boolean get() = prereleaseLabel != null

    val normalized: String get() = buildString {
        append(numbers.joinToString("."))
        if (prereleaseLabel != null) {
            append('-').append(prereleaseLabel).append('.').append(prereleaseNumber)
        }
    }

    private fun prereleaseRank(): Int = when (prereleaseLabel) {
        "alpha" -> 1
        "beta" -> 2
        "rc" -> 3
        null -> 4
        else -> 0
    }

    override fun compareTo(other: ReleaseVersion): Int {
        val maxParts = maxOf(numbers.size, other.numbers.size)
        for (i in 0 until maxParts) {
            val a = numbers.getOrElse(i) { 0 }
            val b = other.numbers.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        val rankCmp = prereleaseRank().compareTo(other.prereleaseRank())
        if (rankCmp != 0) return rankCmp
        return prereleaseNumber.compareTo(other.prereleaseNumber)
    }

    companion object {
        private val PATTERN = Regex(
            "^[vV]?(\\d{1,6}(?:\\.\\d{1,6}){1,3})(?:-(alpha|beta|rc)\\.?([1-9]\\d{0,5}))?$",
            RegexOption.IGNORE_CASE,
        )

        fun parse(raw: String): ReleaseVersion? {
            val trimmed = raw.trim()
            val match = PATTERN.matchEntire(trimmed) ?: return null
            val parts = match.groupValues[1].split('.').map { it.toIntOrNull() ?: return null }
            val label = match.groupValues[2].lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
            val num = if (label != null) match.groupValues[3].toIntOrNull() ?: return null else 0
            return ReleaseVersion(parts, label, num)
        }
    }
}

data class AppUpdate(
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val notes: String,
    val publishedAt: String = "",
    val isBeta: Boolean = false,
    val tagName: String = "v$versionName",
    /** Optional metadata for fixtures; GitHub Releases API leaves these null and PackageManager verifies the APK. */
    val versionCode: Long? = null,
    val minSdk: Int? = null,
) {
    fun isNewerThan(installedVersionName: String, installedVersionCode: Long? = null): Boolean {
        if (versionCode != null && installedVersionCode != null) {
            require(installedVersionCode >= 0) { "UPDATE_INSTALLED_VERSION_INVALID" }
            return versionCode > installedVersionCode
        }
        val candidate = ReleaseVersion.parse(versionName) ?: return false
        val installed = ReleaseVersion.parse(installedVersionName) ?: return false
        return candidate > installed
    }
}

/** Parsed candidates from a single GitHub Releases list response, covering both stable and beta channels. */
data class ReleaseCatalog(
    val stable: AppUpdate? = null,
    val latestIncludingBeta: AppUpdate? = null,
) {
    fun select(includeBeta: Boolean): AppUpdate? = if (includeBeta) latestIncludingBeta else stable
}

/** Parses GitHub Releases API JSON directly using GitHub's native immutable asset SHA-256 digest. */
object GitHubReleaseCodec {
    const val MAX_RELEASES_BYTES = 512 * 1024
    const val MAX_APK_BYTES = 150L * 1024 * 1024
    private const val MAX_NOTES_CHARS = 32 * 1024
    private const val EXPECTED_APK_PREFIX = "hongguo-lite-v"
    private val TAG_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
    private val SHA256_DIGEST = Regex("^sha256:([0-9a-fA-F]{64})$", RegexOption.IGNORE_CASE)
    private val SHA256_HEX = Regex("^[0-9a-fA-F]{64}$")

    fun parse(json: String, expectedRepository: String): ReleaseCatalog {
        val repository = validatedRepository(expectedRepository)
        require(json.toByteArray(StandardCharsets.UTF_8).size <= MAX_RELEASES_BYTES) { "UPDATE_RELEASES_TOO_LARGE" }
        val text = json.trim().removePrefix("\uFEFF")
        validateDepth(text)
        val releases = try {
            Json.parse(text) as? List<*>
        } catch (_: RuntimeException) {
            null
        } ?: throw IllegalArgumentException("UPDATE_RELEASES_INVALID_JSON")

        val parsed = releases.mapNotNull { entry ->
            parseReleaseEntry(entry as? Map<*, *> ?: return@mapNotNull null, repository)
        }
        val stable = parsed
            .filter { !it.second.isBeta }
            .maxWithOrNull(compareBy<Pair<ReleaseVersion, AppUpdate>> { it.first }.thenBy { it.second.publishedAt })
            ?.second
        val latest = parsed
            .maxWithOrNull(compareBy<Pair<ReleaseVersion, AppUpdate>> { it.first }.thenBy { it.second.publishedAt })
            ?.second
        return ReleaseCatalog(stable = stable, latestIncludingBeta = latest)
    }

    private fun parseReleaseEntry(release: Map<*, *>, repository: String): Pair<ReleaseVersion, AppUpdate>? {
        if (release["draft"] != false) return null
        val tag = (release["tag_name"] as? String)?.trim() ?: return null
        if (!TAG_PATTERN.matches(tag)) return null
        val version = ReleaseVersion.parse(tag) ?: return null
        val isBeta = (release["prerelease"] == true) || version.isPrerelease

        val publishedAt = optionalSafeText(release["published_at"], 128)
        val notes = normalizeNotes(release["body"] as? String)
        val assets = release["assets"] as? List<*> ?: return null
        val asset = selectApkAsset(assets, repository, tag, version.normalized) ?: return null

        val update = AppUpdate(
            versionName = version.normalized,
            apkUrl = asset.url,
            sha256 = asset.sha256,
            sizeBytes = asset.sizeBytes,
            notes = notes,
            publishedAt = publishedAt,
            isBeta = isBeta,
            tagName = tag,
        )
        return version to update
    }

    private data class VerifiedAsset(
        val name: String,
        val url: String,
        val sizeBytes: Long,
        val sha256: String,
    )

    private fun selectApkAsset(
        assets: List<*>,
        repository: String,
        tag: String,
        versionName: String,
    ): VerifiedAsset? {
        val candidates = assets.mapNotNull { raw ->
            val fields = raw as? Map<*, *> ?: return@mapNotNull null
            if (fields["state"] != "uploaded") return@mapNotNull null
            val name = (fields["name"] as? String)?.trim() ?: return@mapNotNull null
            if (!name.endsWith(".apk", ignoreCase = true) ||
                name.endsWith("-unsigned.apk", ignoreCase = true) ||
                name.endsWith("-debug.apk", ignoreCase = true)
            ) {
                return@mapNotNull null
            }
            val url = (fields["browser_download_url"] as? String)?.trim() ?: return@mapNotNull null
            if (url.length > 2048) return@mapNotNull null
            try {
                UpdateSources.checkedReleaseApkUri(url, expectedRepository = repository, expectedTag = tag)
            } catch (_: IllegalArgumentException) {
                return@mapNotNull null
            }
            val size = boundedLong(fields["size"], 1L, MAX_APK_BYTES) ?: return@mapNotNull null
            val digestRaw = (fields["digest"] as? String)?.trim() ?: return@mapNotNull null
            val digestMatch = SHA256_DIGEST.matchEntire(digestRaw) ?: return@mapNotNull null
            val sha256 = digestMatch.groupValues[1].lowercase(Locale.ROOT)
            VerifiedAsset(name, url, size, sha256)
        }
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates.single()
        val preferredName = "$EXPECTED_APK_PREFIX$versionName.apk"
        candidates.firstOrNull { it.name.equals(preferredName, ignoreCase = true) }?.let { return it }
        val matchingVersion = candidates.filter { it.name.contains(versionName, ignoreCase = true) }
        return if (matchingVersion.size == 1) matchingVersion.single() else null
    }

    internal fun validatedRepository(value: String): String {
        require(value == value.trim() && value.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_.-]{1,100}"))) {
            "UPDATE_REPOSITORY_INVALID"
        }
        require(value.substringAfter('/') !in listOf(".", "..")) { "UPDATE_REPOSITORY_INVALID" }
        return value
    }

    internal fun validateDepth(text: String) {
        var quoted = false
        var escaped = false
        var depth = 0
        text.forEach { character ->
            if (quoted) {
                if (escaped) escaped = false
                else if (character == '\\') escaped = true
                else if (character == '"') quoted = false
            } else when (character) {
                '"' -> quoted = true
                '{', '[' -> {
                    depth++
                    require(depth <= 16) { "UPDATE_RELEASES_TOO_DEEP" }
                }
                '}', ']' -> depth--
            }
        }
    }

    /** Compact serialization for ETag-backed SharedPreferences cache; re-validates every security boundary on read. */
    internal fun encodeCache(catalog: ReleaseCatalog): String = Json.stringify(
        linkedMapOf<String, Any?>(
            "schemaVersion" to 1,
            "stable" to catalog.stable?.toCacheMap(),
            "latest" to catalog.latestIncludingBeta?.toCacheMap(),
        ),
    )

    internal fun decodeCache(json: String, expectedRepository: String): ReleaseCatalog? = runCatching {
        val repository = validatedRepository(expectedRepository)
        if (json.isBlank() || json.length > MAX_RELEASES_BYTES) return null
        validateDepth(json)
        val root = Json.parseObject(json)
        if (boundedLong(root["schemaVersion"], 1L, 1L) != 1L) return null
        val stable = (root["stable"] as? Map<*, *>)?.let { decodeCachedUpdate(it, repository) }
        val latest = (root["latest"] as? Map<*, *>)?.let { decodeCachedUpdate(it, repository) }
        ReleaseCatalog(stable = stable, latestIncludingBeta = latest)
    }.getOrNull()

    private fun AppUpdate.toCacheMap(): Map<String, Any> = linkedMapOf(
        "versionName" to versionName,
        "tagName" to tagName,
        "apkUrl" to apkUrl,
        "sha256" to sha256,
        "sizeBytes" to sizeBytes,
        "notes" to notes,
        "publishedAt" to publishedAt,
        "isBeta" to isBeta,
    )

    private fun decodeCachedUpdate(raw: Map<*, *>, repository: String): AppUpdate? {
        val versionName = (raw["versionName"] as? String)?.trim() ?: return null
        val version = ReleaseVersion.parse(versionName) ?: return null
        val tagName = (raw["tagName"] as? String)?.trim() ?: return null
        if (!TAG_PATTERN.matches(tagName)) return null
        val apkUrl = (raw["apkUrl"] as? String)?.trim() ?: return null
        UpdateSources.checkedReleaseApkUri(apkUrl, expectedRepository = repository, expectedTag = tagName)
        val sha256 = (raw["sha256"] as? String)?.trim()?.takeIf { SHA256_HEX.matches(it) }?.lowercase(Locale.ROOT) ?: return null
        val sizeBytes = boundedLong(raw["sizeBytes"], 1L, MAX_APK_BYTES) ?: return null
        val notes = normalizeNotes(raw["notes"] as? String)
        val publishedAt = optionalSafeText(raw["publishedAt"], 128)
        val isBeta = raw["isBeta"] == true || version.isPrerelease
        return AppUpdate(
            versionName = version.normalized,
            apkUrl = apkUrl,
            sha256 = sha256,
            sizeBytes = sizeBytes,
            notes = notes,
            publishedAt = publishedAt,
            isBeta = isBeta,
            tagName = tagName,
        )
    }

    private fun boundedLong(value: Any?, minimum: Long, maximum: Long): Long? {
        val parsed = when (value) {
            is Long -> BigInteger.valueOf(value)
            is Int -> BigInteger.valueOf(value.toLong())
            is BigInteger -> value
            else -> return null
        }
        return if (parsed >= BigInteger.valueOf(minimum) && parsed <= BigInteger.valueOf(maximum)) {
            parsed.toLong()
        } else null
    }

    private fun optionalSafeText(value: Any?, maxLen: Int): String {
        val text = (value as? String)?.trim() ?: return ""
        if (text.length > maxLen || text.any { it.isISOControl() }) return ""
        return text
    }

    private fun normalizeNotes(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.replace("\r\n", "\n").replace('\r', '\n').trim().take(MAX_NOTES_CHARS)
    }
}
