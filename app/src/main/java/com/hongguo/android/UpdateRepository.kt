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

/** Result of a single GitHub Releases API check, supporting 304 Not Modified via ETag. */
data class ReleaseCheckOutcome(
    val catalog: ReleaseCatalog,
    val etag: String? = null,
    val fromCache: Boolean = false,
)

/**
 * Anonymous GitHub Releases API checker targeting the configured repository directly.
 * Uses conditional ETag requests (`If-None-Match`) so unchanged checks return 304 without
 * consuming GitHub's anonymous API rate limit.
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
        val apiUri = UpdateSources.releasesApiUri(validRepo)
        val usableEtag = if (cachedCatalog != null) UpdateSources.sanitizeEtag(cachedEtag) else null
        return executeIo { ensureNotCancelled ->
            when (val reply = fetchReleases(apiUri, usableEtag, ensureNotCancelled)) {
                is FetchReply.NotModified -> {
                    val cached = cachedCatalog ?: throw IOException("UPDATE_CHECK_HTTP_304")
                    ReleaseCheckOutcome(catalog = cached, etag = reply.etag ?: usableEtag, fromCache = true)
                }
                is FetchReply.Body -> {
                    ensureNotCancelled()
                    val catalog = GitHubReleaseCodec.parse(reply.text, validRepo)
                    ReleaseCheckOutcome(catalog = catalog, etag = reply.etag, fromCache = false)
                }
            }
        }
    }

    private sealed interface FetchReply {
        data class NotModified(val etag: String?) : FetchReply
        data class Body(val text: String, val etag: String?) : FetchReply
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

    private fun fetchReleases(
        uri: URI,
        etag: String?,
        ensureNotCancelled: () -> Unit,
    ): FetchReply {
        val maxBytes = GitHubReleaseCodec.MAX_RELEASES_BYTES
        val budgetMillis = 12_000L
        val connectLimit = 5_000
        val readLimit = 7_000
        val deadline = System.nanoTime() + budgetMillis * 1_000_000L
        ensureNotCancelled()
        val connection = try {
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
        try {
            connection.requestMethod = "GET"
            // Fixed GitHub REST API endpoint must never follow redirects.
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = remaining(deadline).coerceAtMost(connectLimit)
            connection.readTimeout = remaining(deadline).coerceAtMost(readLimit)
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            connection.setRequestProperty("Accept-Encoding", "identity")
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.setRequestProperty("User-Agent", UpdateSources.USER_AGENT)
            if (etag != null) {
                connection.setRequestProperty("If-None-Match", etag)
            }
            connection.connect()
            ensureNotCancelled()
            connection.readTimeout = remaining(deadline).coerceAtMost(readLimit)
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
                    connection.readTimeout = remaining(deadline).coerceAtMost(readLimit)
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
        val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
    }
}
