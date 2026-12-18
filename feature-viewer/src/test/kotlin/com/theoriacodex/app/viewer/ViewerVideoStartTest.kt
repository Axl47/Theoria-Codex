@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.Util
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ViewerVideoStartTest {
    @Test fun `a player that plays without ever rendering a frame has been at its position`() {
        val start = ViewerVideoStart({ 600_000L }) { _, _ -> null }
        val started = start.applyTo(EpisodePlayer())
        assertFalse(started.atPosition)
        started.onIsPlayingChanged(true)
        assertTrue(started.atPosition)
    }

    @Test fun `a player replacing one under way resumes near the end, where only the first starts over`() {
        var stored = 1_438_000L
        val start = ViewerVideoStart({ stored }) { positionMs, durationMs -> 0L.takeIf { positionMs >= durationMs - 5_000L } }
        val opening = EpisodePlayer()
        start.applyTo(opening).onIsPlayingChanged(true)
        assertEquals(0L, opening.currentPosition)

        stored = 1_437_000L
        val replacement = EpisodePlayer()
        start.applyTo(replacement)
        assertEquals(1_437_000L, replacement.currentPosition)
    }

    @Test fun `what showed before the start-over seek does not count as being at the start`() {
        val player = EpisodePlayer(durationMs = C.TIME_UNSET)
        val started = ViewerVideoStart({ 1_438_000L }) { positionMs, durationMs -> 0L.takeIf { positionMs >= durationMs - 5_000L } }.applyTo(player)
        started.onRenderedFirstFrame()
        player.know(1_440_000L)
        assertEquals(0L, player.currentPosition)
        assertFalse(started.atPosition)
        started.onRenderedFirstFrame()
        assertTrue(started.atPosition)
    }

    @Test fun `a player reports nothing before it is at its start, and the start's own seeks never`() {
        val player = EpisodePlayer(durationMs = C.TIME_UNSET)
        val started = ViewerVideoStart({ 1_438_000L }) { positionMs, durationMs -> 0L.takeIf { positionMs >= durationMs - 5_000L } }.applyTo(player)
        val reports = mutableListOf<ViewerPlaybackProgress>()
        player.addListener(ViewerSeekReports(started, { false }) { reports += it })
        player.know(1_440_000L)
        player.seekTo(30_000L)
        assertEquals(emptyList<ViewerPlaybackProgress>(), reports)
        assertNull(started.progress())
        assertNull(started.releaseProgress())
        assertNull(started.resumeMs())

        started.onIsPlayingChanged(true)
        assertEquals(ViewerPlaybackProgress(30_000, 1_440_000), started.progress())
    }

    @Test fun `every seek of a started player reports where it landed, a drag's at its release`() {
        val player = EpisodePlayer()
        val started = ViewerVideoStart({ 0L }) { _, _ -> null }.applyTo(player).apply { onIsPlayingChanged(true) }
        var scrubbing = false
        val reports = mutableListOf<ViewerPlaybackProgress>()
        player.addListener(ViewerSeekReports(started, { scrubbing }) { reports += it })
        player.seekTo(60_000L)
        scrubbing = true
        repeat(3) { player.seekTo(70_000L + it) }
        scrubbing = false
        player.seekTo(90_000L)
        assertEquals(listOf(ViewerPlaybackProgress(60_000, 1_440_000), ViewerPlaybackProgress(90_000, 1_440_000)), reports)
        assertEquals(ViewerPlaybackProgress(90_000, 1_440_000), started.releaseProgress())
    }

    @Test fun `an episode paused at the end of its item, with the next one queued behind it, has ended, however often it is paused again (ADR 0228)`() {
        val player = EpisodePlayer()
        val started = ViewerVideoStart({ 0L }) { _, _ -> null }.applyTo(player).apply { onIsPlayingChanged(true) }
        player.seekTo(1_440_000L)
        started.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)
        started.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        assertEquals(0L, started.resumeMs())
        assertEquals(ViewerPlaybackProgress(1_440_000, 1_440_000), started.releaseProgress())

        player.seekTo(600_000L)
        assertEquals(600_000L, started.resumeMs())
    }

    @Test fun `a started video whose duration is never known still resumes where it stopped`() {
        val player = EpisodePlayer(durationMs = C.TIME_UNSET)
        val started = ViewerVideoStart({ 0L }) { _, _ -> null }.applyTo(player).apply { onRenderedFirstFrame() }
        player.seekTo(12_000L)
        assertEquals(12_000L, started.resumeMs())
        assertNull(started.releaseProgress())
    }

    @Test fun `an explicit shared start near the end plays there, and one past the end waits a second before it (ADR 0240)`() {
        val key = ViewerMediaKey(EPISODE, 0)
        val positions = ViewerVideoPositions(ViewerSeries.Watching(mapOf(EPISODE to 1_410_000L), explicitStartPosts = setOf(EPISODE)))
        val near = EpisodePlayer()
        ViewerVideoStart({ positions.position(key) }) { at, duration -> positions.settledStart(key, at, duration) }.applyTo(near)
        assertEquals(1_410_000L, near.currentPosition)

        val late = ViewerVideoPositions(ViewerSeries.Watching(mapOf(EPISODE to 1_500_000L), explicitStartPosts = setOf(EPISODE)))
        val unknown = EpisodePlayer(durationMs = C.TIME_UNSET)
        ViewerVideoStart({ late.position(key) }) { at, duration -> late.settledStart(key, at, duration) }.applyTo(unknown)
        assertEquals(1_500_000L, unknown.currentPosition)
        unknown.know(1_440_000L)
        assertEquals(1_439_000L, unknown.currentPosition)
    }

    @Test fun `an explicit start becomes an ordinary resume once the episode saves its own position (ADR 0240)`() {
        val key = ViewerMediaKey(EPISODE, 0)
        val positions = ViewerVideoPositions(ViewerSeries.Watching(mapOf(EPISODE to 1_438_000L), explicitStartPosts = setOf(EPISODE)))
        assertNull(positions.settledStart(key, 1_438_000L, 1_440_000L))
        positions.save(key, 1_438_000L)
        assertEquals(0L, positions.settledStart(key, 1_438_000L, 1_440_000L))
    }

    @Test fun `a player taken on while it plays keeps its poster until its picture arrives, unless it has no picture (ADR 0228)`() {
        listOf(MimeTypes.VIDEO_H264 to false, MimeTypes.AUDIO_AAC to true).forEach { (mime, underWay) ->
            val start = ViewerVideoStart({ 0L }) { _, _ -> null }
            val player = PlayingPlayer(mime)
            val started = start.applyTo(player)

            ViewerVideoState(null).adopt(player, started) { ViewerRendererEvents.feedCard {} }

            assertEquals(mime, underWay, start.underWay)
        }
    }

    private class PlayingPlayer(private val mime: String) : SimpleBasePlayer(Looper.getMainLooper()) {
        override fun getState(): State {
            val track = Tracks.Group(TrackGroup(Format.Builder().setSampleMimeType(mime).build()), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))
            return State.Builder()
                .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(listOf(MediaItemData.Builder("episode").setTracks(Tracks(listOf(track))).build()))
                .setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setPlaybackState(Player.STATE_READY)
                .build()
        }
    }

    private class EpisodePlayer(private var durationMs: Long = 1_440_000L) : SimpleBasePlayer(Looper.getMainLooper()) {
        private var positionMs = 0L

        fun know(durationMs: Long) {
            this.durationMs = durationMs
            invalidateState()
        }

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(listOf(MediaItemData.Builder("episode").setDurationUs(if (durationMs > 0L) Util.msToUs(durationMs) else C.TIME_UNSET).build()))
            .setContentPositionMs(positionMs)
            .build()

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            this.positionMs = positionMs
            return Futures.immediateVoidFuture()
        }
    }
}

private val EPISODE = PostId(SourceKey.parseOrThrow("custom_aniyomi_1"), "/ep/1")
