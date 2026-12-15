package com.theoriacodex.extensionhost

import com.sun.net.httpserver.Headers as ServerHeaders
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.SeriesEntry
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import okhttp3.Headers.Companion.headersOf
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ExtensionStreamsTest {
    private val received = CopyOnWriteArrayList<ServerHeaders>()
    private val threads = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = threads
        createContext("/") { exchange ->
            received += exchange.requestHeaders
            val allowed = exchange.requestHeaders.getFirst("X-Site-Pass") == "granted"
            val from = exchange.requestHeaders.getFirst("Range")?.removeSurrounding("bytes=", "-")?.toInt()
            exchange.sendResponseHeaders(if (!allowed) 403 else if (from != null) 206 else 200, if (allowed) 0 else -1)
            if (allowed) exchange.responseBody.use { body ->
                EPISODE.drop(from ?: 0).forEach { byte ->
                    body.write(byte.code)
                    body.flush()
                    if (exchange.requestURI.path == "/slow.mp4") Thread.sleep(CALL_TIMEOUT_MS / 2)
                }
            }
            exchange.close()
        }
        start()
    }

    private val images = ExtensionImages()
    private val source = GuardedSource()
    private val player = OkHttpClient.Builder().addInterceptor(images).build()

    @After
    fun stop() {
        server.stop(0)
        threads.shutdownNow()
    }

    @Test
    fun `an episode is fetched by its extension's own client, and the header naming the source never leaves the app (ADR 0116)`() {
        publish()

        val stream = stream("/episode.mp4")

        assertEquals(EPISODE, play(stream).use { it.body.string() })
        assertEquals(403, play(stream.copy(headers = stream.headers - ExtensionImages.STREAM_SOURCE)).use { it.code })

        assertEquals(listOf("https://anime.example/", "https://anime.example/"), received.map { it.getFirst("Referer") })
        assertEquals(emptyList<String>(), sourceNamesReceived())
    }

    @Test
    fun `an episode whose extension is not on is asked for by the app's client, still without the header naming the source (ADR 0116)`() {
        assertEquals(403, play(stream("/episode.mp4")).use { it.code })

        assertEquals("https://anime.example/", received.single().getFirst("Referer"))
        assertEquals(emptyList<String>(), sourceNamesReceived())
    }

    @Test
    fun `an extension cannot name another source in its own stream headers (ADR 0116)`() {
        source.videoHeaders = headersOf(ExtensionImages.STREAM_SOURCE.lowercase(), "custom_aniyomi_8", "Referer", "https://anime.example/")

        assertEquals(mapOf("Referer" to "https://anime.example/", ExtensionImages.STREAM_SOURCE to "custom_aniyomi_7"), stream("/episode.mp4").headers)
    }

    @Test
    fun `an episode's byte range reaches the server unchanged through its extension's client (ADR 0116)`() {
        publish()

        play(stream("/episode.mp4"), "Range" to "bytes=3-").use { response ->
            assertEquals(206, response.code)
            assertEquals("sode", response.body.string())
        }

        assertEquals("bytes=3-", received.single().getFirst("Range"))
    }

    @Test
    fun `an episode that takes longer than its extension's call limit is not cut off (ADR 0116)`() {
        publish()

        assertEquals(EPISODE, play(stream("/slow.mp4")).use { it.body.string() })
    }

    private fun sourceNamesReceived() = received.flatMap { it.keys }.filter { it.equals(ExtensionImages.STREAM_SOURCE, ignoreCase = true) }

    private fun publish() = images.publish(listOf(AniyomiKind.hosted(source, HostServices(images))))

    private fun stream(path: String): MediaStream = runBlocking {
        source.video = Video("http://127.0.0.1:${server.address.port}$path", "1080p", headers = source.videoHeaders)
        (AniyomiSeriesSource(source, HostServices(images)).media(SeriesEntry("/e/1", "Episode 1")) as EntryMedia.Streams).streams.single()
    }

    private fun play(stream: MediaStream, vararg extra: Pair<String, String>): Response =
        player.newCall(Request.Builder().url(stream.url).headers((stream.headers + extra).toHeaders()).build()).execute()

    private class GuardedSource : AnimeHttpSource() {
        lateinit var video: Video
        var videoHeaders = headersOf("Referer", "https://anime.example/")
        override val id = 7L
        override val name = "Guarded"
        override val lang = "en"
        override val baseUrl = "https://anime.example"
        override val supportsLatest = false
        override val client: OkHttpClient = OkHttpClient.Builder()
            .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("X-Site-Pass", "granted").build()) }
            .build()

        override fun headersBuilder() = Headers.Builder()

        override suspend fun getHosterList(episode: SEpisode): List<Hoster> = listOf(Hoster(hosterName = "Only", videoList = listOf(video)))
    }

    private companion object {
        const val EPISODE = "episode"
        const val CALL_TIMEOUT_MS = 300L
    }
}
