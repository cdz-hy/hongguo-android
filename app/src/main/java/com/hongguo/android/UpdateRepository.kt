package com.hongguo.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import javax.net.ssl.HttpsURLConnection

/** Result of a single GitHub Releases check, supporting 304 Not Modified via ETag. */
data class ReleaseCheckOutcome(
    val catalog: ReleaseCatalog,
    val etag: String? = null,
    val fromCache: Boolean = false,
)

/**
 * Anonymous GitHub Releases checker targeting the configured repository directly.
 *
 * Uses `api.github.com` (with ETag `304`) and automatically fails over to public `github.com`
 * Web endpoints (`releases.atom` + `releases/expanded_assets/{tag}` + APK `HEAD`) whenever the
 * shared IP hits GitHub's 60 req/hr unauthenticated API rate limit or API transport fails.
 * Both paths require GitHub's native immutable asset SHA-256 digest and exact byte length.
 */
class UpdateRepository internal constructor(private val connectionFactory: (URI) -> HttpsURLConnection) {
    constructor() : this({ uri -> uri.toURL().openConnection() as HttpsURLConnection })

    suspend fun checkReleases(
        repository: String,
        cachedEtag: String? = null,
        cachedCatalog: ReleaseCatalog? = null,
    ): ReleaseCheckOutcome {
        val validRepo = try {
            GitHubReleaseCodec.validatedRepository(repository)
        } catch (_: IllegalArgumentException) {
            throw IOException("UPDATE_REPOSITORY_INVALID")
        }
        val cleanEtag = if (cachedCatalog != null) UpdateSources.sanitizeEtag(cachedEtag) else null
        val preferWeb = cleanEtag != null && cleanEtag.startsWith(WEB_ETAG_PREFIX)
        val webEtag = if (preferWeb) UpdateSources.sanitizeEtag(cleanEtag!!.removePrefix(WEB_ETAG_PREFIX)) else null
        val apiEtag = if (!preferWeb) cleanEtag else null

        return executeIo { ensureNotCancelled ->
            if (preferWeb) {
                try {
                    checkViaWeb(validRepo, webEtag, cachedCatalog, ensureNotCancelled)
                } catch (primary: IOException) {
                    ensureNotCancelled()
                    if (!isFallbackEligible(primary)) throw primary
                    try {
                        checkViaApi(validRepo, apiEtag = null, cachedCatalog = null, ensureNotCancelled = ensureNotCancelled)
                    } catch (fallback: IOException) {
                        ensureNotCancelled()
                        throw primary
                    }
                }
            } else {
                try {
                    checkViaApi(validRepo, apiEtag, cachedCatalog, ensureNotCancelled)
                } catch (primary: IOException) {
                    ensureNotCancelled()
                    if (!isFallbackEligible(primary)) throw primary
                    try {
                        checkViaWeb(validRepo, webEtag = null, cachedCatalog = null, ensureNotCancelled = ensureNotCancelled)
                    } catch (fallback: IOException) {
                        ensureNotCancelled()
                        throw primary
                    }
                }
            }
        }
    }

    private sealed interface FetchReply {
        data class NotModified(val etag: String?) : FetchReply
        data class Body(val text: String, val etag: String?) : FetchReply
    }

    private fun checkViaApi(
        repository: String,
        apiEtag: String?,
        cachedCatalog: ReleaseCatalog?,
        ensureNotCancelled: () -> Unit,
    ): ReleaseCheckOutcome {
        val apiUri = UpdateSources.releasesApiUri(repository)
        val deadline = System.nanoTime() + API_BUDGET_MILLIS * 1_000_000L
        return when (val reply = fetchText(
            uri = apiUri,
            accept = "application/vnd.github+json",
            apiHeaders = true,
            etag = apiEtag,
            deadline = deadline,
            ensureNotCancelled = ensureNotCancelled,
        )) {
            is FetchReply.NotModified -> {
                val cached = cachedCatalog ?: throw IOException("UPDATE_CHECK_HTTP_304")
                ReleaseCheckOutcome(catalog = cached, etag = reply.etag ?: apiEtag, fromCache = true)
            }
            is FetchReply.Body -> {
                ensureNotCancelled()
                val catalog = GitHubReleaseCodec.parse(reply.text, repository)
                ReleaseCheckOutcome(catalog = catalog, etag = reply.etag, fromCache = false)
            }
        }
    }

