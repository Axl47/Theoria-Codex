@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.MediaNetworkOwner
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.domain.model.MediaTrack
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = VideoStreamPlaybackTest.Unmetered::class)
class VideoStreamPlaybackTest {
    class Unmetered : android.app.Application(), MediaNetworkOwner {
        override val mediaNetworkMetered = false
    }

    private val application = RuntimeEnvironment.getApplication()
    private val server = StreamFixtureServer(
        streamFixtureRoutes(application.assets) + mapOf(
            "/main.wav" to FixtureRoute.Body(wav(channels = 1)),
            "/ja.wav" to FixtureRoute.Body(wav(channels = 1)),
            "/en.wav" to FixtureRoute.Body(wav(channels = 2)),
            "/bad.mpd" to FixtureRoute.Body("4f2a9c0e17".toByteArray()),
            "/subtitles/page" to FixtureRoute.Body("<html><body>Not found</body></html>".toByteArray()),
        ),
    )
    private val infrastructure = VideoPlaybackInfrastructure(application)
    private val pool = infrastructure.viewerVideoPlayerPool

    @After fun stopServer() = server.close()

    @Test fun `the mime wins over the address, which decides without one, and only a progressive web file is cached`() {
        fun source(request: VideoPlaybackRequest) = infrastructure.bind(request).run { mediaSourceFactory.createMediaSource(mediaItem) }
        fun cacheKey(request: VideoPlaybackRequest) = infrastructure.bind(request).mediaItem.localConfiguration?.customCacheKey

        assertTrue(source(request("https://cdn.test/hls/master.m3u8?token=a.mp4")) is HlsMediaSource)
        assertTrue(source(request("https://cdn.test/stream", mime = "application/vnd.apple.mpegurl")) is HlsMediaSource)
        assertTrue(source(request("https://cdn.test/manifest.mpd")) is DashMediaSource)
        assertTrue(source(request("https://cdn.test/clip.m3u8", mime = "video/mp4")) is ProgressiveMediaSource)
        assertTrue(source(request("https://cdn.test/stream")) is ProgressiveMediaSource)
        assertTrue(source(request("https://cdn.test/live.isml/manifest")) is ProgressiveMediaSource)
        assertTrue(source(request("https://cdn.test/live", mime = "application/vnd.ms-sstr+xml")) is ProgressiveMediaSource)
        assertTrue(source(request("rtsp://cam.test/stream", mime = "application/x-rtsp")) is ProgressiveMediaSource)
        val loopback = request("http://127.0.0.1:8341/clip.mp4", mime = "video/mp4")
        assertEquals("http://127.0.0.1:8341/clip.mp4", infrastructure.bind(loopback).mediaItem.localConfiguration?.uri.toString())
        assertEquals(videoCacheKey(loopback.location, loopback.headers), cacheKey(loopback))
        val post = request("https://cdn.test/clip", mime = "video/webm")
        assertTrue(source(post) is ProgressiveMediaSource)
        assertEquals(videoCacheKey(post.location, post.headers), cacheKey(post.copy(subtitles = listOf(MediaTrack("https://cdn.test/a.vtt", "A")))))
        assertNull(cacheKey(request("https://cdn.test/master.m3u8")))
        assertNull(cacheKey(request("https://cdn.test/clip.mp4", cache = false)))
        assertEquals(
            listOf(true, true, false, false),
            listOf(post, request("/data/clip.mp4"), request("https://cdn.test/master.m3u8"), request("https://cdn.test/clip.mp4", cache = false))
                .map { it.readsAheadFreely() },
        )
    }

    @Test fun `scrub previews come only from single-file videos that read ahead freely (ADR 0176)`() {
        assertEquals(
            listOf(true, true, false, false, false),
            listOf(
                request("https://cdn.test/clip", mime = "video/webm"), request("/data/clip.mp4"), request("/data/episode.m3u8"),
                request("https://cdn.test/master.m3u8"), request("https://cdn.test/clip.mp4", cache = false),
            ).map { it.previewsScrubFrames() },
        )
    }

