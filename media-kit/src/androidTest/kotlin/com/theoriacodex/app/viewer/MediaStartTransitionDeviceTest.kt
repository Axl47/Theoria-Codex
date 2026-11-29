package com.theoriacodex.app.viewer

import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingEvent
import com.theoriacodex.app.diagnostics.MediaTimings
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaStartTransitionDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val pool get() = deviceTestInfrastructure.viewerVideoPlayerPool
    private val main = Handler(Looper.getMainLooper())

    @Test
    fun aQueuedEpisodeClaimedBySeekIsTimedAsItsOwnStartWithAllItsPreloadedBytes_adr_0227() {
        StreamFixtureServer(streamFixtureRoutes(instrumentation.context.assets)).use { server ->
            val (previous, queued) = playIntoQueued(server, token = 40) { first, next, ended ->
                if (ended) {
                    pool.recycle(first)
                    pool.acquire(next, loop = false).also { it.player.play() }
                } else {
                    null
                }
            }
            assertNull(previous.path)
            assertEquals(MediaStartPath.QUEUED, queued.path)
        }
    }

    @Test
    fun anItemThePlayerRollsOnToIsTimedAsItsOwnStartEvenWhenItsFrameShowsBeforeTheTransition_adr_0227() {
        StreamFixtureServer(streamFixtureRoutes(instrumentation.context.assets)).use { server ->
            val (_, queued) = playIntoQueued(server, token = 50, rollOn = true) { first, _, _ -> first }
            assertEquals(MediaStartPath.QUEUED, queued.path)
        }
    }

    private fun playIntoQueued(
        server: StreamFixtureServer,
        token: Int,
        rollOn: Boolean = false,
        handOff: (VideoPlayerLease, VideoPlaybackRequest, ended: Boolean) -> VideoPlayerLease?,
    ): Pair<MediaTimingEvent, MediaTimingEvent> {
        val next = server.episode(token + 1)
        val order = CopyOnWriteArrayList<String>()
        val surface = ImageReader.newInstance(SURFACE_WIDTH, SURFACE_HEIGHT, ImageFormat.PRIVATE, SURFACE_IMAGES)
        surface.setOnImageAvailableListener({ reader -> reader.acquireLatestImage()?.close() }, main)
        val first = onMain { pool.acquire(server.episode(token), loop = false) }
        var playing: VideoPlayerLease? = null
        val watcher = object : AnalyticsListener {
            override fun onMediaItemTransition(eventTime: EventTime, mediaItem: MediaItem?, reason: Int) {
                order += "transition reason=$reason pass=${eventTime.pass()} at=${eventTime.realtimeMs}"
            }

            override fun onRenderedFirstFrame(eventTime: EventTime, output: Any, renderTimeMs: Long) {
                order += "firstFrame pass=${eventTime.pass()} at=${eventTime.realtimeMs}"
            }

            override fun onPlayWhenReadyChanged(eventTime: EventTime, playWhenReady: Boolean, reason: Int) {
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) main.post { playing = handOff(first, next, true) }
            }
        }
        onMain {
            first.player.setVideoSurface(surface.surface)
            first.player.addAnalyticsListener(watcher)
            pool.queueNext(first, next)
            if (rollOn) first.player.pauseAtEndOfMediaItems = false
            first.player.play()
            playing = handOff(first, next, false)
        }
        awaitOnMain(timeoutMs = 30_000L, describe = { "order=$order" }) {
            val lease = playing
            first.player.playerError != null ||
                (lease != null && lease.player.currentMediaItemIndex == (if (rollOn) 1 else 0) && order.count { it.startsWith("firstFrame") } >= 2 &&
                    order.any { it.startsWith("transition") && !it.contains("reason=3") })
        }
        skipIfTheEmulatorDecoderFailed(first.player)
        val events = onMain {
            val lease = checkNotNull(playing)
            first.player.removeAnalyticsListener(watcher)
            lease.player.stop()
            lease.player.clearVideoSurface(surface.surface)
            MediaTimings.log.snapshot().map { it.event }.filter { it.surface == MediaSurface.VIEWER }.takeLast(2)
                .also { pool.recycle(lease) }
        }
        surface.close()
        Log.i(DEVICE_LOG_TAG, "rollOn=$rollOn order=$order")
        events.forEach { Log.i(DEVICE_LOG_TAG, "rollOn=$rollOn record=$it") }
        val (previous, queued) = events
        val firstFrameMs = checkNotNull(queued.firstFrameMs) { "$queued after $order" }
        assertTrue("$queued", firstFrameMs >= 0L)
        assertTrue("$previous", (previous.bytesLoaded ?: 0L) > 0L)
        assertEquals("$previous then $queued", previous.bytesLoaded, queued.bytesLoaded)
        return previous to queued
    }

    private fun EventTime.pass() = mediaPeriodId?.windowSequenceNumber

    private fun StreamFixtureServer.episode(token: Int) =
        VideoPlaybackRequest("$base/episode?token=$token", STREAM_FIXTURE_HEADERS, mime = "application/vnd.apple.mpegurl", cache = false)

    private fun skipIfTheEmulatorDecoderFailed(player: Player) = onMain {
        assumeTheEmulatorDecoderWorks((player.playerError?.cause as? MediaCodecDecoderException)?.codecInfo?.name)
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return requireNotNull(result).getOrThrow()
    }

    private fun awaitOnMain(timeoutMs: Long = 15_000L, describe: () -> String = { "" }, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!onMain(condition)) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for the player: ${describe()}" }
            Thread.sleep(20L)
        }
    }

    private companion object {
        const val DEVICE_LOG_TAG = "MediaStartTransition"
        const val SURFACE_WIDTH = 320
        const val SURFACE_HEIGHT = 180
        const val SURFACE_IMAGES = 4
    }
}
