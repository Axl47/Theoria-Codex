package com.theoriacodex.app.viewer

import android.app.Application
import android.os.Looper
import androidx.media3.common.Player
import java.time.Duration
import org.junit.Assert.assertEquals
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

    private fun List<VideoPlayerLease>.preparedCount() = count { it.player.playbackState != Player.STATE_IDLE || it.player.playerError != null }
}