    @Test fun `the fixture server refuses a request without the stream headers, answers 404 to an unknown path and serves a byte range (ADR 0109)`() {
        val client = okhttp3.OkHttpClient()
        fun get(path: String, headers: Map<String, String>, range: String? = null) = client.newCall(
            okhttp3.Request.Builder().url("${server.base}$path")
                .apply { headers.forEach { (name, value) -> header(name, value) } }
                .apply { range?.let { header("Range", it) } }
                .build(),
        ).execute().use { it.code to it.body.bytes().size }

        assertEquals(403 to 0, get("/hls/master.m3u8", emptyMap()))
        assertEquals(403 to 0, get("/hls/master.m3u8", STREAM_FIXTURE_HEADERS.mapValues { "wrong" }))
        assertEquals(404 to 0, get("/hls/missing", STREAM_FIXTURE_HEADERS))
        assertEquals(403 to 0, get("/hls/missing", emptyMap()))
        assertEquals(206 to 10, get("/hls/video0.ts", STREAM_FIXTURE_HEADERS, "bytes=0-9"))
        assertEquals(206 to 5, get("/hls/video0.ts", STREAM_FIXTURE_HEADERS, "bytes=100-104"))
        assertEquals(
            listOf(
                StreamFixtureServer.Request("/hls/master.m3u8", authorised = false),
                StreamFixtureServer.Request("/hls/master.m3u8", authorised = false),
                StreamFixtureServer.Request("/hls/missing", authorised = true),
                StreamFixtureServer.Request("/hls/missing", authorised = false),
                StreamFixtureServer.Request("/hls/video0.ts", authorised = true),
                StreamFixtureServer.Request("/hls/video0.ts", authorised = true),
            ),
            server.requests.toList(),
        )
    }

    @Test fun `an HLS episode sends its headers with every request it causes, across a redirect and relative addresses`() {
        val lease = pool.acquire(
            VideoPlaybackRequest(
                location = "${server.base}/episode?token=1",
                headers = STREAM_FIXTURE_HEADERS,
                mime = "application/vnd.apple.mpegurl",
                subtitles = listOf(MediaTrack("${server.base}/subtitles/en.vtt", "English")),
                audioTracks = listOf(MediaTrack("${server.base}/hls/audio", "Japanese")),
                cache = false,
            ),
        )
        val player = lease.player
        until { player.playbackTracks().subtitles.isNotEmpty() && "/hls/audio0.ts" in server.paths() && "/hls/video0.ts" in server.paths() }
        player.selectSubtitle(player.playbackTracks().subtitles.single().id)
        until { "/subtitles/en.vtt" in server.paths() }

        assertNull(player.playerError)
        val expected = listOf(
            "/episode", "/hls/master.m3u8", "/hls/video.m3u8", "/hls/key.bin", "/hls/video0.ts",
            "/hls/audio", "/hls/audio0.ts", "/subtitles/en.vtt",
        )
        assertTrue(server.paths().toString(), server.paths().containsAll(expected))
        assertTrue(server.requests.toString(), server.requests.all { it.authorised })
        assertEquals(0L, runBlocking { infrastructure.disposableCacheBytes() })
        pool.recycle(lease)
    }

    @Test fun `an episode outside the cache never writes to it, while a post still does`() {
        val episode = pool.acquire(VideoPlaybackRequest("${server.base}/ja.wav", STREAM_FIXTURE_HEADERS, cache = false), loop = false)
        until { episode.player.playbackState == Player.STATE_READY && !episode.player.isLoading }
        assertEquals(0L, runBlocking { infrastructure.disposableCacheBytes() })
        pool.recycle(episode)

        val post = pool.acquire(VideoPlaybackRequest("${server.base}/main.wav", STREAM_FIXTURE_HEADERS), loop = false)
        until { post.player.playbackState == Player.STATE_READY && !post.player.isLoading }
        assertTrue(runBlocking { infrastructure.disposableCacheBytes() } > 0L)
        pool.recycle(post)
    }

