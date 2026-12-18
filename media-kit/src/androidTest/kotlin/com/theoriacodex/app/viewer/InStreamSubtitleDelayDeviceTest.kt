package com.theoriacodex.app.viewer

import android.util.Log
import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InStreamSubtitleDelayDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun aSeekShowsInStreamCuesOnTimeWithoutDelayAndTheDelayLaterWithOne_adr_0224() {
        playFixture { player, shown ->
            seekAndPlay(player, 10_000L)
            awaitCue(player, shown, "English 10.5")
            assertShownAt(shown, "English 10.5", 10_500L)
        }
        playFixture { player, shown ->
            onMain { player.setSubtitleDelay(3_000L) }
            seekAndPlay(player, 10_000L)
            awaitCue(player, shown, "English 07.5")
            assertShownAt(shown, "English 07.5", 10_500L)
            awaitCue(player, shown, "English 08.5")
            assertShownAt(shown, "English 08.5", 11_500L)
        }
    }

    @Test
    fun aNegativeDelayLargerThanTheBufferedVideoShowsCuesEarlyAfterASeek_adr_0224() {
        playFixture(videoSegmentDelayMs = 1_000L) { player, shown ->
            onMain { player.setSubtitleDelay(-12_000L) }
            seekAndPlay(player, 2_000L)
            awaitCue(player, shown, "English 14.5")
            assertShownAt(shown, "English 14.5", 2_500L)
        }
    }

    @Test
    fun aDelayChangeDuringPlaybackReloadsInStreamCuesFromTheShiftedTime_adr_0224() {
        playFixture { player, shown ->
            seekAndPlay(player, 10_000L)
            awaitOnMain { player.currentPosition >= 11_000L || player.playerError != null }
            onMain { player.setSubtitleDelay(3_000L) }
            awaitCue(player, shown, "English 08.5")
            assertShownAt(shown, "English 08.5", 11_500L)
        }
    }

    @Test
    fun aNegativeDelayPlaysAcrossAnHlsDiscontinuityWithoutStallingTheVideo_adr_0224() {
        playFixture(master = "master-disc.m3u8") { player, shown ->
            val stalls = CopyOnWriteArrayList<Long>()
            val listener = object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_BUFFERING) stalls += player.currentPosition
                }
            }
            onMain {
                player.addListener(listener)
                player.setSubtitleDelay(-6_000L)
                player.play()
            }
            try {
                awaitCue(player, shown, "English 16.5", timeoutMs = 30_000L)
                assertShownAt(shown, "English 16.5", 10_500L)
                assertTrue("stalled at $stalls", stalls.isEmpty())
            } finally {
                onMain { player.removeListener(listener) }
            }
        }
    }

    @Test
    fun aSeekKeepsALongCueThatBeganInTheSegmentBefore_adr_0224() {
        playFixture { player, shown ->
            onMain { player.selectSubtitle(player.playbackTracks().subtitles.single { it.label == "Lyrics" }.id) }
            seekAndPlay(player, 8_500L)
            awaitCue(player, shown, "Lyrics 07.2")
            assertShownAt(shown, "Lyrics 07.2", 8_500L)
        }
    }

    @Test
    fun aSeekUnderADelayKeepsALongCueThatBeganInTheSegmentBefore_adr_0224() {
        playFixture { player, shown ->
            onMain {
                player.setSubtitleDelay(3_000L)
                player.selectSubtitle(player.playbackTracks().subtitles.single { it.label == "Lyrics" }.id)
            }
            seekAndPlay(player, 11_500L)
            awaitCue(player, shown, "Lyrics 07.2")
            assertShownAt(shown, "Lyrics 07.2", 11_500L)
        }
    }

    @Test
    fun aDashSeekUnderADelayShowsTheCueThatBeganWithinIt_adr_0224() {
        playFixture(master = "master.mpd") { player, shown ->
            onMain { player.setSubtitleDelay(3_000L) }
            seekAndPlay(player, 10_000L)
            awaitCue(player, shown, "English 07.5")
            assertShownAt(shown, "English 07.5", 10_500L)
        }
    }

    @Test
    fun aDashNegativeDelayLargerThanTheBufferedVideoShowsCuesEarlyAfterASeek_adr_0224() {
        playFixture(master = "master.mpd", videoSegmentDelayMs = 1_000L) { player, shown ->
            onMain { player.setSubtitleDelay(-12_000L) }
            seekAndPlay(player, 2_000L)
            awaitCue(player, shown, "English 14.5")
            assertShownAt(shown, "English 14.5", 2_500L)
        }
    }

    @Test
    fun aDashSeekKeepsALongCueThatBeganInTheSegmentBefore_adr_0224() {
        playFixture(master = "master.mpd") { player, shown ->
            onMain { player.selectSubtitle(player.playbackTracks().subtitles.single { it.label == "Lyrics" }.id) }
            seekAndPlay(player, 8_500L)
            awaitCue(player, shown, "Lyrics 07.2")
            assertShownAt(shown, "Lyrics 07.2", 8_500L)
        }
    }

    @Test
    fun aSubtitleSwitchUnderADelayStartsTheNewTrackTheDelayBehindPlayback_adr_0224() {
        playFixture { player, shown ->
            onMain { player.setSubtitleDelay(3_000L) }
            seekAndPlay(player, 10_000L)
            awaitOnMain { player.currentPosition >= 11_200L || player.playerError != null }
            onMain { player.selectSubtitle(player.playbackTracks().subtitles.single { it.label == "Signs" }.id) }
            awaitCue(player, shown, "Signs 09.0")
            assertShownAt(shown, "Signs 09.0", 12_000L)
        }
    }

    @Test
    fun anAudioSwitchUnderADelayKeepsTheSubtitlesWhereTheyWere_adr_0224() {
        playFixture { player, shown ->
            onMain { player.setSubtitleDelay(3_000L) }
            seekAndPlay(player, 10_000L)
            awaitCue(player, shown, "English 07.5")
            onMain { player.selectAudio(player.playbackTracks().audio.single { it.label == "English" }.id) }
            awaitCue(player, shown, "English 09.5")
            assertShownAt(shown, "English 09.5", 12_500L)
            onMain { assertEquals(listOf("English"), player.playbackTracks().audio.filter { it.selected }.map { it.label }) }
        }
    }

    @Test
    fun aPositiveDelayNeverStartsSubtitlesAcrossAnHlsDiscontinuityButShiftsWithinOne_adr_0224() {
        playFixture(master = "master-disc.m3u8", videoSegmentDelayMs = 500L) { player, shown ->
            onMain { player.setSubtitleDelay(3_000L) }
            seekAndPlay(player, 11_000L)
            awaitCue(player, shown, "English 11.5")
            assertShownAt(shown, "English 11.5", 14_500L)
            seekAndPlay(player, 15_000L)
            awaitCue(player, shown, "English 12.5")
            assertShownAt(shown, "English 12.5", 15_500L)
        }
    }

    @Test
    fun aDownloadedCopyShowsTheCueThatBeganWithinThePositiveDelayAfterASeek_adr_0224() {
        val root = File(instrumentation.targetContext.cacheDir, "subtitle-delay-fixture").apply { deleteRecursively(); mkdirs() }
        try {
            fixtureFiles().forEach { (name, bytes) -> File(root, name).writeBytes(bytes) }
            play(VideoPlaybackRequest(File(root, "master.m3u8").path, emptyMap(), HLS, cache = false)) { player, shown ->
                onMain { player.setSubtitleDelay(3_000L) }
                seekAndPlay(player, 10_000L)
                awaitCue(player, shown, "English 07.5")
                assertShownAt(shown, "English 07.5", 10_500L)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun playFixture(master: String = "master.m3u8", videoSegmentDelayMs: Long = 0L, check: (ExoPlayer, Map<String, Long>) -> Unit) {
        val routes = fixtureFiles().associate { (name, bytes) ->
            "/hls/$name" to if (videoSegmentDelayMs > 0L && name.startsWith("video") && !name.endsWith(".m3u8")) {
                FixtureRoute.Slow(bytes, videoSegmentDelayMs)
            } else {
                FixtureRoute.Body(bytes)
            }
        }
        StreamFixtureServer(routes).use { server ->
            val mimeType = if (master.endsWith(".mpd")) DASH else HLS
            play(VideoPlaybackRequest("${server.base}/hls/$master", STREAM_FIXTURE_HEADERS, mimeType, cache = false), check)
        }
    }

    private fun play(request: VideoPlaybackRequest, check: (ExoPlayer, Map<String, Long>) -> Unit) {
        val shown = ConcurrentHashMap<String, Long>()
        lateinit var player: ExoPlayer
        val listener = object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) {
                cueGroup.cues.mapNotNull { it.text?.toString() }.forEach { shown.putIfAbsent(it, player.currentPosition) }
            }
        }
        val lease = onMain {
            deviceTestInfrastructure.viewerVideoPlayerPool.acquire(request, loop = false).also {
                player = it.player
                it.player.addListener(listener)
            }
        }
        try {
            awaitOnMain { player.playbackState == Player.STATE_READY || player.playerError != null }
            onMain {
                assertNull(player.playerError)
                player.selectSubtitle(player.playbackTracks().subtitles.single { it.label == "English" }.id)
            }
            check(player, shown)
            Log.i(DEVICE_LOG_TAG, "cues shown at $shown")
            onMain { assertNull(player.playerError) }
        } finally {
            onMain {
                player.removeListener(listener)
                deviceTestInfrastructure.viewerVideoPlayerPool.recycle(lease)
            }
        }
    }

    private fun seekAndPlay(player: ExoPlayer, positionMs: Long) {
        onMain {
            player.seekTo(positionMs)
            player.play()
        }
    }

    private fun awaitCue(player: ExoPlayer, shown: Map<String, Long>, cue: String, timeoutMs: Long = 15_000L) =
        awaitOnMain(timeoutMs, describe = { "for $cue at ${player.currentPosition}; shown $shown" }) { cue in shown || player.playerError != null }

    private fun assertShownAt(shown: Map<String, Long>, cue: String, expectedMs: Long) {
        val atMs = shown.getValue(cue)
        assertTrue("$cue shown at $atMs, expected about $expectedMs; shown $shown", atMs in expectedMs - CUE_EARLY_MS..expectedMs + CUE_LATE_MS)
    }

    private fun fixtureFiles(): List<Pair<String, ByteArray>> {
        val assets = instrumentation.context.assets
        return requireNotNull(assets.list(FIXTURE)).map { name -> name to assets.open("$FIXTURE/$name").use { it.readBytes() } }
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return requireNotNull(result).getOrThrow()
    }

    private fun awaitOnMain(timeoutMs: Long = 15_000L, describe: () -> String = { "" }, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!onMain(condition)) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting ${onMain(describe)}".trim() }
            Thread.sleep(20L)
        }
    }

    private companion object {
        const val DEVICE_LOG_TAG = "SubtitleTuningDevice"
        const val FIXTURE = "subtitle-delay-fixture"
        const val HLS = "application/vnd.apple.mpegurl"
        const val DASH = "application/dash+xml"
        const val CUE_EARLY_MS = 350L
        const val CUE_LATE_MS = 600L
    }
}
