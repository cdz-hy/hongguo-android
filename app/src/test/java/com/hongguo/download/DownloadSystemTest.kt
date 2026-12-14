package com.hongguo.download

import com.hongguo.android.DramaCard
import com.hongguo.android.DramaDetail
import com.hongguo.android.Episode
import com.hongguo.android.readableFailure
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DownloadSystemTest {
    private fun card(id: String = "s1", title: String = "测试剧") = DramaCard(id, title, "", 3, "")

    private fun record(
        episodeId: String,
        status: DownloadTaskStatus,
        quality: String = "",
        actual: String = "",
        speed: Long = 0L,
    ) = EpisodeDownloadRecord(
        seriesId = "s1", episodeId = episodeId, episodeIndex = episodeId.removePrefix("e").toInt(),
        quality = quality, actualQualityLabel = actual, status = status, speedBytesPerSec = speed,
        fileName = "第01集.mp4", folderName = "测试剧", createdAt = 1L,
    )

    @Test
    fun codecRoundTripKeepsDramasAndEpisodes() {
        val detail = DramaDetail("s1", "测试剧", "cover", "简介", listOf(Episode("e1", 1, "第1集")))
        val snapshot = DownloadSnapshot(
            dramas = mapOf("s1" to CachedDramaInfo(card(), detail, "测试剧", 5L)),
            episodes = mapOf("s1:e1" to record("e1", DownloadTaskStatus.COMPLETED, "720p", "720p")),
        )
        val decoded = DownloadCodec.decodeChecked(DownloadCodec.encode(snapshot))
        assertEquals("测试剧", decoded.dramas["s1"]?.folderName)
        assertEquals(DownloadTaskStatus.COMPLETED, decoded.episodes["s1:e1"]?.status)
        assertEquals("720p", decoded.episodes["s1:e1"]?.quality)
    }

    @Test
    fun codecRejectsCorruptIndexInsteadOfSilentlyEmptying() {
        try {
            DownloadCodec.decodeChecked("{not json")
            fail("corrupt index must not decode")
        } catch (_: Exception) {
        }
        assertTrue(DownloadCodec.decodeChecked(null).episodes.isEmpty())
    }

    @Test
    fun startupRecoveryTurnsActiveTasksIntoQueuedOrPaused() {
        val snapshot = DownloadSnapshot(
            episodes = mapOf(
                "s1:e1" to record("e1", DownloadTaskStatus.DOWNLOADING, speed = 99L),
                "s1:e2" to record("e2", DownloadTaskStatus.COMPLETED),
            ),
        )
        val resumed = DownloadCodec.recoverInterruptedOnStartup(snapshot, autoResume = true)
        assertEquals(DownloadTaskStatus.QUEUED, resumed.episodes["s1:e1"]?.status)
        assertEquals(0L, resumed.episodes["s1:e1"]?.speedBytesPerSec)
        assertEquals(DownloadTaskStatus.COMPLETED, resumed.episodes["s1:e2"]?.status)
        val paused = DownloadCodec.recoverInterruptedOnStartup(snapshot, autoResume = false)
        assertEquals(DownloadTaskStatus.PAUSED, paused.episodes["s1:e1"]?.status)
        assertSame(snapshot.episodes["s1:e2"], paused.episodes["s1:e2"])
    }

    @Test
    fun folderNamesAreSafeAndCollisionFree() {
        assertEquals("a_b_c", sanitizeFolderName("a/b:c", "123456"))
        assertEquals("剧集_123456", sanitizeFolderName("  ...  ", "123456"))
        assertEquals("con_剧集", sanitizeFolderName("con", "1"))
        val other = CachedDramaInfo(card("other", "同名"), DramaDetail("other", "同名", "", "", emptyList()), "同名")
        val name = sanitizeFolderName("同名", "abcd9999", mapOf("other" to other))
        assertEquals("同名_9999", name)
        // Existing folder of the same series is always reused.
        assertEquals("同名", sanitizeFolderName("改名了", "other", mapOf("other" to other)))
    }

    @Test
    fun episodeFileNamesPadToDramaLength() {
        assertEquals("第01集.mp4", formatEpisodeFileName(1, 9))
        assertEquals("第001集.mp4", formatEpisodeFileName(1, 120))
        assertEquals("第120集.mp4", formatEpisodeFileName(120, 120))
    }

    @Test
    fun qualityMatchingDrivesReplacement() {
        val cached = record("e1", DownloadTaskStatus.COMPLETED, quality = "720p")
        assertTrue(matchesRequestedQuality(cached, ""))
        assertTrue(matchesRequestedQuality(cached, "720"))
        assertFalse(matchesRequestedQuality(cached, "1080p"))
        val autoThenActual = record("e1", DownloadTaskStatus.COMPLETED, quality = "", actual = "1080p")
        assertTrue(matchesRequestedQuality(autoThenActual, "1080p"))
    }

    @Test
    fun dragRangeSelectsAndUndoesWhenDraggingBack() {
        val ids = listOf("a", "b", "c", "d", "e")
        val selectable = setOf("a", "b", "d", "e") // "c" is already cached
        val base = setOf("a")
        val forward = DragSelectRangeMath.applyDragRange(base, ids, selectable, 1, 4, select = true)
        assertEquals(setOf("a", "b", "d", "e"), forward)
        val back = DragSelectRangeMath.applyDragRange(base, ids, selectable, 1, 2, select = true)
        assertEquals(setOf("a", "b"), back)
        val reverse = DragSelectRangeMath.applyDragRange(setOf("a", "b", "d"), ids, selectable, 3, 0, select = false)
        assertTrue(reverse.isEmpty())
    }

    @Test
    fun sizeEstimatePrefersMeasuredFilesOverTheTable() {
        val empty = buildSizeEstimateModel(emptyList())
        assertEquals(fallbackBytesPerEpisode("720p"), empty.bytesPerEpisode("s1", "720p"))

        val measured = buildSizeEstimateModel(
            listOf(
                record("e1", DownloadTaskStatus.COMPLETED, quality = "720p").copy(fileSizeBytes = 6L * 1024 * 1024),
                record("e2", DownloadTaskStatus.COMPLETED, quality = "720p").copy(fileSizeBytes = 8L * 1024 * 1024),
            ),
        )
        assertEquals(7L * 1024 * 1024, measured.bytesPerEpisode("s1", "720p"))
        // The same drama keeps its own average when the requested quality changes…
        assertEquals(7L * 1024 * 1024, measured.bytesPerEpisode("s1", "1080p"))
        // …and another drama of the same quality shares the quality average.
        assertEquals(7L * 1024 * 1024, measured.bytesPerEpisode("s2", "720p"))

        val chosen = listOf(Episode("e1", 1, ""), Episode("e2", 2, ""))
        assertEquals(2 * 7L * 1024 * 1024, estimateDownloadBytes(chosen, "s1", "720p", measured))
    }

    @Test
    fun probedProviderSizeFillsInBeforeAnyFileExists() {
        val probed = mapOf(sizeKey("s1", "1080p") to 5L * 1024 * 1024)
        val model = buildSizeEstimateModel(emptyList(), probed)
        assertEquals(5L * 1024 * 1024, model.bytesPerEpisode("s1", "1080p"))
        assertEquals(fallbackBytesPerEpisode("1080p"), model.bytesPerEpisode("s2", "1080p"))
    }

    @Test
    fun endpointRangeIsInclusiveAndOrderIndependent() {
        val ids = (1..6).map { "e$it" }
        val all = ids.toSet()
        assertEquals(setOf("e2", "e3", "e4"), DragSelectRangeMath.applyEndpointRange(emptySet(), ids, all, 1, 3))
        assertEquals(setOf("e2", "e3", "e4"), DragSelectRangeMath.applyEndpointRange(emptySet(), ids, all, 3, 1))
        assertEquals(emptySet<String>(), DragSelectRangeMath.applyEndpointRange(emptySet(), ids, all, 0, 99))
    }

    @Test
    fun pickNextBatchAdvancesFromStartSkipsUncachedAndWrapsWhenNeeded() {
        val ids = (1..8).map { "e$it" }
        val selectable = setOf("e1", "e2", "e4", "e5", "e7", "e8") // e3, e6 already cached

        // Starting from index 2 (e3) picks the next 3 selectable episodes: e4, e5, e7
        val first = DragSelectRangeMath.pickNextBatch(emptySet(), ids, selectable, startPos = 2, count = 3)
        assertEquals(setOf("e4", "e5", "e7"), first)

        // Calling again picks remaining selectable episodes, wrapping to e1 and e2
        val second = DragSelectRangeMath.pickNextBatch(first, ids, selectable, startPos = 2, count = 3)
        assertEquals(selectable, second)

        // Invalid start index falls back to start of list
        val fromStart = DragSelectRangeMath.pickNextBatch(emptySet(), ids, selectable, startPos = -1, count = 2)
        assertEquals(setOf("e1", "e2"), fromStart)
    }

    @Test
    fun readableFailureDistinguishesHttpAndIncompleteTransferErrors() {
        assertTrue(readableFailure(IOException("媒体下载失败（HTTP 403）"), "缓存").contains("过期或受限"))
        assertTrue(readableFailure(IOException("媒体下载失败（HTTP 404）"), "缓存").contains("404"))
        assertTrue(readableFailure(IOException("媒体下载失败（HTTP 502）"), "缓存").contains("繁忙"))
        assertTrue(readableFailure(IOException("媒体下载不完整，请重试"), "缓存").contains("传输中断"))
        assertTrue(readableFailure(IOException("媒体服务要求稍后重试"), "缓存").contains("限流"))
    }
}