    @Test fun `separate audio is merged with its labels, the first plays, and another can be chosen by a lasting id`() {
        val lease = pool.acquire(
            VideoPlaybackRequest(
                "${server.base}/main.wav", STREAM_FIXTURE_HEADERS, cache = false,
                audioTracks = listOf(MediaTrack("${server.base}/ja.wav", "Japanese"), MediaTrack("${server.base}/en.wav", "English")),
            ),
        )
        val player = lease.player
        until { player.playbackTracks().audio.any { it.label == "Japanese" && it.selected } }
        val tracks = player.playbackTracks().audio

        assertEquals(listOf("Track 1", "Japanese", "English"), tracks.map { it.label })
        player.selectAudio(tracks.single { it.label == "English" }.id)
        until { player.playbackTracks().audio.single { it.selected }.label == "English" }
        assertEquals(tracks.map { it.id }, player.playbackTracks().audio.map { it.id })
        player.selectAudio("gone/0")
        until { player.playbackTracks().audio.single { it.selected }.label == "English" }
        pool.recycle(lease)
    }

    @Test fun `an id without a track index chooses nothing, though it names a track group`() {
        val lease = pool.acquire(VideoPlaybackRequest("${server.base}/main.wav", STREAM_FIXTURE_HEADERS, cache = false))
        until { lease.player.playbackState == Player.STATE_READY }
        lease.player.selectAudio("0")

        assertTrue(lease.player.trackSelectionParameters.overrides.isEmpty())
        pool.recycle(lease)
    }