    private fun checkViaWeb(
        repository: String,
        webEtag: String?,
        cachedCatalog: ReleaseCatalog?,
        ensureNotCancelled: () -> Unit,
    ): ReleaseCheckOutcome {
        val atomUri = UpdateSources.releasesAtomUri(repository)
        val deadline = System.nanoTime() + WEB_BUDGET_MILLIS * 1_000_000L
        val reply = fetchText(
            uri = atomUri,
            accept = "application/atom+xml, application/xml;q=0.9, */*;q=0.1",
            apiHeaders = false,
            etag = webEtag,
            deadline = deadline,
            ensureNotCancelled = ensureNotCancelled,
        )
        if (reply is FetchReply.NotModified) {
            val cached = cachedCatalog ?: throw IOException("UPDATE_CHECK_HTTP_304")
            return ReleaseCheckOutcome(
                catalog = cached,
                etag = formatWebEtag(reply.etag ?: webEtag),
                fromCache = true,
            )
        }
        val body = (reply as FetchReply.Body).text
        ensureNotCancelled()
        val stubs = GitHubReleaseWebCodec.parseAtom(body, repository)
        val resolvedByTag = LinkedHashMap<String, AppUpdate?>()
        var stable: AppUpdate? = null
        var latest: AppUpdate? = null
        var inspected = 0

        for (stub in stubs) {
            if (latest != null && stable != null) break
            if (stub.isBeta && latest != null) continue
            if (inspected >= MAX_WEB_TAG_INSPECTIONS) break
            inspected++
            val resolved = resolvedByTag.getOrPut(stub.tagName) {
                resolveWebRelease(repository, stub, deadline, ensureNotCancelled)
            }
            if (resolved != null) {
                if (latest == null) latest = resolved
                if (!resolved.isBeta && stable == null) stable = resolved
            }
        }
        return ReleaseCheckOutcome(
            catalog = ReleaseCatalog(stable = stable, latestIncludingBeta = latest),
            etag = formatWebEtag(reply.etag),
            fromCache = false,
        )
    }

    private fun resolveWebRelease(
        repository: String,
        stub: AtomReleaseStub,
        deadline: Long,
        ensureNotCancelled: () -> Unit,
    ): AppUpdate? {
        val assetsUri = UpdateSources.expandedAssetsUri(repository, stub.tagName)
        val reply = fetchText(
            uri = assetsUri,
            accept = "text/html, */*;q=0.1",
            apiHeaders = false,
            etag = null,
            deadline = deadline,
            ensureNotCancelled = ensureNotCancelled,
        )
        if (reply !is FetchReply.Body) return null
        ensureNotCancelled()
        val asset = GitHubReleaseWebCodec.parseExpandedAssets(
            html = reply.text,
            expectedRepository = repository,
            tag = stub.tagName,
            versionName = stub.version.normalized,
        ) ?: return null
        val sizeBytes = resolveAssetSize(asset.url, deadline, ensureNotCancelled) ?: return null
        return AppUpdate(
            versionName = stub.version.normalized,
            apkUrl = asset.url,
            sha256 = asset.sha256,
            sizeBytes = sizeBytes,
            notes = stub.notes,
            publishedAt = stub.publishedAt,
            isBeta = stub.isBeta,
            tagName = stub.tagName,
        )
    }

    private fun resolveAssetSize(
        apkUrl: String,
        deadline: Long,
        ensureNotCancelled: () -> Unit,
    ): Long? {
        val headSize = probeAssetSize(apkUrl, method = "HEAD", deadline = deadline, ensureNotCancelled = ensureNotCancelled)
        if (headSize != null) return headSize
        return probeAssetSize(apkUrl, method = "GET", deadline = deadline, ensureNotCancelled = ensureNotCancelled)
    }

