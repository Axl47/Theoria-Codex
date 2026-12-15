package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.MediaTrack
import com.theoriacodex.domain.model.VTT_MIME
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.SeriesEntry
import java.io.File
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class EpisodeTracksTest {
    @get:Rule val folder = TemporaryFolder()

    private val transport = object : FakeSeriesTransport() {
        override fun subtitle(bytes: ByteArray, vararg locations: String): String? = super.subtitle(bytes, *locations).takeIf { "-->" in bytes.decodeToString() }
    }.apply {
        recognise = { file -> judge(file) }
        segment = { file, _ -> judge(file) }
    }

    @Test fun `external audio tracks, direct or HLS, are saved and open offline as the stream's audio tracks with their labels (ADR 0298)`() = runTest {
        for (url in listOf(VIDEO, DIRECT_VIDEO)) {
            val harness = run(stream(url, MediaTrack(DUB, "English"), MediaTrack(AUDIO, " "), MediaTrack("", "Nowhere")))

            assertEquals(DrainResult(downloaded = 1), harness.drain())

            val offline = harness.offline()
            assertEquals("1080p", offline.label)
            assertEquals(listOf("English", "Audio 2"), offline.audioTracks.map { it.label })
            assertEquals(listOf("Subtitle"), offline.subtitles.map { it.label })
            val (dub, direct) = offline.audioTracks.map { File(it.url) }
            assertEquals(listOf("audio 1", "audio 2"), dub.played())
            assertEquals("m4a", direct.extension)
            assertEquals("audio whole", direct.readText())
            harness.downloads.deleteSeries(EpisodeDownloadHarness.SERIES)
        }
    }

    @Test fun `a silent video with an external audio track is saved, where the base skipped it, and skipped when that track can't be (ADR 0298)`() = runTest {
        transport.bodies["$HOST/v1.ts"] = "silent".encodeToByteArray()
        transport.bodies[DIRECT_VIDEO] = "silent".encodeToByteArray()
        transport.bodies["$HOST/page"] = "<html>".encodeToByteArray()
        for (url in listOf(VIDEO, DIRECT_VIDEO)) {
            val harness = run(stream(url, MediaTrack(AUDIO, "English")))
            assertEquals(DrainResult(downloaded = 1), harness.drain())
            assertEquals(listOf("English"), harness.offline().audioTracks.map { it.label })
            harness.downloads.deleteSeries(EpisodeDownloadHarness.SERIES)

            assertEquals(1, run(stream(url, MediaTrack("$HOST/page", "English"))).drain().failed.size)
        }
    }

    @Test fun `a track that is gone is dropped once the episode is resolved again, and one failing in transit holds the episode (ADR 0298)`() = runTest {
        val gone = run(stream(VIDEO, MediaTrack("$HOST/gone.m3u8", "Gone"), MediaTrack(DUB, "English")))
        assertEquals(DrainResult(downloaded = 1), gone.drain())
        assertEquals(2, gone.mediaCalls)
        assertEquals(listOf("English"), gone.offline().audioTracks.map { it.label })
        gone.downloads.deleteSeries(EpisodeDownloadHarness.SERIES)

        transport.answer = { if (it == "$HOST/a2.ts") throw TransitFailed(IOException("Connection reset")) }
        val held = run(stream(VIDEO, MediaTrack(DUB, "English")), MediaStream(DIRECT_VIDEO, "720p"))
        assertEquals(DrainResult(downloaded = 0, retry = true), held.drain())
        assertFalse(DIRECT_VIDEO in transport.requests)
    }

    @Test fun `a track refused after the video was fetched is dropped without fetching the video again (ADR 0298)`() = runTest {
        transport.bodies["$HOST/a2.ts"] = "<html>".encodeToByteArray()
        transport.validators[DIRECT_VIDEO] = "\"v1\""
        for (url in listOf(VIDEO, DIRECT_VIDEO)) {
            val harness = run(stream(url, MediaTrack(DUB, "Broken"), MediaTrack(AUDIO, "English")))

            assertEquals(DrainResult(downloaded = 1), harness.drain())

            assertEquals(listOf("English"), harness.offline().audioTracks.map { it.label })
            assertEquals("audio whole", File(harness.offline().audioTracks.single().url).readText())
            if (url == VIDEO) assertEquals(1, transport.requests.count { it == "$HOST/v1.ts" })
            else assertEquals(listOf(transport.bodies.getValue(url).size - 1L), transport.resumes.mapNotNull { it?.offset })
            harness.downloads.deleteSeries(EpisodeDownloadHarness.SERIES)
        }
    }

    @Test fun `an episode cut while its audio was fetched keeps the video, and the audio it had only while the tracks are the same (ADR 0298)`() = runTest {
        transport.validators[DIRECT_VIDEO] = "\"v1\""
        for (url in listOf(VIDEO, DIRECT_VIDEO)) {
            for ((track, fetched, heard) in listOf(
                Triple(DUB, listOf("a2.ts"), listOf("audio 1", "audio 2")),
                Triple(OTHER_DUB, listOf("b1.ts", "b2.ts"), listOf("audio other 1", "audio other 2")),
            )) {
                cut(stream(url, MediaTrack(DUB, "English")), at = "$HOST/a2.ts")
                val harness = run(stream(url, MediaTrack(track, "English")))

                assertEquals(DrainResult(downloaded = 1), harness.drain())

                assertEquals(fetched, transport.requests.filter { it.endsWith(".ts") }.map { it.substringAfterLast('/') })
                if (url == DIRECT_VIDEO) assertEquals(transport.bodies.getValue(url).size - 1L, transport.resumes.first()?.offset)
                assertEquals(heard, File(harness.offline().audioTracks.single().url).played())
                assertArrayEquals(transport.bodies.getValue(if (url == VIDEO) "$HOST/v1.ts" else url), harness.saved().media.first { it.mime?.startsWith("video/") == true }.file().readBytes())
                harness.downloads.deleteSeries(EpisodeDownloadHarness.SERIES)
            }
        }
    }

    @Test fun `an in-manifest subtitle rendition is saved segment by segment and named by the local multivariant list (ADR 0298)`() = runTest {
        renditions("English" to listOf(cue("One"), EMPTY_VTT))

        val harness = run(MediaStream(MASTER, "1080p", mime = HLS_MIME))
        assertEquals(DrainResult(downloaded = 1), harness.drain())

        val media = harness.saved().media
        assertEquals(listOf("0.m3u8", "1.m3u8", "2.m3u8", "3.ts", "4.ts", "5.vtt", "6.vtt"), media.map { it.file().name })
        assertTrue(media.first().file().readText().contains("TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"English\",LANGUAGE=\"en\",DEFAULT=NO,AUTOSELECT=YES,URI=\"2.m3u8\""))
        assertEquals(listOf(cue("One"), EMPTY_VTT), media[2].file().played())
        assertEquals(emptyList<MediaTrack>(), harness.offline().subtitles)
    }

    @Test fun `a rendition with an error page for a segment, no cue at all, or over the size limit is dropped and the episode still saves (ADR 0298)`() = runTest {
        val large = cue("x".repeat(EpisodeDownloads.SUBTITLE_MAX_BYTES - 100))
        renditions(
            "Broken" to listOf(cue("One"), "<html>Expired</html>"),
            "Empty" to listOf(EMPTY_VTT, EMPTY_VTT),
            "Large" to List(5) { large },
            "English" to listOf(cue("One")),
        )

        val harness = run(MediaStream(MASTER, "1080p", mime = HLS_MIME))
        assertEquals(DrainResult(downloaded = 1), harness.drain())

        val master = harness.saved().media.first().file().readText()
        assertEquals(listOf("English"), Regex("NAME=\"([^\"]*)\"").findAll(master).map { it.groupValues[1] }.toList())
    }

    @Test fun `a rendition failing in transit holds the episode, and a resumed one numbers the same files again (ADR 0298)`() = runTest {
        renditions("English" to listOf(cue("One")))
        transport.answer = { if (it.endsWith(".webvtt")) throw TransitFailed(IOException("Connection reset")) }
        assertEquals(DrainResult(downloaded = 0, retry = true), run(MediaStream(MASTER, "1080p", mime = HLS_MIME)).drain())

        cut(MediaStream(MASTER, "1080p", mime = HLS_MIME), at = "$HOST/v2.ts")
        val harness = run(MediaStream(MASTER, "1080p", mime = HLS_MIME))
        assertEquals(DrainResult(downloaded = 1), harness.drain())

        assertEquals(listOf("$HOST/v2.ts"), transport.requests.filter { it.endsWith(".ts") })
        assertEquals(listOf("video 1", "video 2"), harness.saved().media[1].file().played())
    }

    @Test fun `a copy saved before audio tracks were kept opens unchanged (ADR 0298)`() {
        fun saved(name: String, mime: String, label: String? = null) = ImageRef(url = null, localPath = "/copy/$name", mime = mime, label = label)
        val media = listOf(
            saved("0.m3u8", HLS_MIME, "1080p"), saved("1.m3u8", HLS_MIME), saved("2.m3u8", HLS_MIME),
            saved("3.ts", "video/mp2t"), saved("4.aac", "audio/aac"), saved("5.vtt", VTT_MIME, "English"), saved("6.vtt", VTT_MIME),
        )

        val offline = (offlineEntryMedia(media) as EntryMedia.Streams).streams.single()

        assertEquals(MediaStream("/copy/0.m3u8", "1080p", mime = HLS_MIME, subtitles = listOf(MediaTrack("/copy/5.vtt", "English"), MediaTrack("/copy/6.vtt", ""))), offline)
    }

    private fun judge(file: File): MediaFile? = file.readText().let { text ->
        MediaFile(if (text.startsWith("audio")) "audio/mp4" else "video/mp4", video = !text.startsWith("audio"), audio = !text.startsWith("silent")).takeUnless { text.startsWith("<") }
    }

    private fun stream(url: String, vararg audio: MediaTrack) =
        MediaStream(url, "1080p", mime = HLS_MIME.takeIf { url.endsWith(".m3u8") }, audioTracks = audio.toList(), subtitles = listOf(MediaTrack("$HOST/subtitle.vtt", "Subtitle")))

    private fun renditions(vararg offered: Pair<String, List<String>>) {
        val subtitles = offered.map { (name, segments) ->
            val urls = segments.mapIndexed { index, text -> "$HOST/$name$index.webvtt".also { transport.bodies[it] = text.encodeToByteArray() } }
            transport.serve("$HOST/$name.m3u8", playlist(urls))
            HlsRendition("$HOST/$name.m3u8", "text", name, default = false, language = "en")
        }
        transport.serve(MASTER, HlsMultivariant(listOf(HlsVariant(VIDEO, 1_000, null, null, null, subtitleGroup = "text")), emptyList(), subtitles))
    }

    private fun playlist(urls: List<String>) = HlsMedia(urls.map { HlsSegment(it, null, 4_000_000, 0, 0, null, null) }, ended = true, protected = false)

    private fun TestScope.run(vararg streams: MediaStream): EpisodeDownloadHarness {
        mapOf(
            "$HOST/v1.ts" to "video 1", "$HOST/v2.ts" to "video 2", DIRECT_VIDEO to "video whole",
            "$HOST/a1.ts" to "audio 1", "$HOST/a2.ts" to "audio 2", "$HOST/b1.ts" to "audio other 1", "$HOST/b2.ts" to "audio other 2", AUDIO to "audio whole", "$HOST/subtitle.vtt" to cue("External"),
        ).forEach { (url, body) -> transport.bodies.putIfAbsent(url, body.encodeToByteArray()) }
        transport.serve(VIDEO, playlist(listOf("$HOST/v1.ts", "$HOST/v2.ts")))
        transport.serve(DUB, playlist(listOf("$HOST/a1.ts", "$HOST/a2.ts")))
        transport.serve(OTHER_DUB, playlist(listOf("$HOST/b1.ts", "$HOST/b2.ts")))
        transport.requests.clear()
        transport.resumes.clear()
        val entry = StoredSeriesEntry(SeriesEntry("/e1", "/e1"), sourceOrder = 0, firstSeenAtEpochMs = 0)
        return EpisodeDownloadHarness(folder.root, listOf(entry), this, transport).also { it.streams = { streams.toList() } }
    }

    private suspend fun TestScope.cut(stream: MediaStream, at: String) {
        val harness = run(stream)
        transport.answer = { if (it == at) awaitCancellation() }
        val drain = async { harness.drain() }
        advanceUntilIdle()
        drain.cancelAndJoin()
        transport.answer = {}
    }

    private suspend fun EpisodeDownloadHarness.offline() = (offlineEntryMedia(saved().media) as EntryMedia.Streams).streams.single()

    private fun ImageRef.file() = File(checkNotNull(localPath))

    private fun File.played(): List<String> = readLines().filterNot { it.startsWith("#") || it.isEmpty() }.map { resolveSibling(it).readText() }

    private companion object {
        const val HOST = "https://video.test"
        const val MASTER = "$HOST/master.m3u8"
        const val VIDEO = "$HOST/video.m3u8"
        const val DIRECT_VIDEO = "$HOST/1.mp4"
        const val DUB = "$HOST/dub.m3u8"
        const val OTHER_DUB = "$HOST/other.m3u8"
        const val AUDIO = "$HOST/audio.m4a"
        const val EMPTY_VTT = "WEBVTT\n\n"
        fun cue(text: String) = "WEBVTT\n\n00:00.000 --> 00:01.000\n$text\n"
    }
}
