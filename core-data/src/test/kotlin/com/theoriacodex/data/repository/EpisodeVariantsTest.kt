package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoQuality
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import kotlin.time.Duration
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpisodeVariantsTest {
    @get:Rule val folder = TemporaryFolder()

    private val transport = FakeSeriesTransport()
    private val series = Series(SeriesId(SourceKey.parseOrThrow("custom_aniyomi_7"), "/anime/1"), "Title")

    @Test fun `the next variant is tried when the chosen one fails recognition, and the stream is skipped only when none passes (ADR 0290)`() = runTest {
        serve(variant(1080), variant(720), variant(480))
        transport.segment = { file, _ -> SEGMENT.takeUnless { file.readText() == "1080" } }

        save()

        assertEquals(listOf("1080", "720"), fetchedSegments())

        transport.requests.clear()
        transport.segment = { _, _ -> null }

        assertTrue(runCatching { save() }.exceptionOrNull() is ChapterUnavailable)
        assertEquals(listOf("1080", "720", "480"), fetchedSegments())
    }

    @Test fun `a variant the device cannot decode is never fetched (ADR 0290)`() = runTest {
        serve(variant(1080, codecs = "dvh1.05.06,mp4a.40.2"), variant(720, codecs = "avc1.64001f,mp4a.40.2"))
        transport.decodable = { codecs -> codecs?.startsWith("dvh1") != true }

        save()

        assertEquals(listOf("720"), fetchedSegments())
        assertTrue(transport.requests.none { "/1080/" in it })
    }

    private fun variant(height: Int, codecs: String? = null) = HlsVariant("$HOST/$height/index.m3u8", height * BITRATE_PER_LINE, null, codecs, "${height * 16 / 9}x$height")

    private fun serve(vararg variants: HlsVariant) {
        serve("$HOST/master.m3u8", HlsMultivariant(variants.toList(), emptyList()))
        variants.forEach { variant ->
            val height = checkNotNull(variant.height)
            serve(variant.url, HlsMedia(listOf(HlsSegment("$HOST/$height/s.ts", null, 4_000_000, 0, 0, null, null)), ended = true, protected = false))
            transport.bodies["$HOST/$height/s.ts"] = "$height".encodeToByteArray()
        }
    }

    private fun serve(url: String, playlist: HlsPlaylist) {
        val text = "#EXTM3U\n#$url\n"
        transport.bodies[url] = text.encodeToByteArray()
        transport.playlists[text] = playlist
    }

    private fun fetchedSegments() = transport.requests.filter { it.endsWith("/s.ts") }.map { it.removePrefix("$HOST/").substringBefore('/') }

    private suspend fun TestScope.save() {
        val stream = MediaStream("$HOST/master.m3u8", "Auto", mime = HLS_MIME)
        EpisodeDownloads(OfflineMediaStore(folder.newFolder(), StandardTestDispatcher(testScheduler)), transport, Duration.ZERO).save(
            EpisodeDownloads.Request(
                owner = seriesOfflineOwner(series.id),
                post = { downloadedEpisodePost(series, SeriesEntry("/e1", "Ep. 1"), null, it) },
                quality = VideoQuality.BEST,
                metered = false,
                resolve = { listOf(stream) },
                onProgress = {},
            ),
            listOf(stream),
        )
    }

    private companion object {
        const val HOST = "https://video.test"
        const val BITRATE_PER_LINE = 2_000
        val SEGMENT = MediaFile("video/mp2t", video = true, audio = true)
    }
}
