package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AtomicJsonFileStore
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.MediaTrack
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpisodeDownloadsTest {
    @get:Rule val folder = TemporaryFolder()

    private val source = SourceKey.parseOrThrow("custom_aniyomi_7")
    private val id = SeriesId(source, "/anime/1")
    private val entries = listOf("/e1" to "Ep. 1", "/p1" to "Page 1").mapIndexed { order, (address, name) ->
        StoredSeriesEntry(SeriesEntry(address, name), sourceOrder = order, firstSeenAtEpochMs = 0, read = false)
    }

    @Test fun `an encrypted playlist is saved decrypted, with an explicit IV or the media sequence and rotating keys, and opens offline as one HLS stream (ADR 0255)`() = runTest {
        val harness = Harness(this)
        val keyA = ByteArray(16) { (it + 1).toByte() }
        val keyB = ByteArray(16) { (it + 101).toByte() }
        val explicit = ByteArray(16) { (200 - it).toByte() }
        val explicitHex = "0x" + explicit.joinToString("") { "%02x".format(it) }
        val encrypted = listOf(
            Triple(segment("s5.ts", sequence = 5, key = HlsKey("$HOST/key-a", null)), keyA, sequenceIv(5)),
            Triple(segment("s6.ts", sequence = 6, key = HlsKey("$HOST/key-a", explicitHex)), keyA, explicit),
            Triple(segment("s7.ts", sequence = 7, key = HlsKey("$HOST/key-b", null)), keyB, sequenceIv(7)),
        )
        val plain = encrypted.mapIndexed { index, _ -> ByteArray(100) { (it * (index + 2)).toByte() } }
        encrypted.forEachIndexed { index, (segment, key, iv) -> harness.transport.bodies[segment.url] = encrypt(plain[index], key, iv) }
        harness.transport.bodies["$HOST/key-a"] = keyA
        harness.transport.bodies["$HOST/key-b"] = keyB
        harness.transport.serve("$HOST/index.m3u8", media(*encrypted.map { it.first }.toTypedArray()))
        harness.streams = { listOf(hlsStream("$HOST/index.m3u8")) }

        assertEquals(DrainResult(downloaded = 1), harness.drain())

        val post = harness.saved()
        plain.forEachIndexed { index, bytes -> assertArrayEquals(bytes, post.media[index + 1].file().readBytes()) }
        val offline = (offlineEntryMedia(post.media) as EntryMedia.Streams).streams.single()
        assertTrue(offline.url.endsWith("0.m3u8"))
        assertEquals(HLS_MIME, offline.mime)
        assertEquals(listOf("1.ts", "2.ts", "3.ts"), File(offline.url).readLines().filterNot { it.startsWith("#") })
        assertEquals(setOf("0.m3u8", "1.ts", "2.ts", "3.ts"), File(offline.url).parentFile.list().orEmpty().toSet())
        assertEquals(1, harness.transport.requests.count { it == "$HOST/key-a" })
    }

    @Test fun `an encrypted segment retried in transit fetches its key once and leaves no encrypted copy behind (ADR 0255)`() = runTest {
        val harness = Harness(this)
        val key = ByteArray(16) { (it + 1).toByte() }
        val segment = segment("s1.ts", sequence = 1, key = HlsKey("$HOST/key", null))
        harness.transport.bodies[segment.url] = encrypt(ByteArray(100) { 7 }, key, sequenceIv(1))
        harness.transport.bodies["$HOST/key"] = key
        var resets = 1
        harness.transport.answer = { url -> if (url == segment.url && resets-- > 0) throw TransitFailed(IOException("Connection reset")) }
        harness.transport.serve("$HOST/index.m3u8", media(segment))
        harness.streams = { listOf(hlsStream("$HOST/index.m3u8")) }

        assertEquals(DrainResult(downloaded = 1), harness.drain())

        assertEquals(1, harness.transport.requests.count { it == "$HOST/key" })
        assertEquals(2, harness.transport.requests.count { it == segment.url })
        assertFalse(pendingFolderLeft())
    }

    @Test fun `a separate audio rendition is saved beside the video with a local multivariant list naming both (ADR 0255)`() = runTest {
        val harness = Harness(this)
        val video = media(segment("v1.ts"), segment("v2.ts"))
        val audio = media(segment("a1.aac"), segment("a2.aac"))
        harness.transport.serve(
            "$HOST/master.m3u8",
            HlsMultivariant(
                listOf(HlsVariant("$HOST/video.m3u8", 1_000_000, "aud", null, null)),
                listOf(HlsRendition("$HOST/audio.m3u8", "aud", "English", default = true)),
            ),
        )
        harness.transport.serve("$HOST/video.m3u8", video)
        harness.transport.serve("$HOST/audio.m3u8", audio)
        (video.segments + audio.segments).forEachIndexed { index, segment -> harness.transport.bodies[segment.url] = byteArrayOf(index.toByte(), 9) }
        harness.streams = { listOf(hlsStream("$HOST/master.m3u8")) }

        assertEquals(DrainResult(downloaded = 1), harness.drain())

        val post = harness.saved()
        val directory = post.media.first().file().parentFile
        assertEquals(listOf("0.m3u8", "1.m3u8", "2.m3u8", "3.ts", "4.ts", "5.aac", "6.aac"), post.media.map { it.file().name })
        val master = File(directory, "0.m3u8").readText()
        assertTrue(master.contains("URI=\"2.m3u8\""))
        assertEquals(listOf("1.m3u8"), master.lines().filterNot { it.startsWith("#") || it.isEmpty() })
        assertEquals(listOf("3.ts", "4.ts"), File(directory, "1.m3u8").readLines().filterNot { it.startsWith("#") })
        assertEquals(listOf("5.aac", "6.aac"), File(directory, "2.m3u8").readLines().filterNot { it.startsWith("#") })
        assertArrayEquals(byteArrayOf(2, 9), File(directory, "5.aac").readBytes())
    }

    @Test fun `a byte-range segment is fetched as exactly its slice of the shared file`() = runTest {
        val harness = Harness(this)
        val body = ByteArray(40) { it.toByte() }
        harness.transport.bodies["$HOST/all.ts"] = body
        harness.transport.serve(
            "$HOST/index.m3u8",
            media(segment("all.ts", range = 0L..9L), segment("all.ts", range = 10L..19L)),
        )
        harness.streams = { listOf(hlsStream("$HOST/index.m3u8")) }

        harness.drain()

        val post = harness.saved()
        assertArrayEquals(body.copyOfRange(0, 10), post.media[1].file().readBytes())
        assertArrayEquals(body.copyOfRange(10, 20), post.media[2].file().readBytes())
    }

    @Test fun `a segment that answers 403 re-resolves the episode once and saves from the new address, where the base kept the stale one (ADR 0255)`() = runTest {
        val harness = Harness(this)
        val fresh = ByteArray(30) { 7 }
        harness.transport.serve("$HOST/old/index.m3u8", media(segment("old/s1.ts")))
        harness.transport.serve("$HOST/new/index.m3u8", media(segment("new/s1.ts")))
        harness.transport.bodies["$HOST/old/s1.ts"] = ByteArray(30) { 1 }
        harness.transport.bodies["$HOST/new/s1.ts"] = fresh
        harness.transport.answer = { url -> if (url.startsWith("$HOST/old/") && url.endsWith(".ts")) throw HttpStatusException(403, url) }
        harness.streams = { listOf(hlsStream(if (harness.mediaCalls == 1) "$HOST/old/index.m3u8" else "$HOST/new/index.m3u8")) }

        assertEquals(DrainResult(downloaded = 1), harness.drain())

        assertEquals(2, harness.mediaCalls)
        assertTrue(harness.transport.requests.contains("$HOST/new/s1.ts"))
        assertArrayEquals(fresh, harness.saved().media[1].file().readBytes())
    }

    @Test fun `a second 403 after re-resolving leaves the episode queued and cleans up, rather than failing it or asking again (ADR 0255)`() = runTest {
        val harness = Harness(this)
        harness.transport.serve("$HOST/index.m3u8", media(segment("s1.ts")))
        harness.transport.bodies["$HOST/s1.ts"] = ByteArray(30)
        harness.transport.answer = { url -> if (url.endsWith(".ts")) throw HttpStatusException(403, url) }
        harness.streams = { listOf(hlsStream("$HOST/index.m3u8")) }

        assertEquals(DrainResult(downloaded = 0, retry = true), harness.drain())

        assertEquals(2, harness.mediaCalls)
        assertEquals(ChapterDownload.Queued(null), harness.downloads.states(id).first()["/e1"])
        assertNull(harness.downloads.chapter(id, "/e1"))
        assertFalse(pendingFolderLeft())
    }

    @Test fun `a mirror refused for good, still refused after re-resolving, or failing in transit gives way to the next stream that is saved, where the base held the episode (ADR 0255)`() = runTest {
        val harness = Harness(this)
        listOf("bad", "dead", "busy", "good").forEach { harness.transport.bodies["$HOST/$it.mp4"] = FakeSeriesTransport.MP4 }
        harness.transport.answer = { url ->
            if (url.endsWith("bad.mp4")) throw HttpStatusException(400, url)
            if (url.endsWith("dead.mp4")) throw HttpStatusException(403, url)
            if (url.endsWith("busy.mp4")) throw HttpStatusException(503, url)
        }
        harness.streams = { listOf(fileStream("$HOST/bad.mp4"), fileStream("$HOST/dead.mp4"), fileStream("$HOST/busy.mp4"), fileStream("$HOST/good.mp4")) }

        assertEquals(DrainResult(downloaded = 1), harness.drain())

        assertEquals(2, harness.mediaCalls)
        assertEquals(2, harness.transport.requests.count { it == "$HOST/bad.mp4" })
        assertEquals("$HOST/good.mp4", harness.transport.requests.last())
        assertFalse(pendingFolderLeft())
    }

    @Test fun `a segment still gone after re-resolving skips its stream, so an episode whose every stream is gone fails instead of holding its source (ADR 0255)`() = runTest {
        val harness = Harness(this)
        harness.transport.serve("$HOST/index.m3u8", media(segment("s1.ts")))
        harness.transport.streams404("$HOST/s1.ts")
        harness.streams = { listOf(hlsStream("$HOST/index.m3u8")) }

        assertEquals(DrainResult(downloaded = 0, failed = listOf(ChapterName(id, "Title", "Ep. 1"))), harness.drain())

        assertEquals(2, harness.mediaCalls)
        assertFalse(pendingFolderLeft())
    }

    @Test fun `a subtitle failing in transit holds the episode rather than falling to a stream without it (ADR 0255)`() = runTest {
        val harness = Harness(this)
        harness.transport.bodies["$HOST/subbed.mp4"] = FakeSeriesTransport.MP4
        harness.transport.bodies["$HOST/raw.mp4"] = FakeSeriesTransport.MP4
        harness.transport.answer = { url -> if (url.endsWith("en.vtt")) throw TransitFailed(IOException("Connection reset")) }
        harness.streams = { listOf(fileStream("$HOST/subbed.mp4", MediaTrack("$HOST/en.vtt", "English")), fileStream("$HOST/raw.mp4")) }

        assertEquals(DrainResult(downloaded = 0, retry = true), harness.drain())

        assertFalse(harness.transport.requests.contains("$HOST/raw.mp4"))
        assertNull(harness.downloads.chapter(id, "/e1"))
    }

    @Test fun `a full disk fails the rest of the queue before asking the source or fetching anything, where the base went on filling it (ADR 0255)`() = runTest {
        val harness = Harness(this, FakeSeriesTransport(free = 10L * MIB))
        harness.transport.bodies["$HOST/1.mp4"] = FakeSeriesTransport.MP4
        harness.streams = { listOf(fileStream("$HOST/1.mp4")) }
        harness.downloads.download(id, listOf("/e1", "/p1"))

        val failed = listOf(ChapterName(id, "Title", "Ep. 1"), ChapterName(id, "Title", "Page 1"))
        assertEquals(DrainResult(downloaded = 0, failed = failed, noSpace = true), harness.downloads.drain(automatic = false))

        assertEquals(emptyMap<String, ChapterDownload>(), harness.downloads.states(id).first())
        assertTrue(harness.transport.requests.isEmpty())
        assertEquals(0, harness.mediaCalls)
    }

    @Test fun `a later segment answered with a web page or JSON skips its stream for the next one that is saved (ADR 0255)`() = runTest {
        listOf("\uFEFF<html>Expired</html>", "  [{\"error\":\"expired\"}]").forEach { body ->
            val harness = Harness(this)
            harness.transport.serve("$HOST/index.m3u8", media(segment("s1.ts"), segment("s2.ts", sequence = 1)))
            harness.transport.bodies["$HOST/s1.ts"] = ByteArray(10) { 1 }
            harness.transport.bodies["$HOST/s2.ts"] = body.encodeToByteArray()
            harness.transport.segment = { file, _ -> SEGMENT.takeUnless { file.readBytes().contentEquals(body.encodeToByteArray()) } }
            harness.transport.bodies["$HOST/good.mp4"] = FakeSeriesTransport.MP4
            harness.streams = { listOf(hlsStream("$HOST/index.m3u8"), fileStream("$HOST/good.mp4")) }

            assertEquals(body, DrainResult(downloaded = 1), harness.drain())

            assertArrayEquals(FakeSeriesTransport.MP4, harness.saved().media.single().file().readBytes())
            harness.downloads.delete(id, "/e1")
        }
    }

    @Test fun `a later segment that reads only after the first one of its run is judged after it and saved (ADR 0290)`() = runTest {
        val harness = Harness(this)
        val run = listOf(segment("a.ts"), segment("b.ts", sequence = 1), segment("c.ts", sequence = 2))
        val next = listOf(segment("d.ts", sequence = 3), segment("e.ts", sequence = 4)).map { it.copy(discontinuity = 1) }
        val segments = run + next
        segments.forEach { harness.transport.bodies[it.url] = it.url.encodeToByteArray() }
        harness.transport.serve("$HOST/index.m3u8", media(*segments.toTypedArray()))
        val firsts = run.drop(1).associate { it.url to run.first().url } + next.drop(1).associate { it.url to next.first().url }
        harness.transport.segment = { file, preceding -> SEGMENT.takeIf { firsts[file.readText()] == preceding?.decodeToString() } }
        harness.streams = { listOf(hlsStream("$HOST/index.m3u8")) }

        assertEquals(DrainResult(downloaded = 1), harness.drain())

        assertEquals(segments.map { it.url }, harness.saved().media.drop(1).map { it.file().readText() })
        assertEquals(segments.associate { it.url to if (it.url in firsts.values) 2 else 1 }, harness.transport.requests.filter { it.endsWith(".ts") }.groupingBy { it }.eachCount())
    }

    @Test fun `a network failure or refusal is never mistaken for a full disk, but a write failure under the margin is (ADR 0255)`() = runTest {
        val transport = FakeSeriesTransport()
        suspend fun failure(error: IOException) = runCatching {
            transport.free = Long.MAX_VALUE
            spaceChecked(transport) {
                transport.free = 1L
                throw error
            }
        }.exceptionOrNull()

        assertTrue(failure(TransitFailed(IOException("reset"))) is TransitFailed)
        assertTrue(failure(HttpStatusException(403, "$HOST/s1.ts")) is HttpStatusException)
        assertTrue(failure(IOException("ENOSPC")) is NoSpaceLeft)
    }

    @Test fun `a playlist with no video is skipped for the next stream that is saved, where the base saved it (ADR 0255)`() = runTest {
        val harness = Harness(this)
        harness.transport.serve("$HOST/audio.m3u8", media(segment("a1.ts")))
        harness.transport.bodies["$HOST/a1.ts"] = ByteArray(20) { 3 }
        harness.transport.bodies["$HOST/good.mp4"] = FakeSeriesTransport.MP4
        harness.transport.segment = { file, _ -> SEGMENT.copy(video = file.length() != 20L) }
        harness.streams = { listOf(hlsStream("$HOST/audio.m3u8"), fileStream("$HOST/good.mp4")) }

        assertEquals(DrainResult(downloaded = 1), harness.drain())

        assertArrayEquals(FakeSeriesTransport.MP4, harness.saved().media.single().file().readBytes())
        assertFalse(pendingFolderLeft())
    }

    @Test fun `a stream that says HLS but serves a video file is saved as that file`() = runTest {
        val harness = Harness(this)
        harness.transport.bodies["$HOST/watch"] = FakeSeriesTransport.MP4
        harness.streams = { listOf(MediaStream("$HOST/watch", "1080p", mime = HLS_MIME)) }

        assertEquals(DrainResult(downloaded = 1), harness.drain())

        assertEquals("video/mp4", harness.saved().media.single().mime)
    }

    @Test fun `progress starts over for the next stream after one is skipped, where the base kept the first stream's full bar`() = runTest {
        val harness = Harness(this)
        harness.transport.bodies["$HOST/silent.mp4"] = NO_VIDEO
        harness.transport.bodies["$HOST/good.mp4"] = FakeSeriesTransport.MP4
        harness.transport.recognise = { file -> MediaFile("video/mp4", video = file.length() != NO_VIDEO.size.toLong(), audio = true) }
        harness.streams = { listOf(fileStream("$HOST/silent.mp4"), fileStream("$HOST/good.mp4")) }
        val fractions = mutableListOf<Float?>()

        harness.drain { fractions += it.fraction }

        assertTrue(fractions.toString(), fractions.lastIndexOf(0f) > fractions.indexOf(1f))
    }

    @Test fun `a segment that fails in transit is fetched again from scratch within the attempt, not appended to`() = runTest {
        val harness = Harness(this, AppendingTransport(failures = 2))
        val body = ByteArray(50) { (it + 3).toByte() }
        harness.transport.serve("$HOST/index.m3u8", media(segment("s1.ts")))
        harness.transport.bodies["$HOST/s1.ts"] = body
        harness.streams = { listOf(hlsStream("$HOST/index.m3u8")) }

        assertEquals(DrainResult(downloaded = 1), harness.drain())

        assertEquals(DOWNLOAD_ATTEMPTS, harness.transport.requests.count { it == "$HOST/s1.ts" })
        assertArrayEquals(body, harness.saved().media[1].file().readBytes())
    }

    @Test fun `a direct file that fails in transit is fetched again from scratch within the attempt, not appended to`() = runTest {
        val harness = Harness(this, AppendingTransport(failures = 1))
        harness.transport.bodies["$HOST/1.mp4"] = FakeSeriesTransport.MP4
        harness.streams = { listOf(fileStream("$HOST/1.mp4")) }

        assertEquals(DrainResult(downloaded = 1), harness.drain())

        assertArrayEquals(FakeSeriesTransport.MP4, harness.saved().media.single().file().readBytes())
    }

    @Test fun `a DASH stream and a file with no video are skipped for the next stream that is saved (ADR 0255)`() = runTest {
        val harness = Harness(this)
        harness.transport.bodies["$HOST/silent.mp4"] = NO_VIDEO
        harness.transport.bodies["$HOST/good.mp4"] = FakeSeriesTransport.MP4
        harness.transport.recognise = { file -> MediaFile("video/mp4", video = file.length() != NO_VIDEO.size.toLong(), audio = true) }
        harness.streams = { listOf(MediaStream("$HOST/dash.mpd", "DASH"), fileStream("$HOST/silent.mp4"), fileStream("$HOST/good.mp4")) }

        assertEquals(DrainResult(downloaded = 1), harness.drain())

        assertArrayEquals(FakeSeriesTransport.MP4, harness.saved().media.single().file().readBytes())
        assertEquals(listOf("$HOST/silent.mp4", "$HOST/good.mp4"), harness.transport.requests)
        assertFalse(pendingFolderLeft())
    }

    @Test fun `a playlist with no audio of a stream that offers audio separately is skipped for the next stream that is saved (ADR 0255)`() = runTest {
        val harness = Harness(this)
        harness.transport.serve("$HOST/video.m3u8", media(segment("v1.ts"), segment("v2.ts", sequence = 1)))
        harness.transport.bodies["$HOST/v1.ts"] = ByteArray(20) { 1 }
        harness.transport.bodies["$HOST/v2.ts"] = ByteArray(20) { 2 }
        harness.transport.bodies["$HOST/good.mp4"] = FakeSeriesTransport.MP4
        harness.transport.segment = { file, _ -> SEGMENT.copy(audio = file.length() != 20L) }
        val silent = hlsStream("$HOST/video.m3u8").copy(audioTracks = listOf(MediaTrack("$HOST/audio.m3u8", "Japanese")))
        harness.streams = { listOf(silent, fileStream("$HOST/good.mp4")) }

        assertEquals(DrainResult(downloaded = 1), harness.drain())

        assertArrayEquals(FakeSeriesTransport.MP4, harness.saved().media.single().file().readBytes())
        assertFalse(pendingFolderLeft())
    }

    @Test fun `a direct file Media3 cannot read is skipped for the next stream, where the base saved it (ADR 0290)`() = runTest {
        val harness = Harness(this)
        harness.transport.bodies["$HOST/unread.mp4"] = NO_VIDEO
        harness.transport.bodies["$HOST/1.mp4"] = FakeSeriesTransport.MP4
        harness.transport.recognise = { file -> MediaFile("video/mp4", video = true, audio = true).takeUnless { file.length() == NO_VIDEO.size.toLong() } }
        harness.streams = { listOf(fileStream("$HOST/unread.mp4"), fileStream("$HOST/1.mp4")) }

        assertEquals(DrainResult(downloaded = 1), harness.drain())

        assertArrayEquals(FakeSeriesTransport.MP4, harness.saved().media.single().file().readBytes())
    }

    @Test fun `a stream whose body is a playlist is saved as HLS whatever its address and type say`() = runTest {
        val harness = Harness(this)
        val text = "#EXTM3U\n#EXT-X-ENDLIST\n"
        harness.transport.bodies["$HOST/play"] = text.encodeToByteArray()
        harness.transport.playlists[text] = media(segment("s1.ts"))
        harness.transport.bodies["$HOST/s1.ts"] = ByteArray(20) { 5 }
        harness.transport.recognise = { null }
        harness.streams = { listOf(fileStream("$HOST/play")) }

        assertEquals(DrainResult(downloaded = 1), harness.drain())

        val offline = (offlineEntryMedia(harness.saved().media) as EntryMedia.Streams).streams.single()
        assertEquals(HLS_MIME, offline.mime)
        assertTrue(offline.url.endsWith(".m3u8"))
        assertEquals(listOf("1.ts"), File(offline.url).readLines().filterNot { it.startsWith("#") })
    }

    @Test fun `a subtitle that is gone once the episode is re-resolved is dropped and the episode and its other subtitles still save (ADR 0255)`() = runTest {
        val harness = Harness(this)
        harness.transport.bodies["$HOST/1.mp4"] = FakeSeriesTransport.MP4
        harness.transport.bodies["$HOST/es.vtt"] = VTT
        harness.streams = { listOf(fileStream("$HOST/1.mp4", MediaTrack("$HOST/en.vtt", "English"), MediaTrack("$HOST/es.vtt", "Spanish"))) }

        assertEquals(DrainResult(downloaded = 1), harness.drain())

        assertEquals(2, harness.mediaCalls)
        val offline = (offlineEntryMedia(harness.saved().media) as EntryMedia.Streams).streams.single()
        assertEquals(listOf("Spanish"), offline.subtitles.map { it.label })
    }

    @Test fun `a subtitle still refused after re-resolving holds the episode rather than saving it without, where a gone one is dropped (ADR 0255)`() = runTest {
        val harness = Harness(this)
        harness.transport.bodies["$HOST/1.mp4"] = FakeSeriesTransport.MP4
        harness.transport.bodies["$HOST/en.vtt"] = VTT
        harness.transport.answer = { url -> if (url.endsWith("en.vtt")) throw HttpStatusException(403, url) }
        harness.streams = { listOf(fileStream("$HOST/1.mp4", MediaTrack("$HOST/en.vtt", "English"))) }

        assertEquals(DrainResult(downloaded = 0, retry = true), harness.drain())

        assertNull(harness.downloads.chapter(id, "/e1"))
        assertFalse(pendingFolderLeft())
    }

    @Test fun `a subtitle address that serves a web page is dropped, a real one beside it is kept`() = runTest {
        val harness = Harness(this)
        harness.transport.bodies["$HOST/1.mp4"] = FakeSeriesTransport.MP4
        harness.transport.bodies["$HOST/page"] = "<html><body>Not found</body></html>".encodeToByteArray()
        harness.transport.bodies["$HOST/ja"] = VTT
        harness.streams = { listOf(fileStream("$HOST/1.mp4", MediaTrack("$HOST/page", "English"), MediaTrack("$HOST/ja", "Japanese"))) }

        assertEquals(DrainResult(downloaded = 1), harness.drain())

        val offline = (offlineEntryMedia(harness.saved().media) as EntryMedia.Streams).streams.single()
        assertEquals(listOf("Japanese"), offline.subtitles.map { it.label })
        assertEquals(1, harness.mediaCalls)
    }

    @Test fun `a subtitle that fails in transit holds the episode for later rather than saving it without (ADR 0255)`() = runTest {
        val harness = Harness(this)
        harness.transport.bodies["$HOST/1.mp4"] = FakeSeriesTransport.MP4
        harness.transport.bodies["$HOST/en.vtt"] = VTT
        harness.transport.answer = { url -> if (url.endsWith(".vtt")) throw IOException("Lost") }
        harness.streams = { listOf(fileStream("$HOST/1.mp4", MediaTrack("$HOST/en.vtt", "English"))) }

        assertEquals(DrainResult(downloaded = 0, retry = true), harness.drain())

        assertEquals(DOWNLOAD_ATTEMPTS, harness.transport.requests.count { it == "$HOST/en.vtt" })
        assertEquals(1, harness.mediaCalls)
        assertNull(harness.downloads.chapter(id, "/e1"))
        assertEquals(ChapterDownload.Queued(null), harness.downloads.states(id).first()["/e1"])
    }

    @Test fun `a file that will not fit leaves the queue as failed and leaves no staging folder, where the base retried a full disk forever (ADR 0255)`() = runTest {
        val harness = Harness(this, FakeSeriesTransport(free = 10L * MIB))
        harness.transport.bodies["$HOST/1.mp4"] = FakeSeriesTransport.MP4
        harness.streams = { listOf(fileStream("$HOST/1.mp4")) }

        assertEquals(DrainResult(downloaded = 0, failed = listOf(ChapterName(id, "Title", "Ep. 1")), noSpace = true), harness.drain())

        assertFalse(pendingFolderLeft())
        assertEquals(emptyMap<String, ChapterDownload>(), harness.downloads.states(id).first())
    }

    @Test fun `a file fits when the free space covers its size plus the 64 MiB margin exactly`() = runTest {
        val harness = Harness(this, FakeSeriesTransport(free = FakeSeriesTransport.MP4.size + EpisodeDownloads.SPACE_MARGIN_BYTES))
        harness.transport.bodies["$HOST/1.mp4"] = FakeSeriesTransport.MP4
        harness.streams = { listOf(fileStream("$HOST/1.mp4")) }

        assertEquals(DrainResult(downloaded = 1), harness.drain())
    }

    @Test fun `a write failure on a nearly full disk fails the episode, where the base retried a full disk forever (ADR 0255)`() = runTest {
        val harness = Harness(this)
        harness.transport.serve("$HOST/index.m3u8", media(segment("s1.ts")))
        harness.transport.answer = { url -> if (url.endsWith(".ts")) harness.transport.fillUp() }
        harness.streams = { listOf(hlsStream("$HOST/index.m3u8")) }

        assertEquals(DrainResult(downloaded = 0, failed = listOf(ChapterName(id, "Title", "Ep. 1")), noSpace = true), harness.drain())

        assertFalse(pendingFolderLeft())
        assertEquals(1, harness.transport.requests.count { it == "$HOST/s1.ts" })
    }

    @Test fun `a write failure with plenty of free space stays queued, as it is not a full disk (ADR 0255)`() = runTest {
        val harness = Harness(this)
        harness.transport.bodies["$HOST/1.mp4"] = FakeSeriesTransport.MP4
        harness.transport.answer = { url -> if (url.endsWith(".mp4")) throw IOException("Broken") }
        harness.streams = { listOf(fileStream("$HOST/1.mp4")) }

        assertEquals(DrainResult(downloaded = 0, retry = true), harness.drain())

        assertEquals(ChapterDownload.Queued(null), harness.downloads.states(id).first()["/e1"])
    }

    @Test fun `a manga page that cannot be written on a nearly full disk fails the chapter, where the base retried a full disk forever (ADR 0255)`() = runTest {
        val harness = Harness(this)
        harness.transport.answer = { url -> if (url == "$HOST/p1.png") harness.transport.fillUp() }

        assertEquals(DrainResult(downloaded = 0, failed = listOf(ChapterName(id, "Title", "Page 1")), noSpace = true), harness.drain("/p1"))

        assertFalse(pendingFolderLeft())
        assertEquals(1, harness.transport.requests.count { it == "$HOST/p1.png" })
    }

    @Test fun `an HLS episode with more segments than an offline manifest can list fails before any segment is fetched, where the base fetched them all and retried (ADR 0255)`() = runTest {
        val harness = Harness(this)
        val segments = (1..OVERSIZED_SEGMENTS).map { segment("s$it.ts", sequence = it.toLong()) }
        segments.forEach { harness.transport.bodies[it.url] = ByteArray(10) { 3 } }
        harness.transport.serve("$HOST/index.m3u8", media(*segments.toTypedArray()))
        harness.streams = { listOf(hlsStream("$HOST/index.m3u8")) }

        assertEquals(DrainResult(downloaded = 0, failed = listOf(ChapterName(id, "Title", "Ep. 1"))), harness.drain())

        assertTrue(harness.transport.requests.none { it.endsWith(".ts") })
        assertFalse(pendingFolderLeft())
    }

    @Test fun `an HLS episode reports progress from the start to a full bar`() = runTest {
        val harness = Harness(this)
        val segments = (1..4).map { segment("s$it.ts") }
        segments.forEach { harness.transport.bodies[it.url] = ByteArray(10) { 3 } }
        harness.transport.serve("$HOST/index.m3u8", media(*segments.toTypedArray()))
        harness.streams = { listOf(hlsStream("$HOST/index.m3u8")) }
        val fractions = mutableListOf<Float?>()

        harness.drain { fractions += it.fraction }

        assertEquals(0f, fractions.first())
        assertEquals(1f, fractions.last())
        assertEquals(fractions.filterNotNull().sorted(), fractions.filterNotNull())
        assertTrue(fractions.size > 2)
    }

    private fun root() = folder.root.resolve("downloads")

    private fun pendingFolderLeft() = root().walk().any { it.name.startsWith(".pending-") }

    private fun ImageRef.file() = File(checkNotNull(localPath))

    private fun FakeSeriesTransport.fillUp(): Nothing {
        free = 1L
        throw IOException("ENOSPC")
    }

    private fun FakeSeriesTransport.streams404(url: String) {
        bodies.remove(url)
    }

    private fun FakeSeriesTransport.serve(url: String, playlist: HlsPlaylist) {
        val text = "#EXTM3U\n#$url\n"
        bodies[url] = text.encodeToByteArray()
        playlists[text] = playlist
    }

    private fun media(vararg segments: HlsSegment) = HlsMedia(segments.toList(), ended = true, protected = false)

    private fun segment(name: String, sequence: Long = 0, key: HlsKey? = null, range: LongRange? = null) =
        HlsSegment("$HOST/$name", range, 4_000_000, 0, sequence, null, key)

    private fun hlsStream(url: String) = MediaStream(url, "1080p", mime = HLS_MIME)

    private fun fileStream(url: String, vararg subtitles: MediaTrack) = MediaStream(url, "1080p", subtitles = subtitles.toList())

    private fun encrypt(plain: ByteArray, key: ByteArray, iv: ByteArray): ByteArray =
        Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }.doFinal(plain)

    private fun sequenceIv(sequence: Long): ByteArray = ByteBuffer.allocate(16).putLong(8, sequence).array()

    private class AppendingTransport(var failures: Int) : FakeSeriesTransport() {
        override fun write(into: File, bytes: ByteArray) {
            into.appendBytes(bytes)
            if (failures-- > 0) throw IOException("Lost")
        }
    }

    private inner class Harness(scope: TestScope, val transport: FakeSeriesTransport = FakeSeriesTransport()) {
        var streams: () -> List<MediaStream> = { emptyList() }
        var mediaCalls = 0
        val store = OfflineMediaStore(root(), StandardTestDispatcher(scope.testScheduler))
        val downloads = SeriesDownloads(
            store = store,
            queueFile = folder.root.resolve("queue.json"),
            repository = StoredSeriesFake(listOf(StoredSeries(Series(id, "Title"))), entries),
            source = { key ->
                MediaSource(key) { entry ->
                    mediaCalls++
                    if (entry.address == "/p1") EntryMedia.Pages(listOf(ImageRef(url = "$HOST/p1.png", localPath = null, mime = null))) else EntryMedia.Streams(streams())
                }
            },
            covers = { null },
            transport = transport,
            scheduler = object : DownloadScheduler {
                override suspend fun schedule(automatic: Boolean) = Unit

                override suspend fun ensureScheduled(automatic: Boolean) = Unit
            },
            deleteAfterReading = { false },
            files = AtomicJsonFileStore(StandardTestDispatcher(scope.testScheduler)),
        )

        suspend fun drain(entry: String = "/e1", onProgress: suspend (DrainProgress) -> Unit = {}): DrainResult {
            downloads.download(id, listOf(entry))
            return downloads.drain(automatic = false, onProgress)
        }

        suspend fun saved(entry: String = "/e1"): Post = checkNotNull(downloads.chapter(id, entry))
    }

    private companion object {
        const val HOST = "https://video.test"
        const val MIB = 1024L * 1024
        const val OVERSIZED_SEGMENTS = 60_000
        val NO_VIDEO = FakeSeriesTransport.MP4 + byteArrayOf(9)
        val VTT = "WEBVTT\n\n00:00.000 --> 00:01.000\nHi\n".encodeToByteArray()
        val SEGMENT = MediaFile("video/mp2t", video = true, audio = true)
    }
}
