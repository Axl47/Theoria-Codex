@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import com.theoriacodex.domain.model.MediaTrack
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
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
class ViewerEpisodeHandoffTest {
    private val application = RuntimeEnvironment.getApplication()
    private val server = StreamFixtureServer(
        streamFixtureRoutes(application.assets) + mapOf(
            "/one.wav" to FixtureRoute.Body(silence()),
            "/two.wav" to FixtureRoute.Body(silence()),
            "/three.wav" to FixtureRoute.Body(silence()),
            "/16khz.wav" to FixtureRoute.Body(silence(sampleRate = 16_000)),
            "/one-ja.wav" to FixtureRoute.Body(silence(sampleRate = 16_000)),
            "/two-ja.wav" to FixtureRoute.Body(silence()),
            "/two-en.wav" to FixtureRoute.Body(silence(sampleRate = 16_000)),
            "/subtitles/one.vtt" to FixtureRoute.Body(vtt("one")),
            "/subtitles/one-short.vtt" to FixtureRoute.Body(vtt("one", endsAt = "00:00:01.000")),
            "/subtitles/two.vtt" to FixtureRoute.Body(vtt("two")),
        ),
    )
    private val video = VideoPlaybackInfrastructure(application)
    private val pool = video.viewerVideoPlayerPool
    private val one = episode("/one.wav")
    private val two = episode("/two.wav")

    @After fun stopServer() = server.close()

    @Test fun `a resumed episode starts at its offset and never asks for the segment before it (ADR 0228)`() {
        val lease = pool.acquire(
            VideoPlaybackRequest("${server.base}/episode?token=1", STREAM_FIXTURE_HEADERS, mime = "application/vnd.apple.mpegurl", cache = false),
            loop = false,
            startMs = 2_500L,
        )
        until { lease.player.playbackState == Player.STATE_READY }

        assertEquals(2_500L, lease.player.currentPosition)
        assertTrue(server.paths().toString(), "/hls/video1.ts" in server.paths())
        assertFalse(server.paths().toString(), "/hls/video0.ts" in server.paths())
        pool.recycle(lease)
    }

    @Test fun `the next episode buffers behind the current one and plays on in the same player without asking again (ADR 0228)`() {
        val lease = pool.acquire(one, loop = false)
        val player = lease.player
        queueBuffered(lease, two)
        assertEquals(2, player.mediaItemCount)
        player.play()
        until { !player.playWhenReady }
        assertEquals(0, player.currentMediaItemIndex)
        val asked = server.paths()
        val audio = player.currentTracks.groups.first { it.type == C.TRACK_TYPE_AUDIO }.mediaTrackGroup
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(audio, 0)).build()

        pool.recycle(lease)
        val next = pool.acquire(two, loop = false)
        next.player.play()
        until { next.player.isPlaying }

