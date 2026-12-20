package com.theoriacodex.app.viewer

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import com.theoriacodex.domain.model.MediaTrack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EpisodeHandoffDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val pool get() = deviceTestInfrastructure.viewerVideoPlayerPool
    private val main = Handler(Looper.getMainLooper())

    @Test
    fun anEpisodeResumesAtItsOffsetAndRollsOnIntoTheQueuedNextInTheSamePlayerWithoutPausing_adr_0228() {
        StreamFixtureServer(streamFixtureRoutes(instrumentation.context.assets)).use { server ->
            val resumed = onMain { pool.acquire(server.episode(1), loop = false, startMs = 2_500L) }
            awaitOnMain { resumed.player.playbackState == Player.STATE_READY || resumed.player.playerError != null }
            onMain {
                assertNull(resumed.player.playerError)
                assertTrue(resumed.player.currentPosition >= 2_000L)
                assertFalse(server.paths().toString(), "/hls/video0.ts" in server.paths())
                pool.recycle(resumed)
            }

            repeat(RUNS) { run ->
                val cold = boundary(server, token = 10 + run * 6, queued = false)
                val warm = boundary(server, token = 12 + run * 6, queued = true)
                val rolled = boundary(server, token = 14 + run * 6, queued = true, rollsOn = true)
                Log.i(DEVICE_LOG_TAG, "run=$run cold gap_ms=${cold.gapMs} requests=${cold.requests}; queued gap_ms=${warm.gapMs} requests=${warm.requests}; " +
                    "rolled gap_ms=${rolled.gapMs} requests=${rolled.requests} kept_playing=${rolled.keptPlaying}")
                assertEquals(0, warm.requests)
                assertTrue(warm.samePlayer)
                assertTrue(cold.requests > 0)
                assertEquals(0, rolled.requests)
                assertTrue(rolled.samePlayer)
                assertTrue(rolled.keptPlaying)
            }
        }
    }

    private class Boundary(val gapMs: Long, val requests: Int, val samePlayer: Boolean, val keptPlaying: Boolean)

    private fun boundary(server: StreamFixtureServer, token: Int, queued: Boolean, rollsOn: Boolean = false): Boundary {
        val next = server.episode(token + 1)
        var endedAt = 0L
        var playingAt = 0L
        var asked = 0
        var handed: VideoPlayerLease? = null
        val first = onMain { pool.acquire(server.episode(token), loop = false) }
        val firstPlayer = first.player
        var endedAtEvent = 0L
        var keptPlaying = true
        val started = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying && playingAt == 0L) playingAt = SystemClock.elapsedRealtime()
            }
        }
        lateinit var ending: Player.Listener
        val handOff = Runnable {
            endedAt = endedAtEvent
            asked = server.paths().size
            firstPlayer.removeListener(ending)
            pool.recycle(first)
            handed = pool.acquire(next, loop = false).also { lease ->
                lease.player.addListener(started)
                if (lease.player.isPlaying) playingAt = SystemClock.elapsedRealtime()
                lease.player.play()
            }
        }
        ending = object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) keptPlaying = false
                if (queued && !rollsOn && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) handOffAfterEnd()
            }

            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                if (rollsOn && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) handOffAfterEnd()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (!queued && playbackState == Player.STATE_ENDED) handOffAfterEnd()
            }

            private fun handOffAfterEnd() {
                endedAtEvent = SystemClock.elapsedRealtime()
                main.post(handOff)
            }
        }
        onMain {
            firstPlayer.addListener(ending)
            if (queued) pool.queueNext(first, next, rollsOn)
            firstPlayer.play()
        }
        awaitOnMain(timeoutMs = 30_000L) { playingAt != 0L || firstPlayer.playerError != null || handed?.player?.playerError != null }
        onMain { assertNull(firstPlayer.playerError) }
        val lease = checkNotNull(handed)
        return onMain {
            assertNull(lease.player.playerError)
            lease.player.removeListener(started)
            Boundary(playingAt - endedAt, server.paths().size - asked, lease.player === firstPlayer, keptPlaying).also { pool.recycle(lease) }
        }
    }

    @Test
    fun anEpisodeWithAChosenSubtitleAndAudioRollsOnIntoTheNextAlreadyOnThem_adr_0343() {
        StreamFixtureServer(streamFixtureRoutes(instrumentation.context.assets)).use { server ->
            fun chosen(token: Int) = server.episode(token).copy(
                subtitles = listOf(MediaTrack("${server.base}/subtitles/en.vtt", "English"), MediaTrack("${server.base}/subtitles/en.vtt", "Signs")),
                audioTracks = listOf(MediaTrack("${server.base}/hls/audio", "Japanese"), MediaTrack("${server.base}/hls/audio", "English")),
            )
            val next = chosen(2)
            val reports = mutableListOf<String>()
            var onSecond = false
            val first = onMain {
                pool.acquire(chosen(1), loop = false).also { lease ->
                    val player = lease.player
                    player.chooseTracks(PlaybackTrackChoice(subtitle = PlaybackTrackChoice.Subtitle.Labelled("Signs"), audioLabel = "English"))
                    player.addListener(object : Player.Listener {
                        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                            onSecond = onSecond || reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
                        }

                        override fun onTracksChanged(tracks: Tracks) {
                            if (onSecond && !tracks.isEmpty) reports += player.chosenLabels()
                        }
                    })
                    pool.queueNext(lease, next, rollsOn = true)
                    player.play()
                }
            }
            awaitOnMain(timeoutMs = 30_000L) { reports.isNotEmpty() || first.player.playerError != null }
            val claimed = onMain {
                assertNull(first.player.playerError)
                pool.recycle(first)
                pool.acquire(next, loop = false)
            }
            awaitOnMain { claimed.player.currentPosition >= 1_000L || claimed.player.playerError != null }
            onMain {
                assertNull(claimed.player.playerError)
                reports += claimed.player.chosenLabels()
                Log.i(DEVICE_LOG_TAG, "rolled on with chosen tracks: same_player=${claimed === first} reports=$reports")
                assertTrue(claimed === first)
                assertEquals(reports.toString(), listOf("Signs/English"), reports.distinct())
                pool.recycle(claimed)
            }
        }
    }

    @Test
    fun aRolledOnEpisodeShowsItsOwnInStreamSubtitlesAndNeverTheLastOnesCue_adr_0224() {
        StreamFixtureServer(streamFixtureRoutes(instrumentation.context.assets) + inStreamEpisodes()).use { server ->
            fun inStream(name: String) =
                VideoPlaybackRequest("${server.base}/$name/master.m3u8", STREAM_FIXTURE_HEADERS, mime = "application/vnd.apple.mpegurl", cache = false)
            val next = inStream("ep2")
            val shown = mutableListOf<String>()
            var onSecond = false
            val first = onMain {
                pool.acquire(inStream("ep1"), loop = false).also { lease ->
                    val player = lease.player
                    player.chooseTracks(PlaybackTrackChoice(subtitle = PlaybackTrackChoice.Subtitle.Labelled("English")))
                    player.addListener(object : Player.Listener {
                        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                            onSecond = onSecond || reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
                        }

                        override fun onCues(cueGroup: CueGroup) {
                            shown += (if (onSecond) "second:" else "first:") + cueGroup.cues.joinToString { it.text.toString() }
                        }
                    })
                    pool.queueNext(lease, next, rollsOn = true)
                    player.play()
                }
            }
            awaitOnMain(timeoutMs = 30_000L) { onSecond || first.player.playerError != null }
            val claimed = onMain {
                assertNull(first.player.playerError)
                pool.recycle(first)
                pool.acquire(next, loop = false)
            }
            awaitOnMain { claimed.player.currentPosition >= 2_500L || claimed.player.playerError != null }
            val between = onMain { claimed.player.currentCues.cues.joinToString { it.text.toString() } }
            awaitOnMain { claimed.player.currentPosition >= 3_700L || claimed.player.playerError != null }
            onMain {
                assertNull(claimed.player.playerError)
                val own = claimed.player.currentCues.cues.joinToString { it.text.toString() }
                Log.i(DEVICE_LOG_TAG, "in-stream cues across the roll-on: $shown; at 2.5 s '$between'; at 3.7 s '$own'")
                assertTrue(claimed === first)
                assertTrue("the last episode's cue was never up: $shown", "first:one" in shown)
                assertEquals(shown.toString(), "", between)
                assertEquals(shown.toString(), "two", own)
                pool.recycle(claimed)
            }
        }
    }

    private fun inStreamEpisodes(): Map<String, FixtureRoute> = mapOf("ep1" to ("00:00:01.000 --> 00:00:10.000" to "one"), "ep2" to ("00:00:01.500 --> 00:00:03.000" to "two"))
        .flatMap { (name, cue) ->
            listOf(
                "/$name/master.m3u8" to textRoute(
                    "#EXTM3U\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"English\",LANGUAGE=\"en\",DEFAULT=NO,AUTOSELECT=YES,URI=\"subs.m3u8\"\n" +
                        "#EXT-X-STREAM-INF:BANDWIDTH=60000,RESOLUTION=160x90,SUBTITLES=\"subs\"\n/hls/video.m3u8\n",
                ),
                "/$name/subs.m3u8" to textRoute(
                    "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n" +
                        "#EXTINF:2.000000,\ns0.vtt\n#EXTINF:2.000000,\ns1.vtt\n#EXT-X-ENDLIST\n",
                ),
                "/$name/s0.vtt" to textRoute("WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:126000,LOCAL:00:00:00.000\n\n"),
                "/$name/s1.vtt" to textRoute("WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:306000,LOCAL:00:00:00.000\n\n${cue.first}\n${cue.second}\n"),
            )
        }.toMap()

    private fun textRoute(text: String) = FixtureRoute.Body(text.toByteArray())

    private fun Player.chosenLabels() = playbackTracks().let { tracks ->
        "${tracks.subtitles.firstOrNull { it.selected }?.label}/${tracks.audio.firstOrNull { it.selected }?.label}"
    }

    private fun StreamFixtureServer.episode(token: Int) =
        VideoPlaybackRequest("$base/episode?token=$token", STREAM_FIXTURE_HEADERS, mime = "application/vnd.apple.mpegurl", cache = false)

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return requireNotNull(result).getOrThrow()
    }

    private fun awaitOnMain(timeoutMs: Long = 15_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!onMain(condition)) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for the player" }
            Thread.sleep(20L)
        }
    }

    private companion object {
        const val DEVICE_LOG_TAG = "EpisodeHandoffDevice"
        const val RUNS = 1
    }
}
