package com.theoriacodex.app.media

import android.app.Application
import com.theoriacodex.app.viewer.FixtureRoute
import com.theoriacodex.app.viewer.STREAM_FIXTURE_HEADERS
import com.theoriacodex.app.viewer.StreamFixtureServer
import com.theoriacodex.data.repository.BodyTooLarge
import com.theoriacodex.data.repository.ChapterUnavailable
import com.theoriacodex.data.repository.FetchedText
import com.theoriacodex.data.repository.HlsInit
import com.theoriacodex.data.repository.HlsKey
import com.theoriacodex.data.repository.HlsMedia
import com.theoriacodex.data.repository.HlsMultivariant
import com.theoriacodex.data.repository.HlsRendition
import com.theoriacodex.data.repository.HlsVariant
import com.theoriacodex.data.repository.HttpStatusException
import com.theoriacodex.data.repository.NoSpaceLeft
import com.theoriacodex.data.repository.Opened
import com.theoriacodex.data.repository.Resume
import com.theoriacodex.data.repository.TransitFailed
import com.theoriacodex.data.repository.UnsupportedAddress
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.app.network.AppHttpClients
import com.theoriacodex.sources.http.HostOutageTracker
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.CookieJar
import okhttp3.Request
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SeriesHttpTransportTest {
    @get:Rule val folder = TemporaryFolder()

    private val video = ByteArray(300_000) { (it % 251).toByte() }
    private val routes = mapOf(
        "/v.mp4" to FixtureRoute.Body(video),
        "/moved" to FixtureRoute.Redirect("/v.mp4"),
        "/list.m3u8" to FixtureRoute.Body("#EXTM3U\n".repeat(10).toByteArray()),
    )

    private fun transport() = SeriesHttpTransport(OkHttpClient(), folder.root)

    @Test fun `a file arrives whole with the stream's headers, reports its length first and its effective address after a redirect`() = runTest {
        StreamFixtureServer(routes).use { server ->
            val into = folder.newFile()
            val reports = mutableListOf<Pair<Long, Long?>>()

            val fetched = transport().file("${server.base}/moved", STREAM_FIXTURE_HEADERS, into) { done, total -> reports += done to total }

            assertArrayEquals(video, into.readBytes())
            assertEquals("${server.base}/v.mp4", fetched.url)
            assertEquals(0L to video.size.toLong(), reports.first())
            assertEquals(video.size.toLong() to video.size.toLong(), reports.last())
            assertTrue(server.requests.all { it.authorised })
        }
    }

    @Test fun `a segment's byte range is fetched as exactly that slice`() = runTest {
        StreamFixtureServer(routes).use { server ->
            val into = folder.newFile()

            transport().file("${server.base}/v.mp4", STREAM_FIXTURE_HEADERS, into, range = 1_000L until 5_000L)

            assertArrayEquals(video.copyOfRange(1_000, 5_000), into.readBytes())
            assertEquals("bytes=1000-4999", server.ranges.single())
        }
    }

    @Test fun `an answer that names an expired address carries its status`() = runTest {
        StreamFixtureServer(routes).use { server ->
            val forbidden = runCatching { transport().file("${server.base}/v.mp4", emptyMap(), folder.newFile()) }.exceptionOrNull()
            val gone = runCatching { transport().text("${server.base}/missing", STREAM_FIXTURE_HEADERS, 1_000) }.exceptionOrNull()

            assertEquals(403, (forbidden as HttpStatusException).code)
            assertTrue(forbidden.expired)
            assertEquals(404, (gone as HttpStatusException).code)
        }
    }

    @Test fun `a body over its limit is refused`() = runTest {
        StreamFixtureServer(routes).use { server ->
            val large = runCatching { transport().text("${server.base}/list.m3u8", STREAM_FIXTURE_HEADERS, 20) }.exceptionOrNull()

            assertTrue(large is BodyTooLarge)
        }
    }

    @Test fun `a whole file or text answered with only part of it is refused, and a stream's own Range header is not sent with it, where the base saved the part as complete (ADR 0255)`() = runTest {
        val sent = mutableListOf<String?>()
        fun partial(contentRange: String, size: Int = 100) = SeriesHttpTransport(
            OkHttpClient.Builder().addInterceptor { chain ->
                sent += chain.request().header("Range")
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(206).message("Partial")
                    .header("Content-Range", contentRange).body(ByteArray(size).toResponseBody()).build()
            }.build(),
            folder.root,
        )
        val range = mapOf("Range" to "bytes=0-99")

        val failures = listOf(
            runCatching { partial("bytes 0-99/1000").file("https://video.test/e.mp4", range, folder.newFile()) },
            runCatching { partial("bytes 0-999/1000").file("https://video.test/e.mp4", range, folder.newFile()) },
            runCatching { partial("bytes 0-99/1000").text("https://video.test/e.m3u8", range, 10_000) },
            runCatching { partial("bytes 0-999/1000").text("https://video.test/e.m3u8", range, 10_000) },
            runCatching { partial("bytes 0-99/100", size = 120).file("https://video.test/e.mp4", emptyMap(), folder.newFile()) },
            runCatching { partial("bytes 0-49/1000").file("https://video.test/s.ts", emptyMap(), folder.newFile(), range = 0L until 100L) },
        ).map { it.exceptionOrNull() }

        failures.forEach { assertTrue(it.toString(), it is TransitFailed) }
        assertEquals(List<String?>(5) { null } + "bytes=0-99", sent)
    }

    @Test fun `a partial answer that ends at or past the total it declares is refused (ADR 0290)`() = runTest {
        fun partial(contentRange: String) = SeriesHttpTransport(
            OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(206).message("Partial")
                    .header("Content-Range", contentRange).body(ByteArray(100).toResponseBody()).build()
            }.build(),
            folder.root,
        )
        val segment = 0L until 100L

        val refused = listOf("bytes 0-99/50", "bytes 0-99/99").map { runCatching { partial(it).file("https://video.test/s.ts", emptyMap(), folder.newFile(), range = segment) }.exceptionOrNull() }
        val kept = listOf("bytes 0-99/100", "bytes 0-99/*").map { runCatching { partial(it).file("https://video.test/s.ts", emptyMap(), folder.newFile(), range = segment) }.exceptionOrNull() }

        refused.forEach { assertTrue(it.toString(), it is TransitFailed) }
        assertEquals(listOf(null, null), kept)
    }

    @Test fun `a resumed request sends Range and If-Range and appends only an exact continuation from the same origin, and anything else is fetched whole (ADR 0298)`() = runTest {
        val tag = "\"v1\""
        StreamFixtureServer(mapOf("/v.mp4" to FixtureRoute.Tagged(video, tag))).use { elsewhere ->
            val routes = mapOf("/v.mp4" to FixtureRoute.Tagged(video, tag), "/moved" to FixtureRoute.Redirect("${elsewhere.base}/v.mp4"))
            StreamFixtureServer(routes).use { server ->
                val size = video.size.toLong()
                suspend fun resumed(resume: Resume, path: String = "/v.mp4"): Long {
                    server.ranges.clear()
                    val into = folder.newFile().apply { writeBytes(video.copyOf(2_000)) }
                    val opened = mutableListOf<Opened>()
                    val reports = mutableListOf<Long>()
                    transport().file("${server.base}$path", STREAM_FIXTURE_HEADERS, into, resume = resume, onOpen = { opened += it }) { done, _ -> reports += done }
                    assertArrayEquals(video, into.readBytes())
                    assertEquals(opened.single().resumedFrom to size, reports.first() to reports.last())
                    assertEquals(tag to size, opened.single().validator to opened.single().total)
                    return opened.single().resumedFrom
                }

                val exact = Resume(offset = 1_000, validator = tag, total = size, origin = server.base)
                assertEquals(1_000L, resumed(exact))
                assertEquals(listOf("bytes=1000-"), server.ranges.toList())
                assertEquals(tag, server.receivedHeaders.last()["if-range"])

                assertEquals(0L, resumed(exact.copy(validator = "\"v0\"")))
                assertEquals(listOf("bytes=1000-"), server.ranges.toList())

                for (other in listOf(exact.copy(total = size + 1), exact.copy(offset = size), exact.copy(origin = elsewhere.base))) {
                    assertEquals(0L, resumed(other))
                    assertEquals(listOf("bytes=${other.offset}-", null), server.ranges.toList())
                }
                assertEquals(0L, resumed(exact, "/moved"))
                assertEquals(listOf("bytes=1000-", null), server.ranges.toList())

                val segment = folder.newFile()
                transport().file("${server.base}/v.mp4", STREAM_FIXTURE_HEADERS, segment, range = 1_000L until 5_000L, resume = exact)
                assertArrayEquals(video.copyOfRange(1_000, 5_000), segment.readBytes())
                assertNull(server.receivedHeaders.last()["if-range"])
            }
        }
    }

    @Test fun `a strong ETag or a settled Last-Modified is a validator, and a weak ETag or a fresh Last-Modified is not (ADR 0298)`() = runTest {
        suspend fun validator(vararg headers: Pair<String, String>): String? {
            val answering = SeriesHttpTransport(
                OkHttpClient.Builder().addInterceptor { chain ->
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture").body(ByteArray(100).toResponseBody())
                        .apply { headers.forEach { (name, value) -> header(name, value) } }.build()
                }.build(),
                folder.root,
            )
            var opened: Opened? = null
            answering.file("https://video.test/e.mp4", emptyMap(), folder.newFile(), onOpen = { opened = it })
            return checkNotNull(opened).validator
        }
        val modified = "Last-Modified" to "Tue, 15 Dec 2026 10:00:00 GMT"
        val settled = "Date" to "Tue, 15 Dec 2026 10:01:00 GMT"
        val fresh = "Date" to "Tue, 15 Dec 2026 10:00:59 GMT"

        assertEquals("\"v1\"", validator("ETag" to "\"v1\"", modified, settled))
        assertEquals(modified.second, validator("ETag" to "W/\"v1\"", modified, settled))
        assertEquals(modified.second, validator(modified, settled))
        assertEquals(List<String?>(4) { null }, listOf(validator("ETag" to "W/\"v1\"", modified, fresh), validator(modified, fresh), validator(modified), validator()))
    }

    @Test fun `an inline data key is read without a request, within the same size cap (ADR 0290)`() = runTest {
        val offline = SeriesHttpTransport(OkHttpClient.Builder().addInterceptor { throw IOException("No request was expected") }.build(), folder.root)
        val address = "data:text/plain;base64,AAECAwQFBgcICQoLDA0ODw=="

        val key = offline.text(address, STREAM_FIXTURE_HEADERS, 64)
        val large = runCatching { offline.text(address, emptyMap(), 8) }.exceptionOrNull()
        val malformed = runCatching { offline.text("DATA:text/plain;base64", emptyMap(), 64) }.exceptionOrNull()

        assertArrayEquals(ByteArray(16) { it.toByte() }, key.bytes)
        assertTrue(large.toString(), large is BodyTooLarge)
        assertTrue(malformed.toString(), malformed is UnsupportedAddress)
    }

    @Test fun `only network failures count as transit, so a caller's own failure and a page's status pass through untouched (ADR 0255)`() = runTest {
        fun answering(code: Int) = SeriesHttpTransport(
            OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("Fixture").body(ByteArray(100).toResponseBody()).build()
            }.build(),
            folder.root,
        )
        val unreachable = SeriesHttpTransport(OkHttpClient.Builder().addInterceptor { throw IOException("Connection reset") }.build(), folder.root)

        val full = runCatching { answering(200).file("https://video.test/e.mp4", emptyMap(), folder.newFile()) { _, _ -> throw NoSpaceLeft() } }.exceptionOrNull()
        val busy = runCatching { answering(503).page("https://pages.test/1", folder.newFile()) }.exceptionOrNull()
        val reset = runCatching { unreachable.page("https://pages.test/1", folder.newFile()) }.exceptionOrNull()

        assertTrue(full.toString(), full is NoSpaceLeft)
        assertEquals(503, (busy as HttpStatusException).code)
        assertTrue(reset.toString(), reset is TransitFailed)
    }

    @Test fun `a page answered 429, with or without Retry-After, holds its host so the next page sends nothing, while pictures the user opens still load (ADR 0050)`() = runTest {
        for (wait in listOf(null, "120")) {
            val hits = AtomicInteger()
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/") { exchange ->
                    hits.incrementAndGet()
                    val limited = exchange.requestURI.path == "/1.jpg"
                    wait?.takeIf { limited }?.let { exchange.responseHeaders.add("Retry-After", it) }
                    exchange.sendResponseHeaders(if (limited) 429 else 200, -1)
                    exchange.close()
                }
                start()
            }
            try {
                val base = "http://127.0.0.1:${server.address.port}"
                val outages = HostOutageTracker()
                val clients = AppHttpClients(CookieJar.NO_COOKIES, outages = outages)
                val transport = SeriesHttpTransport(clients.downloads, folder.root)

                val failures = listOf("1.jpg", "2.jpg").map { runCatching { transport.page("$base/$it", folder.newFile()) }.exceptionOrNull() }
                val opened = clients.images.newCall(Request.Builder().url("$base/2.jpg").build()).execute().use { it.code }

                assertEquals(listOf(429, 429), failures.map { (it as? HttpStatusException)?.code })
                assertEquals(200, opened)
                assertEquals(2, hits.get())
                assertTrue(outages.isRateLimited(base))
            } finally {
                server.stop(0)
            }
        }
    }

    @Test fun `a multivariant playlist maps its variants and audio renditions, leaving out seek-preview variants`() {
        val text = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Japanese",DEFAULT=YES,URI="audio/ja.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="English",URI="audio/en.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=800000,CODECS="avc1.64001f,mp4a.40.2",RESOLUTION=1280x720,AUDIO="aud"
            720/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=300000,RESOLUTION=640x360
            360/index.m3u8
            #EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=50000,RESOLUTION=640x360,URI="360/iframes.m3u8"
        """.trimIndent()

        val parsed = transport().playlist(text, "https://cdn.test/show/master.m3u8") as HlsMultivariant

        assertEquals(
            listOf(
                HlsVariant("https://cdn.test/show/720/index.m3u8", 800_000, "aud", "avc1.64001f,mp4a.40.2", "1280x720"),
                HlsVariant("https://cdn.test/show/360/index.m3u8", 300_000, null, null, "640x360"),
            ),
            parsed.variants,
        )
        assertEquals(
            listOf(
                HlsRendition("https://cdn.test/show/audio/ja.m3u8", "aud", "Japanese", default = true),
                HlsRendition("https://cdn.test/show/audio/en.m3u8", "aud", "English", default = false),
            ),
            parsed.audio,
        )
    }

    @Test fun `an audio rendition muxed into the video keeps its place and default flag without an address (ADR 0255)`() {
        val text = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Japanese",DEFAULT=YES,AUTOSELECT=YES
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="English",URI="audio/en.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=800000,CODECS="avc1.64001f,mp4a.40.2",RESOLUTION=1280x720,AUDIO="aud"
            720/index.m3u8
        """.trimIndent()

        val parsed = transport().playlist(text, "https://cdn.test/show/master.m3u8") as HlsMultivariant

        assertEquals(
            listOf(
                HlsRendition(null, "aud", "Japanese", default = true),
                HlsRendition("https://cdn.test/show/audio/en.m3u8", "aud", "English", default = false),
            ),
            parsed.audio,
        )
    }

    @Test fun `audio renditions come from the parsed playlist, so a variable group and a commented-out line read correctly (ADR 0290)`() {
        val text = """
            #EXTM3U
            #EXT-X-DEFINE:NAME="g",VALUE="aud"
            # #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Old",DEFAULT=YES,URI="audio/old.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="{${'$'}g}",NAME="Japanese",DEFAULT=YES,AUTOSELECT=YES,URI="audio/ja.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=800000,CODECS="avc1.64001f,mp4a.40.2",RESOLUTION=1280x720,AUDIO="{${'$'}g}"
            720/index.m3u8
        """.trimIndent()

        val parsed = transport().playlist(text, "https://cdn.test/show/master.m3u8") as HlsMultivariant

        assertEquals("aud", parsed.variants.single().audioGroup)
        assertEquals(listOf(HlsRendition("https://cdn.test/show/audio/ja.m3u8", "aud", "Japanese", default = true)), parsed.audio)
    }

    @Test fun `subtitle renditions and each variant's subtitle group come from the parsed playlist (ADR 0298)`() {
        val text = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="subs/en.m3u8"
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="Signs",URI="subs/signs.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=1280x720,SUBTITLES="subs"
            720/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=300000,RESOLUTION=640x360
            360/index.m3u8
        """.trimIndent()

        val parsed = transport().playlist(text, "https://cdn.test/show/master.m3u8") as HlsMultivariant

        assertEquals(listOf("subs", null), parsed.variants.map { it.subtitleGroup })
        assertEquals(
            listOf(
                HlsRendition("https://cdn.test/show/subs/en.m3u8", "subs", "English", default = true, language = "en"),
                HlsRendition("https://cdn.test/show/subs/signs.m3u8", "subs", "Signs", default = false),
            ),
            parsed.subtitles,
        )
    }

    @Test fun `a WebVTT segment needs its header but no cue, and an error page is not one (ADR 0298)`() {
        fun readable(text: String) = transport().webvttSegment(text.encodeToByteArray())

        assertTrue(readable("\uFEFFWEBVTT - English\nX-TIMESTAMP-MAP=MPEGTS:126000,LOCAL:00:00:00.000\n"))
        assertFalse(readable("<html>WEBVTT</html>"))
        assertFalse(readable(""))
    }

    @Test fun `a child playlist resolves variables imported from its parent (ADR 0290)`() {
        val parent = FetchedText(
            "https://cdn.test/show/master.m3u8",
            "#EXTM3U\n#EXT-X-DEFINE:NAME=\"token\",VALUE=\"abc\"\n#EXT-X-STREAM-INF:BANDWIDTH=800000\n720/index.m3u8?t={${'$'}token}\n".encodeToByteArray(),
        )
        val child = "#EXTM3U\n#EXT-X-DEFINE:IMPORT=\"token\"\n#EXT-X-TARGETDURATION:4\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:4.0,\ns1.ts?t={${'$'}token}\n#EXT-X-ENDLIST\n"

        val parsed = transport().playlist(child, "https://cdn.test/show/720/index.m3u8?t=abc", parent) as HlsMedia

        assertEquals("https://cdn.test/show/720/s1.ts?t=abc", parsed.segments.single().url)
    }

    @Test fun `a media playlist resolves segments, keys, init segments and byte ranges against its address`() {
        val text = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-TARGETDURATION:4
            #EXT-X-MEDIA-SEQUENCE:9
            #EXT-X-KEY:METHOD=AES-128,URI="../keys/k1",IV=0x0000000000000000000000000000000A
            #EXT-X-MAP:URI="init.mp4",BYTERANGE="700@0"
            #EXTINF:4.0,
            #EXT-X-BYTERANGE:1000@700
            media.m4s
            #EXT-X-DISCONTINUITY
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:2.5,
            https://other.test/s2.m4s
            #EXT-X-ENDLIST
        """.trimIndent()

        val parsed = transport().playlist(text, "https://cdn.test/show/720/index.m3u8") as HlsMedia
        val (first, second) = parsed.segments

        assertTrue(parsed.ended)
        assertFalse(parsed.protected)
        assertEquals("https://cdn.test/show/720/media.m4s", first.url)
        assertEquals(700L until 1_700L, first.range)
        assertEquals(4_000_000L, first.durationUs)
        assertEquals(9L, first.sequence)
        assertEquals(HlsKey("https://cdn.test/show/keys/k1", "0x0000000000000000000000000000000A"), first.key)
        assertEquals(HlsInit("https://cdn.test/show/720/init.mp4", 0L until 700L, first.key), first.init)
        assertEquals("https://other.test/s2.m4s", second.url)
        assertEquals(null, second.key)
        assertEquals(10L, second.sequence)
        assertEquals(first.discontinuity + 1, second.discontinuity)
    }

    @Test fun `a live, VOD, sample-encrypted, foreign-key or gapped playlist says so (ADR 0255)`() {
        val live = transport().playlist("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4.0,\na.ts\n", "https://cdn.test/live.m3u8") as HlsMedia
        val sampled = transport().playlist(
            "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://key\",KEYFORMAT=\"identity\"\n#EXTINF:4.0,\na.ts\n#EXT-X-ENDLIST\n",
            "https://cdn.test/drm.m3u8",
        ) as HlsMedia

        val foreign = transport().playlist(
            "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-KEY:METHOD=AES-128,URI=\"https://keys.test/k\",KEYFORMAT=\"com.vendor.drm\"\n#EXTINF:4.0,\na.ts\n#EXT-X-ENDLIST\n",
            "https://cdn.test/vendor.m3u8",
        ) as HlsMedia
        val gapped = transport().playlist(
            "#EXTM3U\n#EXT-X-VERSION:8\n#EXT-X-TARGETDURATION:4\n#EXTINF:4.0,\na.ts\n#EXT-X-GAP\n#EXTINF:4.0,\nb.ts\n#EXT-X-ENDLIST\n",
            "https://cdn.test/gap.m3u8",
        ) as HlsMedia

        val vod = transport().playlist("#EXTM3U\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-TARGETDURATION:4\n#EXTINF:4.0,\na.ts\n", "https://cdn.test/vod.m3u8") as HlsMedia

        assertFalse(live.ended)
        assertTrue(vod.ended)
        assertTrue(sampled.protected)
        assertTrue(foreign.protected)
        assertTrue(gapped.gaps)
        assertEquals(null, transport().playlist("not a playlist", "https://cdn.test/x.m3u8"))
    }
}
