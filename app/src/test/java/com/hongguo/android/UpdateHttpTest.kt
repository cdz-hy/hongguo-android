package com.hongguo.android

import com.hongguo.api.util.Json
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.URI
import java.security.cert.Certificate
import java.util.concurrent.CountDownLatch
import javax.net.ssl.HttpsURLConnection

/** Real repository policy against an injected HTTPS transport, without network or APK downloads. */
class UpdateHttpTest {
    private val repository = "sample-owner/hongguo-android"
    private val releaseListUrl = "https://api.github.com/repos/$repository/releases?per_page=10"
    private val digest = "sha256:${"a".repeat(64)}"

    private fun releasePayload(vararg entries: Map<String, Any?>): ByteArray =
        Json.stringify(entries.toList()).toByteArray(Charsets.UTF_8)

    private fun releaseEntry(
        tag: String,
        prerelease: Boolean = false,
        draft: Boolean = false,
        body: String = "更新说明",
        assetName: String = "hongguo-lite-${tag.removePrefix("v")}.apk",
    ): Map<String, Any?> = mapOf(
        "tag_name" to tag,
        "published_at" to "2026-12-14T02:00:00Z",
        "prerelease" to prerelease,
        "draft" to draft,
        "body" to body,
        "assets" to listOf(
            mapOf(
                "name" to assetName,
                "state" to "uploaded",
                "size" to 12_345,
                "browser_download_url" to "https://github.com/$repository/releases/download/$tag/$assetName",
                "digest" to digest,
            ),
        ),
    )

    private class FakeHttps(
        url: String,
        private val status: Int,
        private val bytes: ByteArray = byteArrayOf(),
        private val headers: Map<String, String> = emptyMap(),
        private val declaredLength: Long = bytes.size.toLong(),
        private val responseAction: (() -> Int)? = null,
    ) : HttpsURLConnection(URI(url).toURL()) {
        var closed = false
        override fun connect() = Unit
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getResponseCode() = responseAction?.invoke() ?: status
        override fun getHeaderField(name: String?): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        override fun getContentLengthLong() = declaredLength
        override fun getInputStream() = ByteArrayInputStream(bytes)
        override fun getCipherSuite() = "TLS_FAKE_FOR_TEST"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }

    @Test fun fetchesStableAndBetaInSingleAnonymousRequestAndCapturesEtag() = runBlocking {
        val body = releasePayload(
            releaseEntry("v0.10.2-beta.1", prerelease = true, body = "Beta 说明"),
            releaseEntry("v0.10.1", prerelease = false, body = "正式版说明"),
        )
        val connection = FakeHttps(releaseListUrl, 200, body, headers = mapOf("ETag" to "W/\"rel-1\""))
        val seen = mutableListOf<String>()
        val outcome = UpdateRepository { uri ->
            seen += uri.toString()
            connection
        }.checkReleases(repository)

        assertEquals(listOf(releaseListUrl), seen)
        assertFalse(outcome.fromCache)
        assertEquals("W/\"rel-1\"", outcome.etag)
        assertEquals("0.10.1", outcome.catalog.stable?.versionName)
        assertEquals("0.10.2-beta.1", outcome.catalog.latestIncludingBeta?.versionName)
        assertTrue(connection.closed)
        assertNull(connection.getRequestProperty("Authorization"))
        assertNull(connection.getRequestProperty("Cookie"))
        assertNull(connection.getRequestProperty("If-None-Match"))
        assertEquals(UpdateSources.USER_AGENT, connection.getRequestProperty("User-Agent"))
        assertFalse(connection.instanceFollowRedirects)
    }

    @Test fun sendsIfNoneMatchAndReusesCachedCatalogOn304NotModified() = runBlocking {
        val cached = GitHubReleaseCodec.parse(
            releasePayload(releaseEntry("v0.10.1")).toString(Charsets.UTF_8),
            repository,
        )
        val connection = FakeHttps(releaseListUrl, 304, headers = mapOf("ETag" to "W/\"rel-1\""))
        val outcome = UpdateRepository { connection }.checkReleases(
            repository = repository,
            cachedEtag = "W/\"rel-1\"",
            cachedCatalog = cached,
        )
        assertTrue(outcome.fromCache)
        assertEquals(cached, outcome.catalog)
        assertEquals("W/\"rel-1\"", outcome.etag)
        assertEquals("W/\"rel-1\"", connection.getRequestProperty("If-None-Match"))
        assertTrue(connection.closed)
    }

