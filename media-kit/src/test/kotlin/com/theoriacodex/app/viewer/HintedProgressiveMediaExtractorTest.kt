@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.FileTypes
import androidx.media3.common.Player
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import com.theoriacodex.data.repository.FirstPageStore
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoVariant
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class HintedProgressiveMediaExtractorTest {
    private val application = RuntimeEnvironment.getApplication()
    private val movie = application.assets.open("mp4-fixture/trailing-moov.mov").use { it.readBytes() }

    @Test
    fun `known MP4 and QuickTime MIME selects Mp4Extractor without creating fallback extractors (ADR 0268)`() {
        listOf("video/mp4", "video/quicktime", "video/x-m4v").forEach { mime ->
            var fallbackUsed = false
            val extractor = HintedProgressiveMediaExtractor(
                hintedMimeType = mime,
                fallbackFactory = {
                    fallbackUsed = true
                    DefaultExtractorsFactory()
                },
            )
            extractor.init(
                dataReader = ByteArrayReader(movie),
                uri = Uri.parse("https://cdn.example/clip?id=42"),
                responseHeaders = emptyMap(),
                position = 0L,
                length = movie.size.toLong(),
                output = NoOpExtractorOutput,
            )
            assertFalse("Fallback factory should not run for $mime", fallbackUsed)
            assertEquals("Mp4Extractor", extractor.underlyingImplementationName)
            extractor.release()
        }
    }

    @Test
    fun `fragmented MP4 with MP4 hint selects FragmentedMp4Extractor without fallback and reads tracks (ADR 0268)`() {
        val fmp4Dir = File("src/androidTest/assets/fmp4-fixture")
        val fmp4 = File(fmp4Dir, "init.mp4").readBytes() + File(fmp4Dir, "s0.m4s").readBytes()
        var fallbackUsed = false
        val output = RecordingExtractorOutput()
        val extractor = HintedProgressiveMediaExtractor(
            hintedMimeType = "video/mp4",
            fallbackFactory = {
                fallbackUsed = true
                DefaultExtractorsFactory()
            },
        )
        extractor.init(
            dataReader = ByteArrayReader(fmp4),
            uri = Uri.parse("https://cdn.example/fmp4?id=1"),
            responseHeaders = emptyMap(),
            position = 0L,
            length = fmp4.size.toLong(),
            output = output,
        )
        assertFalse(fallbackUsed)
        assertEquals("FragmentedMp4Extractor", extractor.underlyingImplementationName)
        val positionHolder = PositionHolder()
        var steps = 0
        while (!output.ended && steps < 64) {
            if (extractor.read(positionHolder) != Extractor.RESULT_CONTINUE) break
            steps += 1
        }
        assertTrue(output.ended)
        assertTrue(output.trackIds.isNotEmpty())
        assertTrue(extractor.currentInputPosition > 0L)
        extractor.release()
    }

    @Test
    fun `known WebM MIME selects MatroskaExtractor without creating fallback extractors (ADR 0268)`() {
        var fallbackUsed = false
        val webmHeader = byteArrayOf(
            0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(),
            0x9F.toByte(), 0x42, 0x86.toByte(), 0x81.toByte(), 0x01,
            0x42, 0xF7.toByte(), 0x81.toByte(), 0x01,
            0x42, 0xF2.toByte(), 0x81.toByte(), 0x04,
            0x42, 0xF3.toByte(), 0x81.toByte(), 0x08,
            0x42, 0x82.toByte(), 0x84.toByte(), 'w'.code.toByte(), 'e'.code.toByte(), 'b'.code.toByte(), 'm'.code.toByte(),
            0x42, 0x87.toByte(), 0x81.toByte(), 0x02,
            0x42, 0x85.toByte(), 0x81.toByte(), 0x02,
            0x18, 0x53, 0x80.toByte(), 0x67,
        )
        val extractor = HintedProgressiveMediaExtractor(
            hintedMimeType = "video/webm",
            fallbackFactory = {
                fallbackUsed = true
                DefaultExtractorsFactory()
            },
        )
        extractor.init(
            dataReader = ByteArrayReader(webmHeader),
            uri = Uri.parse("https://cdn.example/clip?id=99"),
            responseHeaders = emptyMap(),
            position = 0L,
            length = webmHeader.size.toLong(),
            output = NoOpExtractorOutput,
        )
        assertFalse(fallbackUsed)
        assertEquals("MatroskaExtractor", extractor.underlyingImplementationName)
        extractor.release()
    }

    @Test
    fun `mislabelled MIME falls back to DefaultExtractorsFactory from byte zero and reads samples (ADR 0268)`() {
        var fallbackUsed = false
        val wavBytes = tinyWav()
        val output = RecordingExtractorOutput()
        val extractor = HintedProgressiveMediaExtractor(
            hintedMimeType = "video/mp4",
            fallbackFactory = {
                fallbackUsed = true
                DefaultExtractorsFactory()
            },
        )
        extractor.init(
            dataReader = ByteArrayReader(wavBytes),
            uri = Uri.parse("https://cdn.example/clip?id=7"),
            responseHeaders = emptyMap(),
            position = 0L,
            length = wavBytes.size.toLong(),
            output = output,
        )
        assertTrue(fallbackUsed)
        assertEquals("WavExtractor", extractor.underlyingImplementationName)
        assertEquals(0L, extractor.currentInputPosition)
        val positionHolder = PositionHolder()
        var result = Extractor.RESULT_CONTINUE
        var steps = 0
        while (result == Extractor.RESULT_CONTINUE && steps < 32) {
            result = extractor.read(positionHolder)
            steps += 1
        }
        assertTrue(output.ended)
        assertTrue(output.trackIds.isNotEmpty())
        assertTrue(extractor.currentInputPosition > 0L)
        extractor.release()
    }

    @Test
    fun `unrecognized HTML body with MP4 hint still fails cleanly without duplicate extractor names (ADR 0268)`() {
        val html = "<html><body>Not found</body></html>".toByteArray()
        val extractor = HintedProgressiveMediaExtractor(hintedMimeType = "video/mp4")
        try {
            extractor.init(
                dataReader = ByteArrayReader(html),
                uri = Uri.parse("https://cdn.example/clip"),
                responseHeaders = emptyMap(),
                position = 0L,
                length = html.size.toLong(),
                output = NoOpExtractorOutput,
            )
            fail("Expected UnrecognizedInputFormatException")
        } catch (error: UnrecognizedInputFormatException) {
            val message = checkNotNull(error.message)
            val listed = message.substringAfter('(').substringBefore(')').split(", ")
            assertEquals(listed.distinct(), listed)
            assertTrue("Mp4Extractor" in listed)
        }
    }

    @Test
    fun `feed preview player pool normalizes MIME onto MediaItem with cache key and prepares progressive video (ADR 0268)`() {
        val server = StreamFixtureServer(mapOf("/video" to FixtureRoute.Body(movie)))
        val infrastructure = VideoPlaybackInfrastructure(application)
        val pool = infrastructure.feedPreviewPlayerPool
        try {
            val lease = pool.acquire(
                location = "${server.base}/video",
                headers = STREAM_FIXTURE_HEADERS,
                paced = false,
                mime = "VIDEO/MP4",
            )
            val player = lease.player
            assertEquals("video/mp4", player.currentMediaItem?.localConfiguration?.mimeType)
            assertEquals(
                videoCacheKey("${server.base}/video", STREAM_FIXTURE_HEADERS),
                player.currentMediaItem?.localConfiguration?.customCacheKey,
            )
            player.playWhenReady = true
            val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
            while (player.playbackState != Player.STATE_READY && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals(Player.STATE_READY, player.playbackState)
            pool.recycle(lease, retainBinding = false)
            pool.stopForViewer()
        } finally {
            server.close()
        }
    }

    @Test
    fun `adaptive feed MIME skips shared cache and routes through HlsMediaSource (ADR 0268)`() {
        val infrastructure = VideoPlaybackInfrastructure(application)
        val pool = infrastructure.feedPreviewPlayerPool
        val request = VideoPlaybackRequest(
            location = "https://cdn.example/stream?id=42",
            headers = STREAM_FIXTURE_HEADERS,
            mime = streamMimeType("application/vnd.apple.mpegurl"),
        )
        assertFalse(request.usesSharedCache())
        val bound = infrastructure.bind(request)
        assertTrue(bound.mediaSourceFactory.createMediaSource(bound.mediaItem) is HlsMediaSource)
        assertNull(bound.mediaItem.localConfiguration?.customCacheKey)
        assertEquals(StreamType.HLS, streamType(Uri.parse("https://cdn.example/live"), streamMimeType("application/x-mpegURL")))

        val lease = pool.acquire(
            location = request.location,
            headers = request.headers,
            paced = false,
            mime = "application/vnd.apple.mpegurl",
        )
        assertEquals("application/x-mpegURL", lease.player.currentMediaItem?.localConfiguration?.mimeType)
        assertNull(lease.player.currentMediaItem?.localConfiguration?.customCacheKey)
        pool.recycle(lease, retainBinding = false)
        pool.stopForViewer()
    }

    @Test
    fun `cached posts with legacy video mp4 label on HLS and DASH URLs route adaptively and skip shared cache (ADR 0268)`() = runBlocking {
        val snapshotFile = File.createTempFile("first-page-legacy-kvs-", ".json")
        try {
            val store = FirstPageStore(snapshotFile)
            val legacyHls = ImageRef(
                url = "https://cdn.example/get_file/47/preview.m3u8?token=1",
                localPath = null,
                mime = "video/mp4",
                videoVariants = listOf(VideoVariant("https://cdn.example/get_file/47/preview_360.m3u8/", height = 360)),
            )
            val encodedHls = ImageRef(
                url = "https://cdn.example/live%2Em3u8",
                localPath = null,
                mime = "video/mp4",
            )
            val ismHls = ImageRef(
                url = "https://cdn.example/live.ism/Manifest(format=m3u8-aapl)",
                localPath = null,
                mime = "video/mp4",
            )
            val legacyDash = ImageRef(
                url = "https://cdn.example/get_file/47/manifest.mpd/",
                localPath = null,
                mime = "video/mp4",
                videoVariants = listOf(VideoVariant("https://cdn.example/get_file/47/manifest%2Empd?token=2", height = 360)),
            )
            val ismDash = ImageRef(
                url = "https://cdn.example/live.ism/Manifest(format=mpd-time-csf)",
                localPath = null,
                mime = "video/mp4",
            )
            fun cachedKvsPost(id: String, video: ImageRef) = Post(
                id = PostId(SourceKey.RULE34VIDEO, id),
                preview = ImageRef("https://cdn.example/thumb/$id.jpg", null, "image/jpeg"),
                full = video,
                media = listOf(video),
                pageUrl = "https://cdn.example/video/$id/x/",
                width = 320,
                height = 180,
                canonicalTags = emptyList(),
                rawTags = emptyList(),
                authorName = null,
                createdAtEpochMs = null,
                isVideo = true,
            )
            store.save(
                "kvs-feed",
                listOf(
                    cachedKvsPost("hls", legacyHls),
                    cachedKvsPost("encoded-hls", encodedHls),
                    cachedKvsPost("ism-hls", ismHls),
                    cachedKvsPost("dash", legacyDash),
                    cachedKvsPost("ism-dash", ismDash),
                ),
            )
            val reloaded = store.load("kvs-feed")
            assertEquals(5, reloaded.size)

            val infrastructure = VideoPlaybackInfrastructure(application)
            val hlsRequests = listOf(
                checkNotNull(reloaded[0].media.first().feedPreviewPlayback(SourceKey.RULE34VIDEO, metered = false)),
                checkNotNull(reloaded[0].media.first().feedPreviewPlayback(SourceKey.RULE34VIDEO, metered = true)),
                checkNotNull(reloaded[1].media.first().feedPreviewPlayback(SourceKey.RULE34VIDEO, metered = false)),
                checkNotNull(reloaded[2].media.first().feedPreviewPlayback(SourceKey.RULE34VIDEO, metered = false)),
            )
            val dashRequests = listOf(
                checkNotNull(reloaded[3].media.first().feedPreviewPlayback(SourceKey.RULE34VIDEO, metered = false)),
                checkNotNull(reloaded[3].media.first().feedPreviewPlayback(SourceKey.RULE34VIDEO, metered = true)),
                checkNotNull(reloaded[4].media.first().feedPreviewPlayback(SourceKey.RULE34VIDEO, metered = false)),
            )

            hlsRequests.forEach { request ->
                assertEquals("application/x-mpegURL", request.mime)
                assertFalse(request.usesSharedCache())
                val bound = infrastructure.bind(request)
                assertTrue(bound.mediaSourceFactory.createMediaSource(bound.mediaItem) is HlsMediaSource)
                assertNull(bound.mediaItem.localConfiguration?.customCacheKey)
            }
            dashRequests.forEach { request ->
                assertEquals("application/dash+xml", request.mime)
                assertFalse(request.usesSharedCache())
                val bound = infrastructure.bind(request)
                assertTrue(bound.mediaSourceFactory.createMediaSource(bound.mediaItem) is DashMediaSource)
                assertNull(bound.mediaItem.localConfiguration?.customCacheKey)
            }
        } finally {
            snapshotFile.delete()
        }
    }

    @Test
    fun `hinted file type prefers MIME then response headers then URI (ADR 0268)`() {
        assertEquals(
            FileTypes.MP4,
            hintedProgressiveFileType("video/mp4", mapOf("Content-Type" to listOf("video/webm")), Uri.parse("https://cdn.example/x.mkv")),
        )
        assertEquals(
            FileTypes.MATROSKA,
            hintedProgressiveFileType(null, mapOf("Content-Type" to listOf("video/webm")), Uri.parse("https://cdn.example/x.mp4")),
        )
        assertEquals(
            FileTypes.MP4,
            hintedProgressiveFileType(null, emptyMap(), Uri.parse("https://cdn.example/x.mp4")),
        )
    }

    private class ByteArrayReader(private val bytes: ByteArray) : DataReader {
        private var offset = 0

        override fun read(buffer: ByteArray, offset: Int, readLength: Int): Int {
            if (this.offset >= bytes.size) return C.RESULT_END_OF_INPUT
            val count = minOf(readLength, bytes.size - this.offset)
            System.arraycopy(bytes, this.offset, buffer, offset, count)
            this.offset += count
            return count
        }
    }

    private class RecordingExtractorOutput : ExtractorOutput {
        val trackIds = mutableListOf<Int>()
        var ended = false

        override fun track(id: Int, type: Int): DiscardingTrackOutput {
            trackIds += id
            return DiscardingTrackOutput()
        }

        override fun endTracks() {
            ended = true
        }

        override fun seekMap(seekMap: SeekMap) = Unit
    }

    private object NoOpExtractorOutput : ExtractorOutput {
        override fun track(id: Int, type: Int) = DiscardingTrackOutput()

        override fun endTracks() = Unit

        override fun seekMap(seekMap: SeekMap) = Unit
    }

    private fun tinyWav(): ByteArray {
        val pcmBytes = 800
        val out = ByteBuffer.allocate(44 + pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray()).putInt(36 + pcmBytes).put("WAVE".toByteArray())
        out.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(8_000).putInt(16_000).putShort(2).putShort(16)
        out.put("data".toByteArray()).putInt(pcmBytes).put(ByteArray(pcmBytes))
        return out.array()
    }
}
