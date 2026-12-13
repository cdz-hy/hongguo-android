package com.hongguo.android

import java.net.URI
import java.util.Locale

/** Validates public GitHub release URLs and signed asset redirects for direct app updates. */
object UpdateSources {
    private val assetHosts = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")

    fun checkedReleaseUri(raw: String): URI = canonicalUri(raw)

    internal fun betaReleaseListUrl(repository: String): String {
        UpdateManifestCodec.validatedRepository(repository)
        return "https://api.github.com/repos/$repository/releases?per_page=10"
    }

    fun checkedTransportUri(raw: String): URI {
        val uri = secureUri(raw)
        val host = uri.host.lowercase(Locale.ROOT)
        when {
            host == "github.com" -> canonicalUri(raw)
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

    private fun canonicalUri(raw: String): URI {
        val uri = secureUri(raw)
        require(uri.host.equals("github.com", true) && uri.rawQuery == null) { "UPDATE_SOURCE_URL_INVALID" }
        val path = uri.path.orEmpty()
        require(path.startsWith('/') && path.none { it.isISOControl() || it == '\\' }) { "UPDATE_SOURCE_URL_INVALID" }
        val parts = path.removePrefix("/").split('/')
        require(parts.size == 6 && parts.none { it.isBlank() || it == "." || it == ".." }
            && parts[0].matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}"))
            && parts[1].matches(Regex("[A-Za-z0-9_.-]{1,100}")) && parts[2] == "releases"
            && ((parts[3] == "latest" && parts[4] == "download") || parts[3] == "download")) {
            "UPDATE_SOURCE_URL_INVALID"
        }
        // Encoded slashes/dots cannot alter the path structure of the release URL.
        require(!uri.rawPath.orEmpty().contains(Regex("%(2f|5c|25)", RegexOption.IGNORE_CASE))) { "UPDATE_SOURCE_URL_INVALID" }
        return uri
    }

    private fun secureUri(raw: String): URI {
        val uri = try { URI(raw) } catch (_: Exception) { throw IllegalArgumentException("UPDATE_SOURCE_URL_INVALID") }
        require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.rawUserInfo == null
            && uri.rawFragment == null && !uri.isOpaque && (uri.port == -1 || uri.port == 443)) {
            "UPDATE_SOURCE_URL_INVALID"
        }
        return uri
    }
}
