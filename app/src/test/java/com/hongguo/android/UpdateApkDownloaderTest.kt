package com.hongguo.android

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

class UpdateApkDownloaderTest {
    @get:Rule val folder = TemporaryFolder()

    private val apkUrl = "https://github.com/cdz-hy/hongguo-android/releases/download/v0.10.0/app.apk"
    private val apk = ByteArray(1024) { (it % 251).toByte() }.apply {
        byteArrayOf(0x50, 0x4b, 0x03, 0x04).copyInto(this)
    }
    private val size = apk.size.toLong()
    private val digest = UpdateArtifactChecks.hex(MessageDigest.getInstance("SHA-256").digest(apk))
    private val prefix = apk.copyOfRange(0, 256)
    private val tail = apk.copyOfRange(prefix.size, apk.size)
    private val range = "bytes=${prefix.size}-"
    private val contentRange = "bytes ${prefix.size}-${apk.lastIndex}/${apk.size}"

    @Test fun laterDownloadResumesPrefixAlreadyOnDisk() {
        val file = folder.newFile().apply { writeBytes(prefix) }
        val transport = Transport(partial())

        transport.download(file)

        assertEquals(listOf(range), transport.ranges)
        assertArrayEquals(apk, file.readBytes())
    }

    @Test fun retriesTruncatedBodyAndForwardsRangeAfterRedirect() {
        val file = folder.newFile()
        val progress = mutableListOf<Long>()
        val transport = Transport(
            Response(200, prefix, length = size),
            Response(302, headers = mapOf("Location" to "https://release-assets.githubusercontent.com/assets/app.apk")),
            partial(),
        )

        transport.downloader.download(
            apkUrl,
            file,
            size,
            digest,
            onProgress = { done, _ -> progress += done },
        )

        assertEquals(listOf("github.com", "github.com", "release-assets.githubusercontent.com"), transport.hosts)
        assertEquals(listOf(null, range, range), transport.ranges)
        assertTrue(progress.contains(prefix.size.toLong()))
        assertEquals(progress.sorted(), progress)
        assertTrue(transport.calls.all { it.closed })
        assertArrayEquals(apk, file.readBytes())
    }

    @Test fun fullResponseToRangeRequestReplacesPrefix() {
        val file = folder.newFile().apply { writeBytes(prefix) }
        val transport = Transport(Response(200, apk))

        transport.download(file)

        assertEquals(listOf(range), transport.ranges)
        assertArrayEquals(apk, file.readBytes())
    }

    @Test fun rejectedRangeRetriesWithFullRequest() {
        val file = folder.newFile().apply { writeBytes(prefix) }
        val transport = Transport(Response(416), Response(200, apk))

        transport.download(file)

        assertEquals(listOf(range, null), transport.ranges)
        assertArrayEquals(apk, file.readBytes())
    }

    @Test fun invalidPartialResponseDoesNotDamagePrefixWhenFullRetryFails() {
        val invalidResponses = listOf(
            partial("bytes 0-${apk.lastIndex}/${apk.size}"),
            partial("bytes ${prefix.size}-${apk.lastIndex}/${apk.size + 1}"),
            partial(length = tail.size.toLong() - 1),
        )
        for (response in invalidResponses) {
            val file = folder.newFile().apply { writeBytes(prefix) }
            val transport = Transport(response, Response(503))

            expectIOException { transport.download(file) }

            assertEquals(listOf(range, null), transport.ranges)
            assertArrayEquals(prefix, file.readBytes())
        }
    }

    @Test fun incorrectResumedHashRestartsCleanly() {
        val corruptPrefix = prefix.copyOf().apply { this[12] = (this[12].toInt() xor 1).toByte() }
        val file = folder.newFile().apply { writeBytes(corruptPrefix) }
        val transport = Transport(partial(), Response(200, apk))

        transport.download(file)

        assertEquals(listOf(range, null), transport.ranges)
        assertArrayEquals(apk, file.readBytes())
    }

    @Test fun incorrectFullHashDoesNotKeepAReusablePartial() {
        val incorrectApk = apk.copyOf().apply { this[12] = (this[12].toInt() xor 1).toByte() }
        val file = folder.newFile()
        val transport = Transport(Response(200, incorrectApk))

        expectIOException { transport.download(file) }

        assertFalse(file.exists() && file.length() > 0)
    }

    @Test fun cancellationKeepsWrittenBytesAndStopsImmediately() {
        val file = folder.newFile()
        val transport = Transport(Response(200, prefix, length = size))

        val exception = runCatching {
            transport.downloader.download(
                apkUrl,
                file,
                size,
                digest,
                checkCancelled = {
                    if (file.length() >= prefix.size) throw CancellationException("test canceled")
                },
            )
        }.exceptionOrNull()

        assertTrue("expected cancellation, got $exception", exception is CancellationException)
        assertEquals(listOf("github.com"), transport.hosts)
        assertArrayEquals(prefix, file.readBytes())
    }

    @Test fun completePartialIsVerifiedWithoutNetwork() {
        val file = folder.newFile().apply { writeBytes(apk) }
        val transport = Transport()

        transport.download(file)

        assertTrue(transport.calls.isEmpty())
        assertArrayEquals(apk, file.readBytes())
    }

    private fun partial(value: String = contentRange, length: Long = tail.size.toLong()) =
        Response(206, tail, length, mapOf("Content-Range" to value))

    private fun expectIOException(block: () -> Unit) {
        val exception = runCatching(block).exceptionOrNull()
        assertTrue("expected IOException, got $exception", exception is IOException)
    }

    private inner class Transport(vararg responses: Response) {
        val calls = mutableListOf<TestConnection>()
        val downloader = UpdateApkDownloader { uri ->
            check(calls.size < responses.size) { "unexpected download request" }
            TestConnection(uri, responses[calls.size]).also { calls += it }
        }
        val hosts: List<String> get() = calls.map { it.url.host }
        val ranges: List<String?> get() = calls.map { it.getRequestProperty("Range") }

        fun download(file: File) {
            downloader.download(apkUrl, file, size, digest)
        }
    }

    private data class Response(
        val code: Int,
        val body: ByteArray = byteArrayOf(),
        val length: Long = body.size.toLong(),
        val headers: Map<String, String> = emptyMap(),
    )

    private class TestConnection(uri: URI, private val response: Response) : HttpURLConnection(uri.toURL()) {
        var closed = false
            private set

        override fun connect() = Unit
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getResponseCode() = response.code
        override fun getContentLengthLong() = response.length
        override fun getInputStream() = ByteArrayInputStream(response.body)
        override fun getHeaderField(name: String?) =
            response.headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }
}