        assertSame(player, next.player)
        assertEquals(1, player.mediaItemCount)
        assertEquals(asked, server.paths())
        assertNull(player.playerError)
        pool.recycle(next)
    }

    @Test fun `an ended episode its page pauses again is still handed on, without asking for the next one again (ADR 0228)`() {
        val lease = pool.acquire(one, loop = false)
        val player = lease.player
        queueBuffered(lease, two)
        player.play()
        until { !player.playWhenReady }
        val asked = server.paths()

        player.pause()
        pool.recycle(lease)
        val next = pool.acquire(two, loop = false)
        next.player.play()
        until { next.player.isPlaying }

        assertSame(lease, next)
        assertEquals(asked, server.paths())
        pool.recycle(next)
    }

    @Test fun `a track choice the next episode does not offer leaves it its own tracks, without dropping what it buffered (ADR 0228)`() {
        val lease = pool.acquire(episode("/16khz.wav"), loop = false)
        val player = lease.player
        until { player.playbackState == Player.STATE_READY }
        val audio = player.currentTracks.groups.first { it.type == C.TRACK_TYPE_AUDIO }.mediaTrackGroup
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(audio, emptyList())).build()
        queueBuffered(lease, two)
        player.play()
        until { !player.playWhenReady }
        val asked = server.paths()

        pool.recycle(lease)
        val next = pool.acquire(two, loop = false)
        next.player.play()
        until { next.player.isPlaying }

        assertSame(lease, next)
        assertTrue(next.player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO))
        assertEquals(asked, server.paths())
        pool.recycle(next)
    }

    @Test fun `an override for a track group the next episode shares keeps applying to it, without asking for it again (ADR 0228)`() {
        val lease = pool.acquire(one, loop = false)
        val player = lease.player
        until { player.playbackState == Player.STATE_READY }
        val audio = player.currentTracks.groups.first { it.type == C.TRACK_TYPE_AUDIO }.mediaTrackGroup
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(audio, emptyList())).build()
        queueBuffered(lease, two)
        player.play()
        until { !player.playWhenReady }
        val asked = server.paths()

        pool.recycle(lease)
        val next = pool.acquire(two, loop = false)
        next.player.play()
        until { next.player.isPlaying }

        assertSame(lease, next)
        assertFalse(next.player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO))
        assertEquals(asked, server.paths())
        pool.recycle(next)
    }

    @Test fun `the next episode's own separate audio plays after the handoff, whatever the last one chose (ADR 0228)`() {
        val lease = pool.acquire(dubbed("/one.wav", "/one-ja.wav"), loop = false)
        val player = lease.player
        val next = dubbed("/16khz.wav", "/two-ja.wav")
        pool.queueNext(lease, next, rollsOn = false)
        until { player.playbackTracks().audio.any { it.label == "Japanese" && it.selected } && "/two-ja.wav" in server.paths() }
        player.play()
        until { !player.playWhenReady }

        pool.recycle(lease)
        val claimed = pool.acquire(next, loop = false)
        claimed.player.play()

        assertSame(lease, claimed)
        until { claimed.player.playbackTracks().audio.any { it.label == "Japanese" && it.selected } }
        pool.recycle(claimed)
    }

    @Test fun `a subtitle and its delay on the ended episode never drop the next one it buffered (ADR 0228)`() {
        val first = subtitled("/one.wav")
        val second = subtitled("/two.wav")
        val lease = pool.acquire(first, loop = false)
        val player = lease.player
        until { player.playbackTracks().subtitles.isNotEmpty() && player.playbackState == Player.STATE_READY }
        player.selectSubtitle(player.playbackTracks().subtitles.single().id)
        player.setSubtitleDelay(500L)
        queueBuffered(lease, second)
        player.play()
        until { !player.playWhenReady }
        val asked = server.paths()

        pool.recycle(lease)
        val next = pool.acquire(second, loop = false)
        next.player.setSubtitleDelay(500L)
        next.player.play()
        until { next.player.isPlaying }

        assertSame(lease, next)
        assertEquals(asked, server.paths())
        pool.recycle(next)
    }

    @Test fun `a player that rolled on into a next episode the Viewer no longer has goes back to the end of its own (ADR 0228)`() {
        val lease = pool.acquire(one, loop = false)
        val player = lease.player
        pool.queueNext(lease, two, rollsOn = true)
        until { "/two.wav" in server.paths() }
        player.play()
        until { player.playsNextEpisode }

        pool.queueNext(lease, null, rollsOn = false)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, player.mediaItemCount)
        assertFalse(player.playWhenReady)
        assertTrue(player.currentMediaItem?.localConfiguration?.uri.toString().endsWith("/one.wav"))
        assertTrue(player.currentPosition >= player.duration - 50)
        pool.recycle(lease)
    }

    @Test fun `an ended episode sought back into is no longer handed on (ADR 0228)`() {
        val lease = pool.acquire(one, loop = false)
        val player = lease.player
        pool.queueNext(lease, two, rollsOn = false)
        until { "/two.wav" in server.paths() }
        player.play()
        until { !player.playWhenReady }

        player.seekTo(0, 500L)
        player.pause()
        pool.recycle(lease)
        val next = pool.acquire(two, loop = false)

        assertNotSame(lease, next)
        assertEquals(1, next.player.mediaItemCount)
        pool.recycle(next)
    }

    @Test fun `an episode the Viewer moves on from plays on into the next without pausing or seeking, and is handed on as it plays (ADR 0228)`() {
        val lease = pool.acquire(one, loop = false)
        val player = lease.player
        val stops = mutableListOf<String>()
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) stops += "pause $reason"
            }

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) stops += "seek"
            }
        })
        pool.queueNext(lease, two, rollsOn = true)
        until { "/two.wav" in server.paths() }
        player.play()
        until { player.playsNextEpisode }
        val asked = server.paths()

        pool.recycle(lease)
        val next = pool.acquire(two, loop = false)
        shadowOf(Looper.getMainLooper()).idle()

        assertSame(lease, next)
        assertTrue(next.player.playWhenReady)
        assertEquals(1, next.player.mediaItemCount)
        assertFalse(next.player.playsNextEpisode)
        assertEquals(emptyList<String>(), stops)
        assertEquals(asked, server.paths())
        pool.recycle(next)
    }

    @Test fun `a next episode nobody takes on stops at once and is freed (ADR 0228)`() {
        val lease = pool.acquire(one, loop = false)
        val player = lease.player
        pool.queueNext(lease, two, rollsOn = true)
        until { "/two.wav" in server.paths() }
        player.play()
        until { player.playsNextEpisode }

        pool.recycle(lease)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(player.playWhenReady)
        val other = pool.acquire(episode("/three.wav"), loop = false)

        assertNotSame(lease, other)
        pool.recycle(other)
    }

    @Test fun `once the Viewer would no longer move on, the queued episode waits at the end again (ADR 0228)`() {
        val lease = pool.acquire(one, loop = false)
        val player = lease.player
        pool.queueNext(lease, two, rollsOn = true)
        assertFalse(player.pauseAtEndOfMediaItems)
        pool.queueNext(lease, two, rollsOn = false)

        assertTrue(player.pauseAtEndOfMediaItems)
        assertEquals(2, player.mediaItemCount)
        pool.recycle(lease)
    }

    @Test fun `a changed or dropped next episode replaces or removes the queued item, and a switch away never hands the player on (ADR 0228)`() {
        val lease = pool.acquire(one, loop = false)
        val player = lease.player
        pool.queueNext(lease, two, rollsOn = false)
        pool.queueNext(lease, episode("/three.wav"), rollsOn = false)
        assertEquals(listOf("/one.wav", "/three.wav"), (0 until player.mediaItemCount).map { player.getMediaItemAt(it).localConfiguration?.uri?.path })
        pool.queueNext(lease, null, rollsOn = false)
        assertEquals(1, player.mediaItemCount)

        pool.queueNext(lease, two, rollsOn = false)
        pool.recycle(lease)
        val next = pool.acquire(two, loop = false)
        assertEquals(1, next.player.mediaItemCount)
        assertEquals(0L, next.player.currentPosition)
        assertNotSame(lease, next)
        pool.recycle(next)
    }

    @Test
    @Config(application = VideoTransfersTest.Host::class)
    fun `dropping an unmatched parked episode cannot resume a feed behind the Viewer`() {
        video.viewerCovering(true)
        val lease = pool.acquire(one, loop = false)
        pool.queueNext(lease, two, rollsOn = false)
        lease.player.play()
        until { !lease.player.playWhenReady }
        pool.recycle(lease)
        assertEquals(1, pool.activePlayerCount())
        val grid = video.feedWindow()
        grid.show()
        grid.visible(listOf(episode("/feed.wav").copy(cache = true)))
        val other = pool.acquire(episode("/three.wav"), loop = false)
        until { other.player.playbackState == Player.STATE_READY }
        assertFalse("/feed.wav" in server.paths())
        assertNull(video.captureFeedPress())
        video.viewerCovering(false)
        assertNull(video.captureFeedPress())
        pool.recycle(other)
        until { "/feed.wav" in server.paths() }
        grid.hide()
    }

    @Test fun `a parked player that another video does not claim is freed at once rather than held beside it (ADR 0228)`() {
        val lease = pool.acquire(one, loop = false)
        pool.queueNext(lease, two, rollsOn = false)
        lease.player.play()
        until { !lease.player.playWhenReady }
        pool.recycle(lease)
        assertEquals(1, pool.activePlayerCount())

        val other = pool.acquire(episode("/three.wav"), loop = false)
        assertEquals(1, pool.activePlayerCount())
        assertEquals(1, other.player.mediaItemCount)
        pool.recycle(other)
    }

    @Test fun `a failing next episode never stops the current one, which ends as usual, and fails only once it plays (ADR 0228)`() {
        for (missing in listOf(episode("/missing.wav"), episode("/missing.m3u8").copy(mime = "application/vnd.apple.mpegurl"))) {
            val lease = pool.acquire(one, loop = false)
            val player = lease.player
            pool.queueNext(lease, missing, rollsOn = false)
            val log = mutableListOf<String>()
            player.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    log += "state=${player.playbackState} pwr=${player.playWhenReady} idx=${player.currentMediaItemIndex} pos=${player.currentPosition} err=${player.playerError?.errorCodeName}"
                }
            })
            player.play()
            until(log) { player.playerError != null || !player.playWhenReady }

            assertEquals(log.toString(), null, player.playerError)
            assertEquals(0, player.currentMediaItemIndex)
            pool.recycle(lease)
            val next = pool.acquire(missing, loop = false)
            next.player.play()
            until(log) { next.player.playerError != null }
            assertEquals(0, next.player.currentMediaItemIndex)
            pool.recycle(next)
        }
    }

    @Test fun `a player rolling into an episode that fails plays the current one to its end first, and the next page starts over (ADR 0228)`() {
        for (missing in listOf(episode("/missing.wav"), episode("/missing.m3u8").copy(mime = "application/vnd.apple.mpegurl"))) {
            val lease = pool.acquire(one, loop = false)
            val player = lease.player
            pool.queueNext(lease, missing, rollsOn = true)
            var endedAt: Long? = null
            val failedAt = mutableListOf<Int>()
            player.addListener(object : Player.Listener {
                override fun onPositionDiscontinuity(from: Player.PositionInfo, to: Player.PositionInfo, reason: Int) {
                    if (to.mediaItemIndex == 1) endedAt = from.positionMs
                }

                override fun onPlayerError(error: PlaybackException) {
                    failedAt += player.currentMediaItemIndex
                }
            })
            until { player.duration != C.TIME_UNSET }
            val duration = player.duration
            player.play()
            until { failedAt.isNotEmpty() }

            assertEquals(listOf(1), failedAt)
            assertEquals(duration, endedAt)
            pool.recycle(lease)
            val next = pool.acquire(missing, loop = false)
            assertEquals(null, next.player.playerError)
            assertEquals(1, next.player.mediaItemCount)
            pool.recycle(next)
        }
    }

    @Test fun `a chosen subtitle or audio language, or separate audio, is on the next episode from its first moment, so it rolls on with them (ADR 0228, 0343)`() {
        val cases = mapOf(
            PlaybackTrackChoice(subtitle = PlaybackTrackChoice.Subtitle.Labelled("Signs"), locale = Locale.US) to Shown("Signs", "Japanese"),
            PlaybackTrackChoice(locale = Locale.US) to Shown("English", "Japanese"),
            PlaybackTrackChoice(subtitle = PlaybackTrackChoice.Subtitle.Labelled("Gone"), locale = Locale.US) to Shown("English", "Japanese"),
            PlaybackTrackChoice(subtitle = PlaybackTrackChoice.Subtitle.Off, audioLabel = "English") to Shown(null, "English"),
        )
        cases.forEach { (choice, expected) ->
            val reports = rollOn(choice) { }
            assertTrue("$choice: $reports", reports.isNotEmpty() && reports.all { it == expected })
        }
    }

    @Test fun `whenever the choice changes around a roll-on, the next episode ends on it, and never starts on another once it was set first (ADR 0228, 0343)`() {
        val signs = PlaybackTrackChoice(subtitle = PlaybackTrackChoice.Subtitle.Labelled("Signs"), locale = Locale.US)
        val dubbedWithout = PlaybackTrackChoice(subtitle = PlaybackTrackChoice.Subtitle.Off, audioLabel = "English")
        RollOnMoment.entries.forEach { moment ->
            listOf(signs to dubbedWithout, dubbedWithout to signs).forEach { (first, last) ->
                val reports = rollOn(first) { at -> if (at == moment) chooseTracks(last) }
                val case = "$first then $last at $moment: $reports"
                assertEquals(case, last.shown(), reports.last())
                if (moment != RollOnMoment.ROLLED_ON) assertTrue(case, reports.all { it == last.shown() })
            }
        }
    }

    @Test fun `a player given back forgets its track choice before another video takes it (ADR 0343)`() {
        val lease = pool.acquire(one, loop = false)
        lease.player.chooseTracks(PlaybackTrackChoice(audioLabel = "English"))
        pool.recycle(lease)
        val other = pool.acquire(episode("/three.wav"), loop = false)

        assertSame(lease.player, other.player)
        assertNull((other.player.trackSelector as PlaybackTrackSelector).choice)
        pool.recycle(other)
    }

    @Test fun `a rolled-on episode shows its own subtitles from its start, and a subtitle delay never holds it back (ADR 0224, 0343)`() {
        for ((subtitles, delayMs) in listOf("one.vtt" to 0L, "one-short.vtt" to 0L, "one-short.vtt" to -1_500L, "one.vtt" to 3_000L)) {
            val first = episode("/one.wav").copy(subtitles = listOf(MediaTrack("${server.base}/subtitles/$subtitles", "English")))
            val second = episode("/two.wav").copy(subtitles = listOf(MediaTrack("${server.base}/subtitles/two.vtt", "English")))
            val lease = pool.acquire(first, loop = false)
            val player = lease.player
            player.chooseTracks(PlaybackTrackChoice(subtitle = PlaybackTrackChoice.Subtitle.Labelled("English")))
            player.setSubtitleDelay(delayMs)
            var startedAtMs = C.TIME_UNSET
            val cues = mutableListOf<String>()
            player.addListener(object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) startedAtMs = player.currentPosition
                }

                override fun onCues(cueGroup: CueGroup) {
                    if (startedAtMs != C.TIME_UNSET) cues += cueGroup.cues.joinToString { it.text.toString() }
                }
            })
            pool.queueNext(lease, second, rollsOn = true)
            until { "/two.wav" in server.paths() && player.playbackState == Player.STATE_READY }
            player.play()
            until { startedAtMs != C.TIME_UNSET && player.currentPosition >= ROLL_ON_SETTLE_MS }

            val case = "$subtitles, delay $delayMs ms: started at $startedAtMs ms, cues $cues"
            assertTrue(case, startedAtMs < ROLL_ON_SETTLE_MS)
            val onScreen = player.currentCues.cues.joinToString { it.text.toString() }
            assertEquals(case, if (delayMs <= 0L) "two" else "", onScreen)
            assertTrue(case, cues.none { "one" in it })
            pool.recycle(lease)
        }
    }

    private enum class RollOnMoment { QUEUED, BUFFERED, ROLLED_ON }

    private data class Shown(val subtitle: String?, val audio: String?)

    private fun PlaybackTrackChoice.shown() = Shown(
        subtitle = when (subtitle) {
            PlaybackTrackChoice.Subtitle.Off -> null
            PlaybackTrackChoice.Subtitle.Labelled("Signs") -> "Signs"
            else -> "English"
        },
        audio = audioLabel ?: "Japanese",
    )

    private fun Player.shown() = playbackTracks().let { tracks ->
        Shown(tracks.subtitles.firstOrNull { it.selected }?.label, tracks.audio.firstOrNull { it.selected }?.label)
    }

    private fun rollOn(choice: PlaybackTrackChoice, at: ExoPlayer.(RollOnMoment) -> Unit): List<Shown> {
        val first = episode("/one.wav").copy(
            subtitles = listOf(MediaTrack("${server.base}/subtitles/en.vtt", "English")),
            audioTracks = listOf(MediaTrack("${server.base}/one-ja.wav", "Japanese")),
        )
        val second = episode("/two.wav").copy(
            subtitles = listOf(MediaTrack("${server.base}/subtitles/en.vtt", "Signs"), MediaTrack("${server.base}/subtitles/en.vtt", "English")),
            audioTracks = listOf(MediaTrack("${server.base}/two-ja.wav", "Japanese"), MediaTrack("${server.base}/two-en.wav", "English")),
        )
        server.requests.clear()
        val lease = pool.acquire(first, loop = false)
        val player = lease.player
        player.chooseTracks(choice)
        val reports = mutableListOf<Shown>()
        var onSecond = false
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                onSecond = mediaItem?.localConfiguration?.uri.toString().endsWith("/two.wav")
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (onSecond && !tracks.isEmpty) reports += player.shown()
            }
        })
        player.at(RollOnMoment.QUEUED)
        pool.queueNext(lease, second, rollsOn = true)
        until { "/two.wav" in server.paths() && player.playbackState == Player.STATE_READY }
        player.at(RollOnMoment.BUFFERED)
        player.play()
        until { onSecond && reports.isNotEmpty() }
        player.at(RollOnMoment.ROLLED_ON)

        pool.recycle(lease)
        val next = pool.acquire(second, loop = false)
        until { next.player.currentPosition >= ROLL_ON_SETTLE_MS }

        assertSame(lease, next)
        reports += next.player.shown()
        pool.recycle(next)
        return reports
    }

    private fun episode(path: String) = VideoPlaybackRequest("${server.base}$path", STREAM_FIXTURE_HEADERS, cache = false)

    private fun subtitled(path: String) =
        episode(path).copy(subtitles = listOf(MediaTrack("${server.base}/subtitles/en.vtt", "English")))

    private fun dubbed(path: String, audio: String) =
        episode(path).copy(audioTracks = listOf(MediaTrack("${server.base}$audio", "Japanese")))

    private fun queueBuffered(lease: VideoPlayerLease, next: VideoPlaybackRequest, rollsOn: Boolean = false) {
        var ended = 0
        val counter = object : AnalyticsListener {
            override fun onLoadCompleted(eventTime: EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData) = countNext(eventTime)

            override fun onLoadCanceled(eventTime: EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData) = countNext(eventTime)

            private fun countNext(load: EventTime) {
                if (load.windowIndex == 1) ended++
            }
        }
        lease.player.addAnalyticsListener(counter)
        pool.queueNext(lease, next, rollsOn)
        until { ended == 1 + next.subtitles.size }
        lease.player.removeAnalyticsListener(counter)
    }

    private fun until(log: List<String> = emptyList(), condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(40).toNanos()
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out; requests: ${server.paths()} $log" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            Thread.sleep(2)
        }
    }
}

private const val ROLL_ON_SETTLE_MS = 500L

private fun vtt(text: String, endsAt: String = "00:00:10.000") = "WEBVTT\n\n00:00:00.000 --> $endsAt\n$text\n".toByteArray()

private fun silence(sampleRate: Int = 8_000): ByteArray {
    val dataBytes = 2 * sampleRate * 2
    return ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVEfmt ".toByteArray()).putInt(16)
        putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2)
        putShort(2).putShort(16)
        put("data".toByteArray()).putInt(dataBytes)
    }.array()
}
