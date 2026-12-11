package com.theoriacodex.app.viewer

import android.app.Application
import android.os.Looper
import androidx.media3.common.Player
import com.theoriacodex.app.diagnostics.MediaTimings
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FeedPreviewPrepareTest {
    private val feed = VideoPlaybackInfrastructure(RuntimeEnvironment.getApplication()).feedPreviewPlayerPool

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
    fun `rebinding a warm recycled feed player keeps it out of IDLE and records a new media start (ADR 0264)`() {
        val first = feed.acquire("/warm_first.mp4", emptyMap(), paced = false)
        assertTrue(first.player.playbackState != Player.STATE_IDLE)
        val states = mutableListOf<Int>()
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                states += playbackState
            }
        }
        first.player.addListener(listener)
        try {
            feed.recycle(first, retainBinding = true)
            val beforeRecords = MediaTimings.log.snapshot().size
            val second = feed.acquire("/warm_second.mp4", emptyMap(), paced = true)
            assertSame(first.player, second.player)
            assertFalse(Player.STATE_IDLE in states)
            assertTrue(second.player.playbackState != Player.STATE_IDLE)
            assertEquals("/warm_second.mp4", second.player.currentMediaItem?.localConfiguration?.uri?.path)
            assertTrue(MediaTimings.log.snapshot().size > beforeRecords)
        } finally {
            first.player.removeListener(listener)
            feed.stopForViewer()
        }
    }

    @Test
    fun `rebinding a stopped feed player still paces its prepare while moving (ADR 0264)`() {
        val first = feed.acquire("/stopped_first.mp4", emptyMap(), paced = false)
        feed.recycle(first, retainBinding = true)
        feed.stopForViewer()
        assertEquals(Player.STATE_IDLE, first.player.playbackState)

        val second = feed.acquire("/stopped_second.mp4", emptyMap(), paced = true)
        assertSame(first.player, second.player)
        assertEquals(Player.STATE_IDLE, second.player.playbackState)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(second.player.playbackState != Player.STATE_IDLE || second.player.playerError != null)
        feed.stopForViewer()
    }

    @Test
    fun `rebinding an errored feed player stops and clears it before preparing the replacement (ADR 0264)`() {
        val corrupt = java.io.File(RuntimeEnvironment.getApplication().cacheDir, "corrupt-rebind-test.mp4").apply {
            writeBytes(ByteArray(32) { 0x55 })
        }
        val failed = feed.acquire(corrupt.absolutePath, emptyMap(), paced = false)
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (failed.player.playerError == null && System.nanoTime() < deadline) {
            shadowOf(failed.player.playbackLooper).idleFor(Duration.ofMillis(50))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(5L)
        }
        corrupt.delete()
        assertTrue("Expected unparseable local file to surface a player error", failed.player.playerError != null)
        feed.recycle(failed, retainBinding = false)

        val replacement = feed.acquire("/recovered.mp4", emptyMap(), paced = true)
        assertSame(failed.player, replacement.player)
        assertEquals(Player.STATE_IDLE, replacement.player.playbackState)
        assertEquals("/recovered.mp4", replacement.player.currentMediaItem?.localConfiguration?.uri?.path)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(replacement.player.playerError)
        assertTrue(replacement.player.playbackState != Player.STATE_IDLE)
        feed.stopForViewer()
    }

    private fun List<VideoPlayerLease>.preparedCount() = count { it.player.playbackState != Player.STATE_IDLE || it.player.playerError != null }
}
