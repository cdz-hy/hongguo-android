package com.hongguo.android

import java.net.URI
import java.util.Locale

/** Validates public GitHub release URLs, Releases API endpoints, and signed asset redirects. */
object UpdateSources {
    internal const val USER_AGENT = "hongguo-android-updater"
    private val assetHosts = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")

    internal fun releasesApiUri(repository: String): URI {
        val valid = GitHubReleaseCodec.validatedRepository(repository)
        return URI("https://api.github.com/repos/$valid/releases?per_page=10")
    }

    internal fun releasesAtomUri(repository: String): URI {
        val valid = GitHubReleaseCodec.validatedRepository(repository)
        return URI("https://github.com/$valid/releases.atom")
    }

    internal fun expandedAssetsUri(repository: String, tag: String): URI {
        val validRepo = GitHubReleaseCodec.validatedRepository(repository)
        val validTag = GitHubReleaseCodec.validatedTag(tag)
        return URI("https://github.com/$validRepo/releases/expanded_assets/$validTag")
    }

    fun checkedReleaseUri(raw: String): URI = canonicalReleaseAssetUri(raw, expectedRepository = null, expectedTag = null, requireApk = false)

    fun checkedReleaseApkUri(raw: String, expectedRepository: String? = null, expectedTag: String? = null): URI =
        canonicalReleaseAssetUri(raw, expectedRepository = expectedRepository, expectedTag = expectedTag, requireApk = true)

    fun checkedTransportUri(raw: String): URI {
        val uri = secureUri(raw)
        val host = uri.host.lowercase(Locale.ROOT)
        when {
            host == "github.com" -> canonicalReleaseAssetUri(raw, expectedRepository = null, expectedTag = null, requireApk = false)
            host in assetHosts -> Unit // GitHub asset redirects contain an expiring signed query.
            else -> throw IllegalArgumentException("UPDATE_SOURCE_URL_INVALID")
        }
        return uri
    }

    fun resolveRedirect(current: URI, location: String): URI {
        val target = try {
            when {
                location.startsWith("//") -> "${current.scheme}:$location"
                location.startsWith('/') -> "${current.scheme}://${current.rawAuthority}$location"
                else -> java.net.URL(current.toURL(), location).toString()
            }
        } catch (_: Exception) { throw IllegalArgumentException("UPDATE_SOURCE_URL_INVALID") }
        return checkedTransportUri(target)
    }

    internal fun sanitizeEtag(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        if (trimmed.isEmpty() || trimmed.length > 256) return null
        if (trimmed.any { it.code < 0x20 || it.code >= 0x7f }) return null
        return trimmed
    }

    private fun canonicalReleaseAssetUri(
        raw: String,
        expectedRepository: String?,
        expectedTag: String?,
        requireApk: Boolean,
    ): URI {
        val uri = secureUri(raw)
        require(uri.host.equals("github.com", true) && uri.rawQuery == null) { "UPDATE_SOURCE_URL_INVALID" }
        val path = uri.path.orEmpty()
        require(path.startsWith('/') && path.none { it.isISOControl() || it == '\\' }) { "UPDATE_SOURCE_URL_INVALID" }
        // Encoded slashes/dots cannot alter the path structure of the release URL.
        require(!uri.rawPath.orEmpty().contains(Regex("%(2f|5c|25)", RegexOption.IGNORE_CASE))) { "UPDATE_SOURCE_URL_INVALID" }
        val parts = path.removePrefix("/").split('/')
        require(
            parts.size == 6 && parts.none { it.isBlank() || it == "." || it == ".." } &&
                parts[0].matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}")) &&
                parts[1].matches(Regex("[A-Za-z0-9_.-]{1,100}")) &&
                parts[2] == "releases" &&
                ((parts[3] == "latest" && parts[4] == "download") || parts[3] == "download"),
        ) { "UPDATE_SOURCE_URL_INVALID" }
        if (expectedRepository != null) {
            val repo = GitHubReleaseCodec.validatedRepository(expectedRepository)
            require("${parts[0]}/${parts[1]}".equals(repo, ignoreCase = true)) { "UPDATE_APK_REPOSITORY_MISMATCH" }
        }
        if (expectedTag != null) {
            require(parts[3] == "download" && parts[4] == expectedTag) { "UPDATE_APK_TAG_MISMATCH" }
        }
        if (requireApk) {
            require(parts[3] == "download" && parts[5].endsWith(".apk", ignoreCase = true)) { "UPDATE_APK_URL_INVALID" }
        }
        return uri
    }

    private fun secureUri(raw: String): URI {
        val uri = try { URI(raw) } catch (_: Exception) { throw IllegalArgumentException("UPDATE_SOURCE_URL_INVALID") }
        require(
            uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
                uri.rawFragment == null && !uri.isOpaque && (uri.port == -1 || uri.port == 443),
        ) { "UPDATE_SOURCE_URL_INVALID" }
        return uri
    }
}
