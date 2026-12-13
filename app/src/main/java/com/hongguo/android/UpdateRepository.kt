package com.hongguo.android

import com.hongguo.api.util.Json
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
import java.time.Instant
import java.time.format.DateTimeParseException
import javax.net.ssl.HttpsURLConnection

/** Anonymous GitHub release metadata checker targeting the configured repository directly. */
class UpdateRepository internal constructor(private val connectionFactory: (URI) -> HttpsURLConnection) {
    constructor() : this({ uri -> uri.toURL().openConnection() as HttpsURLConnection })

    suspend fun check(
        manifestUrl: String,
        expectedRepository: String,
    ): AppUpdate = checkManifest(manifestUrl, expectedRepository)

    suspend fun checkBeta(repository: String): AppUpdate? {
        val apiUrl = UpdateSources.betaReleaseListUrl(repository)
        val tag = executeIo { ensureNotCancelled ->
            // Releases API URLs are fixed endpoints and must not follow redirects.
            val json = fetch(
                URI(apiUrl), maxBytes = 512 * 1024,
                followRedirects = false, ensureNotCancelled = ensureNotCancelled,
            )
            newestBetaTag(json)
        } ?: return null
        val manifestUrl = "https://github.com/$repository/releases/download/$tag/update.json"
        return checkManifest(manifestUrl, repository, expectedTag = tag)
    }

    private suspend fun checkManifest(
        manifestUrl: String,
        expectedRepository: String,
        expectedTag: String? = null,
    ): AppUpdate {
        UpdateManifestCodec.validatedRepository(expectedRepository)
        val uri = try { UpdateSources.checkedReleaseUri(manifestUrl) }
        catch (_: IllegalArgumentException) { throw IOException("UPDATE_CHECK_URL_INVALID") }
        if (!uri.path.orEmpty().startsWith("/$expectedRepository/releases/", ignoreCase = true)) {
            throw IOException("UPDATE_CHECK_URL_INVALID")
        }
        return executeIo { ensureNotCancelled ->
            val json = fetch(uri, ensureNotCancelled = ensureNotCancelled)
            ensureNotCancelled()
            val update = UpdateManifestCodec.parse(json, expectedRepository)
            if (expectedTag != null && !URI(update.apkUrl).path.startsWith("/$expectedRepository/releases/download/$expectedTag/")) {
                throw IOException("UPDATE_BETA_APK_TAG_MISMATCH")
            }
            update
        }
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

    private fun newestBetaTag(json: String): String? {
        val releases = try {
            UpdateManifestCodec.validateDepth(json)
            Json.parse(json) as? List<*>
        } catch (_: RuntimeException) { null } ?: throw IOException("UPDATE_BETA_RELEASES_INVALID")
        return releases.asSequence().mapNotNull { item ->
            val release = item as? Map<*, *> ?: return@mapNotNull null
            if (release["draft"] != false || release["prerelease"] != true) return@mapNotNull null
            val tag = release["tag_name"] as? String ?: return@mapNotNull null
            if (!tag.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}"))) return@mapNotNull null
            val assets = release["assets"] as? List<*> ?: return@mapNotNull null
            if (assets.none { asset ->
                    val fields = asset as? Map<*, *>
                    fields?.get("name") == "update.json" && fields["state"] == "uploaded"
                }) return@mapNotNull null
            val publishedAt = release["published_at"] as? String ?: return@mapNotNull null
            val published = try { Instant.parse(publishedAt) }
            catch (_: DateTimeParseException) { return@mapNotNull null }
            published to tag
        }.maxByOrNull { it.first }?.second
    }

    private fun fetch(
        initialUri: URI,
        maxBytes: Int = UpdateManifestCodec.MAX_MANIFEST_BYTES,
        followRedirects: Boolean = true,
        ensureNotCancelled: () -> Unit,
    ): String {
        var uri = initialUri
        val budgetMillis = 12_000L
        val connectLimit = 5_000
        val readLimit = 7_000
        val deadline = System.nanoTime() + budgetMillis * 1_000_000L
        repeat(6) { redirects ->
            ensureNotCancelled()
            val connection = try { connectionFactory(uri) }
            catch (error: CancellationException) { throw error }
            catch (_: SocketTimeoutException) { ensureNotCancelled(); throw IOException("UPDATE_CHECK_TIMEOUT") }
            catch (_: InterruptedIOException) { throw InterruptedIOException("UPDATE_CHECK_CANCELLED") }
            catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("UPDATE_CHECK_CANCELLED")
            }
            catch (error: Exception) { ensureNotCancelled(); throw safeFailure(error) }
            try {
                connection.requestMethod = "GET"
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = remaining(deadline).coerceAtMost(connectLimit)
                connection.readTimeout = remaining(deadline).coerceAtMost(readLimit)
                val accept = if (followRedirects) "application/json, application/octet-stream" else "application/vnd.github+json"
                connection.setRequestProperty("Accept", accept)
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("Cache-Control", "no-cache")
                connection.setRequestProperty("User-Agent", "hongguo-android-updater")
                connection.connect()
                ensureNotCancelled()
                connection.readTimeout = remaining(deadline).coerceAtMost(readLimit)
                val status = connection.responseCode
                ensureNotCancelled()
                if (status in listOf(301, 302, 303, 307, 308)) {
                    if (!followRedirects) throw IOException("UPDATE_CHECK_REDIRECT_INVALID")
                    if (redirects == 5) throw IOException("UPDATE_CHECK_REDIRECT_LIMIT")
                    val location = connection.getHeaderField("Location") ?: throw IOException("UPDATE_CHECK_REDIRECT_INVALID")
                    uri = try { UpdateSources.resolveRedirect(uri, location) }
                    catch (_: Exception) { throw IOException("UPDATE_CHECK_URL_INVALID") }
                    return@repeat
                }
                if (status != HttpURLConnection.HTTP_OK) throw IOException("UPDATE_CHECK_HTTP_$status")
                val declared = connection.contentLengthLong
                if (declared > maxBytes) throw IOException("UPDATE_MANIFEST_TOO_LARGE")
                val output = ByteArrayOutputStream(4096)
                connection.inputStream.use { input ->
                    val buffer = ByteArray(4096)
                    while (true) {
                        ensureNotCancelled()
                        connection.readTimeout = remaining(deadline).coerceAtMost(readLimit)
                        val count = input.read(buffer)
                        ensureNotCancelled()
                        if (count < 0) break
                        if (output.size() > maxBytes - count) {
                            throw IOException("UPDATE_MANIFEST_TOO_LARGE")
                        }
                        output.write(buffer, 0, count)
                    }
                }
                if (output.size() == 0) throw IOException("UPDATE_MANIFEST_EMPTY")
                return try {
                    StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(output.toByteArray())).toString()
                } catch (_: Exception) { throw IOException("UPDATE_MANIFEST_ENCODING_INVALID") }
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
            } finally { connection.disconnect() }
        }
        throw IOException("UPDATE_CHECK_REDIRECT_LIMIT")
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
}