    private fun probeAssetSize(
        apkUrl: String,
        method: String,
        deadline: Long,
        ensureNotCancelled: () -> Unit,
    ): Long? {
        var current = UpdateSources.checkedReleaseApkUri(apkUrl)
        for (redirects in 0..MAX_ASSET_REDIRECTS) {
            ensureNotCancelled()
            val connection = openConnection(current, ensureNotCancelled)
            try {
                connection.requestMethod = method
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = remaining(deadline).coerceAtMost(CONNECT_LIMIT_MS)
                connection.readTimeout = remaining(deadline).coerceAtMost(READ_LIMIT_MS)
                connection.setRequestProperty("Accept", "application/octet-stream")
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("User-Agent", UpdateSources.USER_AGENT)
                if (method == "GET") {
                    connection.setRequestProperty("Range", "bytes=0-0")
                }
                connection.connect()
                ensureNotCancelled()
                val status = connection.responseCode
                ensureNotCancelled()
                if (status in REDIRECT_STATUSES) {
                    if (redirects == MAX_ASSET_REDIRECTS) throw IOException("UPDATE_CHECK_REDIRECT_INVALID")
                    val location = connection.getHeaderField("Location") ?: throw IOException("UPDATE_CHECK_REDIRECT_INVALID")
                    current = try {
                        UpdateSources.resolveRedirect(current, location)
                    } catch (_: IllegalArgumentException) {
                        throw IOException("UPDATE_CHECK_REDIRECT_INVALID")
                    }
                    continue
                }
                if (method == "HEAD") {
                    if (status == HttpURLConnection.HTTP_OK) {
                        val size = connection.contentLengthLong
                        if (size in 1L..GitHubReleaseCodec.MAX_APK_BYTES) return size
                        return null
                    }
                    if (status == HttpURLConnection.HTTP_BAD_METHOD || status == HttpURLConnection.HTTP_FORBIDDEN) {
                        return null
                    }
                    throw IOException("UPDATE_CHECK_HTTP_$status")
                } else {
                    if (status == HttpURLConnection.HTTP_PARTIAL) {
                        val range = connection.getHeaderField("Content-Range")?.trim().orEmpty()
                        val total = parseContentRangeTotal(range)
                        if (total != null && total in 1L..GitHubReleaseCodec.MAX_APK_BYTES) return total
                        return null
                    }
                    if (status == HttpURLConnection.HTTP_OK) {
                        val size = connection.contentLengthLong
                        if (size in 1L..GitHubReleaseCodec.MAX_APK_BYTES) return size
                        return null
                    }
                    throw IOException("UPDATE_CHECK_HTTP_$status")
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: SocketTimeoutException) {
                ensureNotCancelled()
                throw IOException("UPDATE_CHECK_TIMEOUT")
            } catch (_: InterruptedIOException) {
                throw InterruptedIOException("UPDATE_CHECK_CANCELLED")
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("UPDATE_CHECK_CANCELLED")
            } catch (error: IOException) {
                ensureNotCancelled()
                throw safeFailure(error)
            } finally {
                connection.disconnect()
            }
        }
        return null
    }

    private suspend fun <T> executeIo(load: (() -> Unit) -> T): T {
        val context = currentCoroutineContext()
        context.ensureActive()
        return runInterruptible(Dispatchers.IO) {
            val ensureNotCancelled = {
                context.ensureActive()
                cancelled()
            }
            ensureNotCancelled()
            try {
                load(ensureNotCancelled)
            } catch (error: CancellationException) {
                throw error
            } catch (_: InterruptedIOException) {
                // An interrupted read can clear the thread flag; surface cancellation consistently.
                context.ensureActive()
                throw InterruptedIOException("UPDATE_CHECK_CANCELLED")
            } catch (error: Exception) {
                ensureNotCancelled()
                throw safeFailure(error)
            }
        }
    }

    private fun openConnection(uri: URI, ensureNotCancelled: () -> Unit): HttpsURLConnection {
        ensureNotCancelled()
        return try {
            connectionFactory(uri)
        } catch (error: CancellationException) {
            throw error
        } catch (_: SocketTimeoutException) {
            ensureNotCancelled()
            throw IOException("UPDATE_CHECK_TIMEOUT")
        } catch (_: InterruptedIOException) {
            throw InterruptedIOException("UPDATE_CHECK_CANCELLED")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("UPDATE_CHECK_CANCELLED")
        } catch (error: Exception) {
            ensureNotCancelled()
            throw safeFailure(error)
        }
    }

    private fun fetchText(
        uri: URI,
        accept: String,
        apiHeaders: Boolean,
        etag: String?,
        deadline: Long,
        ensureNotCancelled: () -> Unit,
    ): FetchReply {
        val maxBytes = GitHubReleaseCodec.MAX_RELEASES_BYTES
        val connection = openConnection(uri, ensureNotCancelled)
        try {
            connection.requestMethod = "GET"
            // Fixed GitHub release metadata endpoints must never follow redirects.
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = remaining(deadline).coerceAtMost(CONNECT_LIMIT_MS)
            connection.readTimeout = remaining(deadline).coerceAtMost(READ_LIMIT_MS)
            connection.setRequestProperty("Accept", accept)
            if (apiHeaders) {
                connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            }
            connection.setRequestProperty("Accept-Encoding", "identity")
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.setRequestProperty("User-Agent", UpdateSources.USER_AGENT)
            if (etag != null) {
                connection.setRequestProperty("If-None-Match", etag)
            }
            connection.connect()
            ensureNotCancelled()
            connection.readTimeout = remaining(deadline).coerceAtMost(READ_LIMIT_MS)
            val status = connection.responseCode
            ensureNotCancelled()
            val responseEtag = UpdateSources.sanitizeEtag(connection.getHeaderField("ETag"))
            if (status == HttpURLConnection.HTTP_NOT_MODIFIED) {
                return FetchReply.NotModified(responseEtag)
            }
            if (status in REDIRECT_STATUSES) {
                throw IOException("UPDATE_CHECK_REDIRECT_INVALID")
            }
            if (status == 429 || (status == HttpURLConnection.HTTP_FORBIDDEN &&
                    connection.getHeaderField("X-RateLimit-Remaining")?.trim() == "0")
            ) {
                throw IOException("UPDATE_CHECK_RATE_LIMITED")
            }
            if (status != HttpURLConnection.HTTP_OK) {
                throw IOException("UPDATE_CHECK_HTTP_$status")
            }
            val declared = connection.contentLengthLong
            if (declared > maxBytes) throw IOException("UPDATE_RELEASES_TOO_LARGE")
            val output = ByteArrayOutputStream(8192)
            connection.inputStream.use { input ->
                val buffer = ByteArray(4096)
                while (true) {
                    ensureNotCancelled()
                    connection.readTimeout = remaining(deadline).coerceAtMost(READ_LIMIT_MS)
                    val count = input.read(buffer)
                    ensureNotCancelled()
                    if (count < 0) break
                    if (output.size() > maxBytes - count) {
                        throw IOException("UPDATE_RELEASES_TOO_LARGE")
                    }
                    output.write(buffer, 0, count)
                }
            }
            if (output.size() == 0) throw IOException("UPDATE_RELEASES_EMPTY")
            val text = try {
                StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(output.toByteArray()))
                    .toString()
            } catch (_: Exception) {
                throw IOException("UPDATE_RELEASES_ENCODING_INVALID")
            }
            return FetchReply.Body(text, responseEtag)
        } catch (error: CancellationException) {
            throw error
        } catch (_: SocketTimeoutException) {
            ensureNotCancelled()
            throw IOException("UPDATE_CHECK_TIMEOUT")
        } catch (_: InterruptedIOException) {
            throw InterruptedIOException("UPDATE_CHECK_CANCELLED")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("UPDATE_CHECK_CANCELLED")
        } catch (error: IOException) {
            ensureNotCancelled()
            throw safeFailure(error)
        } finally {
            connection.disconnect()
        }
    }

