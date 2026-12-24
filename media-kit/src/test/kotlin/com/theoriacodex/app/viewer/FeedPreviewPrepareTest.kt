@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import com.theoriacodex.app.diagnostics.MediaDebugRef
import com.theoriacodex.app.diagnostics.MediaTimings
import com.theoriacodex.app.diagnostics.noteMediaDemand
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FeedPreviewPrepareTest {
    private val application = RuntimeEnvironment.getApplication()
    private val asked = AtomicInteger()
    private val abandoned = AtomicInteger()
    private val calls = object : EventListener() {
        override fun requestHeadersEnd(call: Call, request: Request) { asked.incrementAndGet() }
        override fun canceled(call: Call) { abandoned.incrementAndGet() }
    }
    private val infrastructure = VideoPlaybackInfrastructure(application, OkHttpClient.Builder().eventListener(calls).build())
    private val feed = infrastructure.feedPreviewPlayerPool
    private val movieBytes = application.assets.open("mp4-fixture/trailing-moov.mov").use { it.readBytes() }
    private val tempFiles = mutableListOf<File>()

    @After
    fun cleanUp() {
        feed.stopForViewer()
        tempFiles.forEach(File::delete)
    }

    @Test
    fun `a standing feed prepares every lease at once while a moving one paces them (ADR 0262)`() {
        val standing = (1..4).map { feed.acquire("/standing_$it.mp4", emptyMap(), paced = false) }
        assertEquals(4, standing.preparedCount())

        val moving = (1..4).map { feed.acquire("/moving_$it.mp4", emptyMap()) }
        assertEquals(0, moving.preparedCount())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, moving.preparedCount())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FEED_PREVIEW_PREPARE_SPACING_MS))
        assertEquals(2, moving.preparedCount())
    }

    @Test
    fun `a card that leaves before its video starts gives up its request at once (ADR 0270)`() {
        StreamFixtureServer(mapOf("/slow.mp4" to FixtureRoute.Stall)).use { server ->
            val lease = feed.acquire("${server.base}/slow.mp4", STREAM_FIXTURE_HEADERS, paced = false)
            awaitCondition(lease.player) { asked.get() == 1 }
            assertEquals(0, abandoned.get())

            feed.recycle(lease, retainBinding = true)

            awaitCondition(lease.player) { abandoned.get() == 1 }
            assertEquals(Player.STATE_IDLE, lease.player.playbackState)
        }
    }

    @Test
    fun `a stopped player prepared later times its start from the demand noted at its lease (ADR 0262)`() {
        val path = fixtureFile("stopped_paced.mov")
        val first = feed.acquire(path, emptyMap(), paced = false)
        awaitReady(first.player)
        feed.stopForViewer()
        feed.recycle(first, retainBinding = true)
        shadowOf(Looper.getMainLooper()).idle()
        val seen = MediaTimings.log.snapshot().toSet()

        val second = feed.acquire(path, emptyMap(), paced = true)
        assertSame(first.player, second.player)
        second.player.noteMediaDemand(demandedAtMs = SystemClock.elapsedRealtime())
        ShadowSystemClock.advanceBy(Duration.ofMillis(PREPARE_WAIT_MS))
        shadowOf(Looper.getMainLooper()).idle()
        awaitReady(second.player)
        feed.stopForViewer()

        val event = MediaTimings.log.snapshot().single { it !in seen }.event
        assertTrue("$event", checkNotNull(event.loadedMs) >= PREPARE_WAIT_MS)
    }

    @Test
    fun `a demand dropped by a pause does not count against the start after it (ADR 0262)`() {
        val path = fixtureFile("stopped_interrupted.mov")
        val first = feed.acquire(path, emptyMap(), paced = false)
        awaitReady(first.player)
        feed.stopForViewer()
        feed.recycle(first, retainBinding = true)
        shadowOf(Looper.getMainLooper()).idle()
        val seen = MediaTimings.log.snapshot().toSet()

        val second = feed.acquire(path, emptyMap(), paced = true)
        second.player.noteMediaDemand(demandedAtMs = SystemClock.elapsedRealtime())
        second.player.play()
        feed.stopForViewer()
        second.player.pause()
        ShadowSystemClock.advanceBy(Duration.ofMillis(PREPARE_WAIT_MS))
        second.player.noteMediaDemand(demandedAtMs = SystemClock.elapsedRealtime())
        second.player.play()
        feed.resume(second)
        shadowOf(Looper.getMainLooper()).idle()
        awaitReady(second.player)
        feed.stopForViewer()

        val event = MediaTimings.log.snapshot().single { it !in seen }.event
        assertTrue("$event", checkNotNull(event.loadedMs) < PREPARE_WAIT_MS)
    }

    @Test
    fun `rebinding a warm ready feed player when settled keeps it out of IDLE and records the replacement start (ADR 0264)`() {
        val firstPath = fixtureFile("warm_first.mov")
        val secondPath = fixtureFile("warm_second.mov")
        val first = feed.acquire(firstPath, emptyMap(), paced = false)
        awaitReady(first.player)

        val states = mutableListOf<Int>()
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                states += playbackState
            }
        }
        first.player.addListener(listener)
        try {
            val seen = MediaTimings.log.snapshot().toSet()
            feed.recycle(first, retainBinding = true)
            val second = feed.acquire(secondPath, emptyMap(), paced = false)
            val replacementRef = MediaDebugRef("feed-prepare-test", "warm-replacement")
            second.player.noteMediaDemand(debug = { replacementRef })

            assertSame(first.player, second.player)
            assertFalse(Player.STATE_IDLE in states)
            assertEquals(secondPath, second.player.currentMediaItem?.localConfiguration?.uri?.path)
            awaitReady(second.player)
            assertFalse(Player.STATE_IDLE in states)

            feed.stopForViewer()
            val added = MediaTimings.log.snapshot().filterNot { it in seen }
            assertEquals(2, added.size)
            val replacementRecord = added.single { it.debug == replacementRef }
            assertNull(replacementRecord.event.failure)
            assertNotNull(replacementRecord.event.loadedMs)
        } finally {
            first.player.removeListener(listener)
        }
    }

    @Test
    fun `rebinding a warm ready feed player while moving still stops and paces its prepare (ADR 0264)`() {
        val first = feed.acquire(fixtureFile("moving_warm_first.mov"), emptyMap(), paced = false)
        awaitReady(first.player)
        feed.recycle(first, retainBinding = true)

        val secondPath = fixtureFile("moving_warm_second.mov")
        val second = feed.acquire(secondPath, emptyMap(), paced = true)
        assertSame(first.player, second.player)
        assertEquals(Player.STATE_IDLE, second.player.playbackState)
        assertEquals(secondPath, second.player.currentMediaItem?.localConfiguration?.uri?.path)

        shadowOf(Looper.getMainLooper()).idle()
        awaitReady(second.player)
    }

    @Test
    fun `rebinding prefers a warm idle player ahead of cooled slots, and a cooled slot still prepares cleanly (ADR 0264)`() {
        var nowMs = 0L
        val pool = FeedPreviewPlayerPool(infrastructure, Handler(Looper.getMainLooper())) { nowMs }
        try {
            val first = pool.acquire(fixtureFile("cool_1.mov"), emptyMap(), paced = false)
            val second = pool.acquire(fixtureFile("cool_2.mov"), emptyMap(), paced = false)
            val third = pool.acquire(fixtureFile("cool_3.mov"), emptyMap(), paced = false)
            listOf(first, second, third).forEach { awaitReady(it.player) }

            pool.recycle(first, retainBinding = true)
            pool.recycle(second, retainBinding = true)
            pool.recycle(third, retainBinding = true)

            nowMs += FEED_PREVIEW_WARM_IDLE_GRACE_MS + 1L
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FEED_PREVIEW_WARM_IDLE_GRACE_MS + 1L))
            assertEquals(Player.STATE_IDLE, first.player.playbackState)
            assertEquals(0, first.player.mediaItemCount)
            assertEquals(Player.STATE_READY, second.player.playbackState)
            assertEquals(Player.STATE_READY, third.player.playbackState)

            val states = mutableListOf<Int>()
            val listener = object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    states += playbackState
                }
            }
            second.player.addListener(listener)
            try {
                val warmReuse = pool.acquire(fixtureFile("cool_4.mov"), emptyMap(), paced = false)
                assertSame(second.player, warmReuse.player)
                assertFalse(Player.STATE_IDLE in states)
                awaitReady(warmReuse.player)
            } finally {
                second.player.removeListener(listener)
            }

            val secondWarm = pool.acquire(fixtureFile("cool_5.mov"), emptyMap(), paced = false)
            assertSame(third.player, secondWarm.player)
            awaitReady(secondWarm.player)

            val cooledReuse = pool.acquire(fixtureFile("cool_6.mov"), emptyMap(), paced = false)
            assertSame(first.player, cooledReuse.player)
            awaitReady(cooledReuse.player)
        } finally {
            pool.stopForViewer()
        }
    }

    @Test
    fun `rebinding a stopped feed player still paces its prepare while moving (ADR 0264)`() {
        val first = feed.acquire(fixtureFile("stopped_first.mov"), emptyMap(), paced = false)
        awaitReady(first.player)
        feed.recycle(first, retainBinding = true)
        feed.stopForViewer()
        assertEquals(Player.STATE_IDLE, first.player.playbackState)

        val second = feed.acquire(fixtureFile("stopped_second.mov"), emptyMap(), paced = true)
        assertSame(first.player, second.player)
        assertEquals(Player.STATE_IDLE, second.player.playbackState)
        shadowOf(Looper.getMainLooper()).idle()
        awaitReady(second.player)
    }

    @Test
    fun `rebinding an errored feed player stops and clears it before preparing the replacement (ADR 0264)`() {
        val corrupt = tempFile("corrupt-rebind-test.mp4", ByteArray(32) { 0x55 })
        val failed = feed.acquire(corrupt, emptyMap(), paced = false)
        awaitCondition(failed.player) { failed.player.playerError != null }
        feed.recycle(failed, retainBinding = false)

        val seenStates = mutableListOf<Int>()
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                seenStates += playbackState
            }
        }
        failed.player.addListener(listener)
        try {
            val replacementPath = fixtureFile("recovered.mov")
            val replacement = feed.acquire(replacementPath, emptyMap(), paced = true)
            assertSame(failed.player, replacement.player)
            assertEquals(Player.STATE_IDLE, replacement.player.playbackState)
            assertEquals(replacementPath, replacement.player.currentMediaItem?.localConfiguration?.uri?.path)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(replacement.player.playerError)
            awaitReady(replacement.player)
            assertTrue(Player.STATE_BUFFERING in seenStates && Player.STATE_READY in seenStates)
        } finally {
            failed.player.removeListener(listener)
        }
    }

    @Test
    fun `a player taken from a card that left before its video started serves the next card (ADR 0270)`() {
        val first = feed.acquire(fixtureFile("left_first.mov"), emptyMap(), paced = false)
        awaitReady(first.player)
        feed.recycle(first, retainBinding = true)
        val passing = feed.acquire(fixtureFile("left_passing.mov"), emptyMap(), paced = false)
        feed.recycle(passing, retainBinding = true)
        val nextPath = fixtureFile("left_next.mov")

        val next = feed.acquire(nextPath, emptyMap(), paced = false)

        assertSame(first.player, next.player)
        awaitReady(next.player)
        assertEquals(nextPath, next.player.currentMediaItem?.localConfiguration?.uri?.path)
    }

    @Test
    fun `an outgoing error that arrives across a warm rebind recovers and prepares the replacement without failing it (ADR 0264)`() {
        val first = feed.acquire(fixtureFile("race_first.mov"), emptyMap(), paced = false)
        awaitReady(first.player)
        feed.recycle(first, retainBinding = true)

        first.player.createMessage { _, _ ->
            throw ExoPlaybackException.createForSource(IOException("outgoing failed"), PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        }.setLooper(first.player.playbackLooper).send()
        shadowOf(first.player.playbackLooper).idle()
        assertNull(first.player.playerError)
        assertEquals(Player.STATE_READY, first.player.playbackState)

        val seen = MediaTimings.log.snapshot().toSet()
        val secondPath = fixtureFile("race_second.mov")
        val second = feed.acquire(secondPath, emptyMap(), paced = false)
        assertSame(first.player, second.player)
        val recoveredRef = MediaDebugRef("feed-prepare-test", "recovered-race")
        second.player.noteMediaDemand(debug = { recoveredRef })
        var deliveredActiveErrors = 0
        var sawOutgoingErrorAcrossRebind = false
        val listener = object : Player.Listener {
            override fun onPlayerErrorChanged(error: PlaybackException?) {
                if (error?.cause?.message == "outgoing failed") sawOutgoingErrorAcrossRebind = true
            }

            override fun onPlayerError(error: PlaybackException) {
                if (second.player.playerError != null) deliveredActiveErrors += 1
            }
        }
        second.player.addListener(listener)
        try {
            awaitReady(second.player)
            assertTrue(sawOutgoingErrorAcrossRebind)
            assertNull(second.player.playerError)
            assertEquals(0, deliveredActiveErrors)
            assertEquals(secondPath, second.player.currentMediaItem?.localConfiguration?.uri?.path)

            feed.stopForViewer()
            val replacement = MediaTimings.log.snapshot().filterNot { it in seen }.single { it.debug == recoveredRef }
            assertNull(replacement.event.failure)
            assertNotNull(replacement.event.loadedMs)
        } finally {
            second.player.removeListener(listener)
        }
    }

    @Test
    fun `a genuine error on the replacement after a warm rebind is still delivered (ADR 0264)`() {
        val first = feed.acquire(fixtureFile("real_err_first.mov"), emptyMap(), paced = false)
        awaitReady(first.player)
        feed.recycle(first, retainBinding = true)

        val corrupt = tempFile("real_err_second.mp4", ByteArray(32) { 0x55 })
        val second = feed.acquire(corrupt, emptyMap(), paced = false)
        assertSame(first.player, second.player)
        awaitCondition(second.player) { second.player.playerError != null }
        assertNotNull(second.player.playerError)
    }

    private fun fixtureFile(name: String): String = tempFile(name, movieBytes)

    private fun tempFile(name: String, bytes: ByteArray): String {
        val file = File(application.cacheDir, "feed-prepare-$name").apply { writeBytes(bytes) }
        tempFiles += file
        return file.absolutePath
    }

    private fun awaitReady(player: ExoPlayer) {
        awaitCondition(player) { player.playbackState == Player.STATE_READY || player.playerError != null }
        assertNull("Unexpected player error: ${player.playerError}", player.playerError)
        assertEquals(Player.STATE_READY, player.playbackState)
    }

    private fun awaitCondition(player: ExoPlayer, condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (!condition()) {
            check(System.nanoTime() < deadline) {
                "Timed out waiting for player state=${player.playbackState} error=${player.playerError}"
            }
            shadowOf(player.playbackLooper).idleFor(Duration.ofMillis(20))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(2L)
        }
    }

    private fun List<VideoPlayerLease>.preparedCount() = count { it.player.playbackState != Player.STATE_IDLE || it.player.playerError != null }

    private companion object {
        const val PREPARE_WAIT_MS = 4_000L
    }
}
