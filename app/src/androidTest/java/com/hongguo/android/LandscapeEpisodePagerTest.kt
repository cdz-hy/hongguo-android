package com.hongguo.android

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import java.nio.ByteBuffer
import java.nio.ByteOrder
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.lifecycle.ViewModelProvider
import androidx.media3.ui.PlayerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hongguo.api.util.Config
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LandscapeEpisodePagerTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun centerSwipeMovesTheCurrentVideoBeforeReleaseAndCancelReturnsToIt() {
        val fixtureId = System.nanoTime().toULong().toString()
        val episodes = (1..2).map { Episode("$fixtureId$it", it, "第 $it 集") }
        val card = DramaCard("$fixtureId", "横屏跟手测试", "", episodes.size, "")
        val detail = DramaDetail(card.id, card.title, "", "", episodes)
        val model = compose.runOnIdle { ViewModelProvider(compose.activity)[HongguoViewModel::class.java] }
        val previous = model.state.value
        val originalOrientation = compose.activity.requestedOrientation
        val cache = File(requireNotNull(Config.str("runtime.data_dir", null)), "stream-cache").apply { mkdirs() }
        val quality = previous.playbackQuality.ifEmpty { "best" }
        val cacheKey = if (quality == "best") "best.resolution" else "$quality.exact"
        val sources = episodes.map { File(cache, "${it.id}_$cacheKey.play.mp4") }

        try {
            writeDownloadFixtureMp4(sources.first())
            sources.first().copyTo(sources.last())
            compose.runOnIdle {
                model.setAutoPlayNext(false)
                model.setLandscapeMiddleGesture(LandscapeVerticalGesture.SWITCH_EPISODE)
                model.playFromPreview(card, episodes.first(), 0, preloadedDetail = detail)
            }
            awaitFrame(model, 0)
            val portraitView = compose.runOnIdle { playerViews(compose.activity.window.decorView).single() }
            compose.runOnIdle { compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
            compose.waitForIdle()
            compose.runOnIdle {
                assertSame("Rotation must keep the player view and its Surface",
                    portraitView, playerViews(compose.activity.window.decorView).single())
            }

            val initialRequest = model.state.value.video?.requestId
            val originY = compose.runOnIdle {
                val current = playerViews(compose.activity.window.decorView).single()
                current.player?.pause()
                screenY(current)
            }
            val surface = compose.onNodeWithTag("player_toggle")
            surface.performTouchInput {
                down(Offset(width * .5f, height * .68f))
                moveTo(Offset(width * .5f, height * .54f))
                moveTo(Offset(width * .5f, height * .43f))
            }
            compose.waitUntil(5_000) {
                compose.runOnIdle {
                    playerViews(compose.activity.window.decorView).singleOrNull()?.let { screenY(it) < originY - 16 } == true
                }
            }
            assertEquals("A drag must not select a different episode before release", 0, model.state.value.episodePosition)
            assertEquals(initialRequest, model.state.value.video?.requestId)

            surface.performTouchInput { cancel() }
            compose.waitUntil(5_000) {
                compose.runOnIdle {
                    playerViews(compose.activity.window.decorView).singleOrNull()?.let { abs(screenY(it) - originY) <= 2 } == true
                }
            }
            assertEquals(initialRequest, model.state.value.video?.requestId)
            compose.runOnIdle {
                assertTrue("The current episode must remain paused after a canceled swipe",
                    playerViews(compose.activity.window.decorView).single().player?.playWhenReady == false)
            }

            surface.performTouchInput {
                swipe(Offset(width * .5f, height * .75f), Offset(width * .5f, height * .24f), durationMillis = 420)
            }
            awaitFrame(model, 1)
            compose.runOnIdle { assertEquals(1, playerViews(compose.activity.window.decorView).size) }
        } finally {
            compose.runOnIdle {
                model.closePlayer()
                model.setAutoPlayNext(previous.autoPlayNext)
                model.setLandscapeMiddleGesture(previous.playerGestures.middleVertical)
                compose.activity.requestedOrientation = originalOrientation
            }
            sources.forEach(File::delete)
        }
    }

    private fun awaitFrame(model: HongguoViewModel, position: Int) {
        compose.waitUntil(15_000) {
            model.state.value.let { it.episodePosition == position && (it.firstFrameRendered || it.playbackError != null) }
        }
        assertNull(model.state.value.playbackError)
        assertTrue(model.state.value.firstFrameRendered)
    }

    private fun screenY(view: View): Int = IntArray(2).let { coordinates ->
        view.getLocationOnScreen(coordinates)
        coordinates[1]
    }

    private fun playerViews(view: View): List<PlayerView> = when (view) {
        is PlayerView -> listOf(view).filter { it.player != null }
        is ViewGroup -> (0 until view.childCount).flatMap { playerViews(view.getChildAt(it)) }
        else -> emptyList()
    }
}