    private fun isFallbackEligible(error: IOException): Boolean {
        if (error is InterruptedIOException) return false
        val code = error.message.orEmpty()
        return code == "UPDATE_CHECK_RATE_LIMITED" ||
            code == "UPDATE_CHECK_TIMEOUT" ||
            code == "UPDATE_CHECK_NETWORK_FAILED" ||
            code.startsWith("UPDATE_CHECK_HTTP_")
    }

    private fun formatWebEtag(raw: String?): String? =
        UpdateSources.sanitizeEtag(raw)?.let { "$WEB_ETAG_PREFIX$it" }

    private fun parseContentRangeTotal(header: String): Long? {
        val slash = header.lastIndexOf('/')
        if (slash < 0 || slash == header.lastIndex) return null
        return header.substring(slash + 1).trim().toLongOrNull()
    }

    private fun safeFailure(error: Exception): IOException {
        val code = error.message.orEmpty()
        return IOException(if (code.matches(Regex("UPDATE_[A-Z0-9_]+"))) code else "UPDATE_CHECK_NETWORK_FAILED")
    }

    private fun cancelled() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("UPDATE_CHECK_CANCELLED")
    }

    private fun remaining(deadline: Long): Int {
        val millis = (deadline - System.nanoTime()) / 1_000_000L
        if (millis <= 0) throw IOException("UPDATE_CHECK_TIMEOUT")
        return millis.coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(1)
    }

    private companion object {
        const val API_BUDGET_MILLIS = 12_000L
        const val WEB_BUDGET_MILLIS = 15_000L
        const val CONNECT_LIMIT_MS = 5_000
        const val READ_LIMIT_MS = 7_000
        const val MAX_ASSET_REDIRECTS = 5
        const val MAX_WEB_TAG_INSPECTIONS = 4
        const val WEB_ETAG_PREFIX = "web:"
        val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
    }
}