    @Test fun surfacesDedicatedRateLimitedErrorOn403ZeroRemainingOr429() = runBlocking {
        val rateLimited403 = FakeHttps(releaseListUrl, 403, headers = mapOf("X-RateLimit-Remaining" to "0"))
        try {
            UpdateRepository { rateLimited403 }.checkReleases(repository)
            fail("Rate-limited 403 must fail")
        } catch (error: IOException) {
            assertStableUpdateError(error, "UPDATE_CHECK_RATE_LIMITED")
        }
        assertTrue(rateLimited403.closed)

        val rateLimited429 = FakeHttps(releaseListUrl, 429)
        try {
            UpdateRepository { rateLimited429 }.checkReleases(repository)
            fail("HTTP 429 must fail")
        } catch (error: IOException) {
            assertStableUpdateError(error, "UPDATE_CHECK_RATE_LIMITED")
        }
        assertTrue(rateLimited429.closed)
    }

    @Test fun rejectsRedirectsOnFixedReleasesApiEndpoint() = runBlocking {
        val connection = FakeHttps(releaseListUrl, 302, headers = mapOf("Location" to "https://github.com/"))
        try {
            UpdateRepository { connection }.checkReleases(repository)
            fail("Redirect on API endpoint must fail")
        } catch (error: IOException) {
            assertStableUpdateError(error, "UPDATE_CHECK_REDIRECT_INVALID")
        }
        assertTrue(connection.closed)
    }

    @Test fun boundsActualChunkedBodyAndRejectsInvalidUtf8() = runBlocking {
        val oversized = ByteArray(GitHubReleaseCodec.MAX_RELEASES_BYTES + 1) { ' '.code.toByte() }
        val connBig = FakeHttps(releaseListUrl, 200, oversized, declaredLength = -1)
        try {
            UpdateRepository { connBig }.checkReleases(repository)
            fail("Oversized response must fail")
        } catch (error: IOException) {
            assertStableUpdateError(error, "UPDATE_RELEASES_TOO_LARGE")
        }
        assertTrue(connBig.closed)

        val badUtf8 = FakeHttps(releaseListUrl, 200, byteArrayOf(0xC3.toByte(), 0x28))
        try {
            UpdateRepository { badUtf8 }.checkReleases(repository)
            fail("Invalid UTF-8 must fail")
        } catch (error: IOException) {
            assertStableUpdateError(error, "UPDATE_RELEASES_ENCODING_INVALID")
        }
        assertTrue(badUtf8.closed)
    }

    @Test fun httpTimeoutAndInvalidRepositoryFailSafely() = runBlocking {
        var calls = 0
        try {
            UpdateRepository { calls++; FakeHttps(releaseListUrl, 200) }.checkReleases("../evil/repo")
            fail("Invalid repo must fail before HTTP")
        } catch (error: IOException) {
            assertStableUpdateError(error, "UPDATE_REPOSITORY_INVALID")
        }
        assertEquals(0, calls)

        val timeoutConn = FakeHttps(releaseListUrl, 200, responseAction = { throw SocketTimeoutException("synthetic timeout") })
        try {
            UpdateRepository { timeoutConn }.checkReleases(repository)
            fail("Timeout must fail")
        } catch (error: IOException) {
            assertStableUpdateError(error, "UPDATE_CHECK_TIMEOUT")
        }
        assertTrue(timeoutConn.closed)
    }

    @Test fun coroutineCancellationWithClearedThreadFlagStopsCleanly() = runBlocking {
        withTimeout(5_000) {
            val entered = CompletableDeferred<Unit>()
            var calls = 0
            val connection = FakeHttps(releaseListUrl, 200, responseAction = {
                entered.complete(Unit)
                try {
                    CountDownLatch(1).await()
                    200
                } catch (_: InterruptedException) {
                    throw InterruptedIOException("synthetic cancelled read")
                }
            })
            val job = launch {
                UpdateRepository { calls++; connection }.checkReleases(repository)
            }
            try { withTimeout(3_000) { entered.await() } }
            finally { job.cancelAndJoin() }
            assertTrue(job.isCancelled)
            assertEquals(1, calls)
            assertTrue(connection.closed)
        }
    }
}