    @Test fun `subtitles stay off and unloaded until chosen, a stale id changes nothing, and null turns them off`() {
        val cues = mutableListOf<String>()
        val lease = pool.acquire(
            VideoPlaybackRequest(
                "${server.base}/main.wav", STREAM_FIXTURE_HEADERS, cache = false,
                subtitles = listOf(MediaTrack("${server.base}/subtitles/en.vtt", "English"), MediaTrack("${server.base}/subtitles/signs.vtt", "Signs")),
            ),
        )
        val player = lease.player
        until { player.playbackTracks().subtitles.size == 2 && player.playbackState == Player.STATE_READY }

        assertEquals(listOf("English" to false, "Signs" to false), player.playbackTracks().subtitles.map { it.label to it.selected })
        assertTrue(server.paths().none { it.startsWith("/subtitles/") })
        player.selectSubtitle(player.playbackTracks().subtitles.single { it.label == "Signs" }.id)
        until { player.playbackTracks().subtitles.single { it.label == "Signs" }.selected }
        player.addListener(object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) { cueGroup.cues.mapNotNullTo(cues) { it.text?.toString() } }
        })
        player.play()
        until { "Sniffed cue" in cues }
        player.scrubTo(1_000L)
        until { player.playbackTracks().subtitles.none { it.selected } }
        player.endScrub()
        until { player.playbackTracks().subtitles.single { it.label == "Signs" }.selected }
        player.selectSubtitle("gone/0")
        assertTrue(player.playbackTracks().subtitles.single { it.label == "Signs" }.selected)
        player.selectSubtitle(null)
        until { player.playbackTracks().subtitles.none { it.selected } }
        assertTrue(server.paths().none { it == "/subtitles/en.vtt" })
        pool.recycle(lease)
    }

    @Test fun `a dead or unreadable subtitle leaves the video playing`() {
        val lease = pool.acquire(
            VideoPlaybackRequest(
                "${server.base}/main.wav", STREAM_FIXTURE_HEADERS, cache = false,
                subtitles = listOf(MediaTrack("${server.base}/subtitles/missing.vtt", "Dead"), MediaTrack("${server.base}/subtitles/page", "Page")),
            ),
        )
        val player = lease.player
        until { player.playbackTracks().subtitles.size == 2 }
        player.selectSubtitle(player.playbackTracks().subtitles.single { it.label == "Dead" }.id)
        player.play()
        until { "/subtitles/missing.vtt" in server.paths() && player.currentPosition > 300L }
        player.selectSubtitle(player.playbackTracks().subtitles.single { it.label == "Page" }.id)
        until { "/subtitles/page" in server.paths() && player.currentPosition > 900L }

        assertNull(player.playerError)
        pool.recycle(lease)
    }

    @Test fun `a malformed manifest or an RTSP stream fails as an ordinary player error`() {
        val lease = pool.acquire(VideoPlaybackRequest("${server.base}/bad.mpd", STREAM_FIXTURE_HEADERS, cache = false))
        until { lease.player.playerError != null }

        assertEquals(PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED, lease.player.playerError?.errorCode)
        pool.recycle(lease)
        val rtsp = pool.acquire(VideoPlaybackRequest("rtsp://127.0.0.1:1/stream", emptyMap(), mime = "application/x-rtsp", cache = false))
        until { rtsp.player.playerError != null }
        pool.recycle(rtsp)
    }

    @Test fun `prefetch skips a manifest and an uncached stream without a request, and still warms a post`() = runBlocking {
        val manifest = VideoPlaybackRequest("${server.base}/hls/master.m3u8", STREAM_FIXTURE_HEADERS)
        val uncached = VideoPlaybackRequest("${server.base}/main.wav", STREAM_FIXTURE_HEADERS, cache = false)

        assertEquals(ViewerPrefetchOutcome.SKIPPED, infrastructure.prefetch(manifest).outcome)
        assertEquals(ViewerPrefetchOutcome.SKIPPED, infrastructure.prefetch(uncached).outcome)
        assertTrue(server.paths().isEmpty())
        assertEquals(ViewerPrefetchOutcome.WARMED, infrastructure.prefetch(uncached.copy(cache = true)).outcome)
    }

    @Test fun `a prefetched post plays from the bytes prefetch cached, without asking the server again`() {
        val post = VideoPlaybackRequest("${server.base}/main.wav", STREAM_FIXTURE_HEADERS)
        assertEquals(ViewerPrefetchOutcome.WARMED, runBlocking { infrastructure.prefetch(post) }.outcome)
        val prefetchRequests = server.paths()

        val lease = pool.acquire(post)
        until { lease.player.playbackState == Player.STATE_READY }
        assertEquals(prefetchRequests, server.paths())
        pool.recycle(lease)
    }

    @Test fun `a post prefetched only in part plays its cached start and asks the server only for the rest (ADR 0170)`() {
        val post = VideoPlaybackRequest("${server.base}/main.wav", STREAM_FIXTURE_HEADERS)
        val prefetched = runBlocking { infrastructure.prefetch(post, maxBytes = PARTIAL_PREFETCH_BYTES) }
        assertEquals(ViewerPrefetchOutcome.WARMED, prefetched.outcome)
        assertTrue(prefetched.bytesCached in 1L..PARTIAL_PREFETCH_BYTES)
        val prefetchRequests = server.ranges.size

        val lease = pool.acquire(post)
        until { lease.player.playbackState == Player.STATE_READY && lease.player.totalBufferedDuration >= lease.player.duration }
        val starts = server.ranges.drop(prefetchRequests).map { range ->
            checkNotNull(range?.let { Regex("bytes=(\\d+)-").find(it) }) { "Playback asked for $range" }.groupValues[1].toLong()
        }

        assertEquals(prefetched.bytesCached, starts.minOrNull())
        pool.recycle(lease)
    }

    @Test fun `a repeating post starts over on its own, without buffering or asking the server again (ADR 0281)`() {
        val lease = pool.acquire(VideoPlaybackRequest("${server.base}/main.wav", STREAM_FIXTURE_HEADERS), loop = true)
        val player = lease.player
        until { player.playbackState == Player.STATE_READY }
        val requests = server.paths()
        until { player.totalBufferedDuration >= 3 * player.duration }
        val states = mutableListOf<Int>()
        var repeats = 0
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) { states += playbackState }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) repeats += 1
            }
        })
        player.play()
        until { repeats >= 2 }

        assertEquals(emptyList<Int>(), states)
        assertEquals(requests, server.paths())
        pool.recycle(lease)
    }

    private fun request(
        location: String,
        mime: String? = null,
        cache: Boolean = true,
        subtitles: List<MediaTrack> = emptyList(),
    ) = VideoPlaybackRequest(location, emptyMap(), mime = mime, subtitles = subtitles, cache = cache)

    private fun until(condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out; requests: ${server.paths()}" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            Thread.sleep(2)
        }
    }
}

private const val PARTIAL_PREFETCH_BYTES = 8_192L

private fun wav(channels: Int, sampleRate: Int = 8_000): ByteArray {
    val dataBytes = 2 * sampleRate * channels * 2
    return ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVEfmt ".toByteArray()).putInt(16)
        putShort(1).putShort(channels.toShort()).putInt(sampleRate).putInt(sampleRate * channels * 2)
        putShort((channels * 2).toShort()).putShort(16)
        put("data".toByteArray()).putInt(dataBytes)
    }.array()
}
