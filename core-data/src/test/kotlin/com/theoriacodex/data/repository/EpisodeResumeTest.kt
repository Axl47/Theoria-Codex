package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.MediaTrack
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class EpisodeResumeTest {
    @get:Rule val folder = TemporaryFolder()

    private val transport = FakeSeriesTransport()
    private val entries = listOf("/e1", "/e2").mapIndexed { order, address -> StoredSeriesEntry(SeriesEntry(address, address), sourceOrder = order, firstSeenAtEpochMs = 0) }

    @Test fun `a direct file cut mid-way resumes from its length with its validator, saves the original bytes and leaves no resume note in the episode (ADR 0298)`() = runTest {
        cutVideo(this)
        val fractions = mutableListOf<Float?>()

        assertEquals(DrainResult(downloaded = 1), run(listOf(MediaStream("$VIDEO?token=new", "1080p"))).drain { fractions += it.fraction })

        assertEquals(listOf(Resume(CUT.toLong(), "\"v1\"", BODY.size.toLong(), HOST)), transport.resumes)
        assertEquals(listOf(CUT.toFloat() / BODY.size, 1f), fractions)
        assertArrayEquals(BODY, video().readBytes())
        assertEquals(listOf("0.mp4"), video().parentFile.list().orEmpty().toList())
        assertEquals(emptyList<File>(), partials())
    }

    @Test fun `a direct file that was whole but not yet saved proves it with its last byte (ADR 0298)`() = runTest {
        cutVideo(this, at = BODY.size)

        assertEquals(DrainResult(downloaded = 1), run(listOf(MediaStream(VIDEO, "1080p"))).drain())

        assertEquals(BODY.size - 1L, transport.resumes.single()?.offset)
        assertArrayEquals(BODY, video().readBytes())
    }

    @Test fun `a direct file restarts without a validator, or when its validator or total changed (ADR 0298)`() = runTest {
        val longer = BODY + 1
        val other = BODY.reversedArray()
        for ((name, change) in listOf<Pair<String, () -> ByteArray>>(
            "no validator" to { BODY },
            "new validator" to { transport.serveVideo(VIDEO, other, "\"v2\""); other },
            "new total" to { transport.serveVideo(VIDEO, longer, "\"v1\""); longer },
        )) {
            cutVideo(this, validator = "\"v1\"".takeUnless { name == "no validator" })
            val expected = change()
            val harness = run(listOf(MediaStream(VIDEO, "1080p")))

            assertEquals(name, DrainResult(downloaded = 1), harness.drain())

            assertEquals(name, name == "no validator", transport.resumes.single() == null)
            assertArrayEquals(name, expected, video().readBytes())
            harness.downloads.deleteSeries(EpisodeDownloadHarness.SERIES)
        }
    }

    @Test fun `a segmented episode cut after some segments fetches only the others and starts its progress there (ADR 0298)`() = runTest {
        val segments = serveSegments("old")
        stop(this, hls(), at = segments.drop(4))
        val fractions = mutableListOf<Float?>()
        serveSegments("new")

        assertEquals(DrainResult(downloaded = 1), run(hls()).drain { fractions += it.fraction })

        assertEquals(listOf("s5.ts?token=new", "s6.ts?token=new"), transport.requests.filter { ".ts" in it }.map { it.substringAfterLast('/') })
        assertEquals(4f / 6, fractions.first())
        assertEquals(1f, fractions.last())
        assertEquals((1..6).map { "segment $it" }, saved().drop(1).map { it.file().readText() })
        assertEquals(listOf("0.m3u8") + (1..6).map { "$it.ts" }, video().parentFile.list().orEmpty().sorted())
    }

    @Test fun `a changed playlist starts over (ADR 0298)`() = runTest {
        val segments = serveSegments("old")
        stop(this, hls(), at = segments.drop(4))
        serveSegments("old", durationUs = 5_000_000)

        assertEquals(DrainResult(downloaded = 1), run(hls()).drain())

        assertEquals(segments, transport.requests.filter { ".ts" in it })
        assertEquals(emptyList<File>(), partials())
    }

    @Test fun `refreshed init addresses keep the finished segments only while the same segments share an init, because that numbers the files (ADR 0298)`() = runTest {
        fun inits(vararg tokens: String) = tokens.map { HlsInit("$HOST/init.mp4?t=$it", null, null) }
        for ((refreshed, fetched, played) in listOf(
            Triple(inits("c", "c", "c"), listOf(1, 2, 3), listOf("init", "segment 1", "segment 2", "segment 3")),
            Triple(inits("c", "d", "d"), listOf(3), listOf("init", "segment 1", "init", "segment 2", "segment 3")),
        )) {
            stop(this, hls(), at = serveSegments("old", inits = inits("a", "b", "b")).drop(2))
            serveSegments("new", inits = refreshed)
            val harness = run(hls())

            assertEquals(DrainResult(downloaded = 1), harness.drain())

            assertEquals(played, video().let { playlist -> PLAYED.findAll(playlist.readText()).map { playlist.resolveSibling(it.value).readText() }.toList() })
            assertEquals(fetched.map { "s$it.ts?token=new" }, transport.requests.filter { ".ts" in it }.map { it.substringAfterLast('/') })
            harness.downloads.deleteSeries(EpisodeDownloadHarness.SERIES)
        }
    }

    @Test fun `subtitles are written as the episode lists them now, whatever the last run saved (ADR 0298)`() = runTest {
        val tracks = listOf("English", "German", "French").associateWith { MediaTrack("$HOST/$it.vtt", it) }
        tracks.values.forEach { transport.bodies[it.url] = "WEBVTT\n\n00:00.000 --> 00:01.000\n${it.label}\n".encodeToByteArray() }
        val segments = serveSegments("old")
        stop(this, hls(tracks.values.toList()), at = segments.drop(5))
        assertEquals(listOf("7.vtt", "8.vtt", "9.vtt"), partials().single().list().orEmpty().filter { it.endsWith(".vtt") }.sorted())

        assertEquals(DrainResult(downloaded = 1), run(hls(listOf(tracks.getValue("German")))).drain())

        val subtitle = saved().last()
        assertEquals("German", subtitle.label)
        assertTrue("German" in subtitle.file().readText())
        assertEquals(listOf("7.vtt"), video().parentFile.list().orEmpty().filter { it.endsWith(".vtt") })
    }

    @Test fun `a playlist is the same one only by its variant, label, numbering and segments, and by its queries when paths do not tell the segments apart (ADR 0298)`() {
        fun media(vararg urls: String, key: HlsKey? = null, sequence: Long = 0) =
            listOf(HlsMedia(urls.map { HlsSegment(it, null, 4_000_000, 0, sequence, null, key) }, ended = true, protected = false))
        fun identity(label: String, choice: HlsChoice?, playlists: List<HlsMedia>, firstFile: Int = 1) = hlsIdentity(label, choice, playlists, firstFile)
        val variant = HlsVariant("$HOST/v.m3u8", 100, null, "avc1", "1920x1080")
        val same = media("$HOST/1.ts?t=a", "$HOST/2.ts?t=a")
        val saved = identity("1080p", HlsChoice(variant, variant.url, null), same)

        assertEquals(saved, identity("1080p", HlsChoice(variant.copy(url = "$HOST/v.m3u8?t=b"), "", null), media("$HOST/1.ts?t=b", "$HOST/2.ts?t=b")))
        for (other in listOf(
            identity("720p", HlsChoice(variant, variant.url, null), same),
            identity("1080p", HlsChoice(variant.copy(resolution = "1280x720"), variant.url, null), same),
            identity("1080p", HlsChoice(variant, variant.url, null), same + same),
            identity("1080p", HlsChoice(variant, variant.url, null), same, firstFile = 3),
            identity("1080p", HlsChoice(variant, variant.url, null), media("$HOST/1.ts", "$HOST/3.ts")),
            identity("1080p", HlsChoice(variant, variant.url, null), media("$HOST/1.ts", "$HOST/2.ts", key = HlsKey("$HOST/k", null))),
        )) assertNotEquals(saved, other)
        assertNotEquals(identity("", null, media("$HOST/proxy?url=a1", "$HOST/proxy?url=a2")), identity("", null, media("$HOST/proxy?url=b1", "$HOST/proxy?url=b2")))
        assertNotEquals(identity("", null, media("$HOST/1.ts", key = HlsKey("$HOST/k", null), sequence = 1)), identity("", null, media("$HOST/1.ts", key = HlsKey("$HOST/k", null), sequence = 2)))
    }

    @Test fun `cancelling keeps the partial, and a full disk removes it (ADR 0298)`() = runTest {
        val segments = serveSegments("old")
        val first = stop(this, hls(), at = segments.drop(4))
        assertEquals(1, partials().size)
        assertEquals(setOf("/e1"), first.store.load().partials.values.single().keys.map { it.sourcePostId }.toSet())

        transport.answer = { if (it == segments[4]) { transport.free = 1L; throw IOException("ENOSPC") } }
        assertTrue(run(hls()).drain().noSpace)

        assertEquals(emptyList<File>(), partials())
    }

    @Test fun `no partial outlives its queued entry, whether it is deleted, its series is, the queue is cancelled, another mirror saves it or it is gone at startup (ADR 0298)`() = runTest {
        val id = EpisodeDownloadHarness.SERIES
        for ((name, leave) in listOf<Pair<String, suspend (EpisodeDownloadHarness) -> Unit>>(
            "entry" to { it.downloads.delete(id, "/e1") },
            "series" to { it.downloads.deleteSeries(id) },
            "cancelled" to { it.downloads.cancelAll() },
            "saved" to { it.streams = { listOf(MediaStream("$HOST/mirror.mp4", "720p")) }; assertEquals(DrainResult(downloaded = 1), it.drain()) },
            "startup" to { folder.root.resolve("queue.json").delete(); run(emptyList()).downloads.resume() },
        )) {
            transport.bodies["$HOST/mirror.mp4"] = FakeSeriesTransport.MP4
            val harness = cutVideo(this)
            assertEquals(name, 1, partials().size)

            leave(harness)

            assertEquals(name, emptyList<File>(), partials())
            harness.downloads.deleteSeries(id)
        }
        val kept = cutVideo(this)
        kept.downloads.resume()
        assertEquals(1, partials().size)
        assertNull(kept.downloads.chapter(id, "/e1"))
    }

    private fun TestScope.run(streams: List<MediaStream>): EpisodeDownloadHarness {
        transport.requests.clear()
        transport.resumes.clear()
        return EpisodeDownloadHarness(folder.root, entries, this, transport).also { it.streams = { streams } }
    }

    private suspend fun cutVideo(scope: TestScope, at: Int = CUT, validator: String? = "\"v1\""): EpisodeDownloadHarness {
        transport.serveVideo("$VIDEO?token=old", BODY, validator)
        listOf("$VIDEO?token=new", VIDEO).forEach { transport.serveVideo(it, BODY, validator) }
        transport.cuts["$VIDEO?token=old"] = at
        return stop(scope, listOf(MediaStream("$VIDEO?token=old", "1080p")), listOf("$VIDEO?token=old"))
    }

    private suspend fun stop(scope: TestScope, streams: List<MediaStream>, at: List<String>): EpisodeDownloadHarness {
        val harness = scope.run(streams)
        transport.answer = { url -> if (url in at && url !in transport.cuts) awaitCancellation() }
        val drain = scope.async { harness.drain() }
        scope.advanceUntilIdle()
        drain.cancelAndJoin()
        transport.answer = {}
        return harness
    }

    private fun FakeSeriesTransport.serveVideo(url: String, body: ByteArray, validator: String?) {
        bodies[url] = body
        if (validator == null) validators.remove(url) else validators[url] = validator
    }

    private fun serveSegments(token: String, durationUs: Long = 4_000_000, inits: List<HlsInit?> = List(6) { null }): List<String> {
        val urls = inits.indices.map { "$HOST/s${it + 1}.ts?token=$token" }
        urls.forEachIndexed { index, url -> transport.bodies[url] = "segment ${index + 1}".encodeToByteArray() }
        inits.filterNotNull().forEach { transport.bodies[it.url] = "init".encodeToByteArray() }
        val segments = urls.zip(inits) { url, init -> HlsSegment(url, null, durationUs, 0, 0, init, null) }
        transport.serve("$HOST/index.m3u8", HlsMedia(segments, ended = true, protected = false))
        return urls
    }

    private fun hls(subtitles: List<MediaTrack> = emptyList()) = listOf(MediaStream("$HOST/index.m3u8", "1080p", mime = HLS_MIME, subtitles = subtitles))

    private fun partials() = folder.root.resolve("downloads").listFiles().orEmpty().filter { it.name.startsWith(".partial-") }

    private suspend fun TestScope.saved(): List<ImageRef> = EpisodeDownloadHarness(folder.root, entries, this, transport).saved().media

    private suspend fun TestScope.video() = saved().first().file()

    private fun ImageRef.file() = File(checkNotNull(localPath))

    private companion object {
        const val HOST = "https://video.test"
        const val VIDEO = "$HOST/1.mp4"
        const val CUT = 700
        val PLAYED = Regex("""\d+\.(mp4|m4s)""")
        val BODY = ByteArray(2_000) { (it % 251).toByte() }
    }
}