private data class LandscapeEncodedSample(val bytes: ByteArray, val timeUs: Long, val flags: Int)
private data class LandscapeEncodedTrack(val format: MediaFormat, val samples: List<LandscapeEncodedSample>)

internal fun writeDownloadFixtureMp4(
    file: File, rotation: Int = 0, videoFrames: Int = 12, width: Int = 128, height: Int = 96,
    toneHz: Int = 0,
) {
    val video = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
        setInteger(MediaFormat.KEY_FRAME_RATE, 10)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
    }
    val videoTrack = encodeLandscapeFixture(video, frames = videoFrames, inputSize = width * height * 3 / 2, intervalUs = 100_000) { codec, index ->
        val image = requireNotNull(codec.getInputImage(index))
        image.planes.forEachIndexed { planeIndex, plane ->
            val planeWidth = if (planeIndex == 0) width else width / 2
            val planeHeight = if (planeIndex == 0) height else height / 2
            for (row in 0 until planeHeight) for (column in 0 until planeWidth) {
                val shade = if (planeIndex == 0) 48 + row else 128
                plane.buffer.put(row * plane.rowStride + column * plane.pixelStride, shade.toByte())
            }
        }
    }
    val audio = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 32_000, 1).apply {
        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
    }
    val pcm = ByteBuffer.allocate(1_024 * 2).order(ByteOrder.LITTLE_ENDIAN)
    if (toneHz > 0) repeat(1_024) { sample ->
        pcm.putShort((3_000 * kotlin.math.sin(2 * Math.PI * sample * toneHz / 32_000)).toInt().toShort())
    }
    val audioTrack = encodeLandscapeFixture(audio, frames = videoFrames * 3, inputSize = pcm.capacity(), intervalUs = 32_000) { codec, index ->
        requireNotNull(codec.getInputBuffer(index)).put(pcm.array())
    }

    val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    try {
        if (rotation != 0) muxer.setOrientationHint(rotation)
        val tracks = listOf(videoTrack, audioTrack)
        val outputIndices = tracks.map { muxer.addTrack(it.format) }
        muxer.start()
        val info = MediaCodec.BufferInfo()
        val samples = tracks.flatMapIndexed { index, track -> track.samples.map { outputIndices[index] to it } }
        for ((index, sample) in samples.sortedBy { it.second.timeUs }) {
            info.set(0, sample.bytes.size, sample.timeUs, sample.flags)
            muxer.writeSampleData(index, ByteBuffer.wrap(sample.bytes), info)
        }
        muxer.stop()
    } finally {
        muxer.release()
    }
}

private fun encodeLandscapeFixture(
    format: MediaFormat,
    frames: Int,
    inputSize: Int,
    intervalUs: Long,
    writeInput: (MediaCodec, Int) -> Unit,
): LandscapeEncodedTrack {
    val codec = MediaCodec.createEncoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
    try {
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val info = MediaCodec.BufferInfo()
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        var outputFormat: MediaFormat? = null
        val samples = mutableListOf<LandscapeEncodedSample>()
        var input = 0
        var ended = false
        while (!ended) {
            check(SystemClock.elapsedRealtime() < deadline) { "Fixture encoder timed out" }
            if (input <= frames) {
                val index = codec.dequeueInputBuffer(10_000L)
                if (index >= 0) {
                    val last = input == frames
                    if (!last) writeInput(codec, index)
                    codec.queueInputBuffer(
                        index,
                        0,
                        if (last) 0 else inputSize,
                        input * intervalUs,
                        if (last) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0,
                    )
                    input++
                }
            }
            when (val index = codec.dequeueOutputBuffer(info, 10_000L)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> outputFormat = codec.outputFormat
                else -> if (index >= 0) {
                    val bytes = ByteArray(info.size)
                    if (bytes.isNotEmpty() && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val buffer = requireNotNull(codec.getOutputBuffer(index))
                        buffer.position(info.offset)
                        buffer.get(bytes)
                        samples += LandscapeEncodedSample(
                            bytes,
                            info.presentationTimeUs,
                            info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME,
                        )
                    }
                    ended = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(index, false)
                }
            }
        }
        return LandscapeEncodedTrack(requireNotNull(outputFormat), samples)
    } finally {
        codec.release()
    }
}
