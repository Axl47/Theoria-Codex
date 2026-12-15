package eu.kanade.tachiyomi.animesource.online

import com.theoriacodex.extensionhost.answering
import com.theoriacodex.extensionhost.assertFailsWith
import com.theoriacodex.extensionhost.cannedResponse
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.NetworkHelper
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uy.kohesive.injekt.Injekt

class AnimeHttpSourceTest {
    private val requested = CopyOnWriteArrayList<Request>()
    private val closed = CopyOnWriteArrayList<String>()
    private var status = 200
    private var body: (Request) -> String = { it.url.encodedPath }

    @Before
    fun bindClient() {
        val client = OkHttpClient.Builder()
            .addInterceptor(
                answering { request ->
                    requested += request
                    val response = cannedResponse(request, body = body(request), code = status)
                    response.newBuilder().body(ClosingBody(response.body) { closed += request.url.encodedPath }).build()
                },
            )
            .build()
        Injekt.bind(NetworkHelper::class.java, NetworkHelper(client) { "test-agent" })
    }

    @Test
    @Suppress("DEPRECATION")
    fun `each call sends its own request and parses that response`() = runTest {
        val source = TestAnimeSource()
        val anime = anime("/a")
        val episode = episode("/e")

        val parsed = listOf(
            source.getPopularAnime(1).animes.single().url,
            source.getLatestUpdates(2).animes.single().url,
            source.getSearchAnime(3, "q", AnimeFilterList()).animes.single().url,
            source.getAnimeDetails(anime).url,
            source.getEpisodeList(anime).single().url,
            source.getSeasonList(anime).single().url,
            source.getHosterList(episode).single().hosterUrl,
            source.getVideoList(Hoster(hosterUrl = "/h")).single().videoUrl,
            source.getVideoList(episode).single().videoUrl,
            source.getVideoUrl(Video(url = "/v", quality = "720p", videoUrl = null)),
        )

        val paths = listOf(
            "/popular/1", "/latest/2", "/search/3/q", "/details/a", "/episodes/a", "/seasons/a",
            "/hosters/e", "/videos/hoster/h", "/videos/episode/e", "/video-url/v",
        )
        assertEquals(paths, requested.map { it.url.encodedPath })
        assertEquals(paths, parsed)
        assertEquals(paths, closed)
    }

    @Test
    @Suppress("DEPRECATION")
    fun `default requests use the base URL, the hoster's URL and the video's page URL with the source's headers`() = runTest {
        val source = DefaultsSource()
        val anime = anime("/series/1")
        val episode = episode("/series/1/ep/2")

        source.getAnimeDetails(anime)
        source.getEpisodeList(anime)
        source.getSeasonList(anime)
        source.getHosterList(episode)
        source.getVideoList(Hoster(hosterUrl = "https://host.test/embed/9"))
        source.getVideoList(episode)
        source.getVideoUrl(Video(url = "https://cdn.test/page/3", quality = "720p", videoUrl = null))

        assertEquals(
            listOf(
                "https://anime.test/series/1",
                "https://anime.test/series/1",
                "https://anime.test/series/1",
                "https://anime.test/series/1/ep/2",
                "https://host.test/embed/9",
                "https://anime.test/series/1/ep/2",
                "https://cdn.test/page/3",
            ),
            requested.map { it.url.toString() },
        )
        assertEquals(List(requested.size) { "test-agent" }, requested.map { it.header("User-Agent") })
    }

    @Test
    fun `details come back marked initialized`() = runTest {
        assertTrue(TestAnimeSource().getAnimeDetails(anime("/a")).initialized)
    }

    @Test
    fun `a non-2xx response throws HttpException with its code and closes the body`() = runTest {
        status = 503

        val failure = assertFailsWith<HttpException> { TestAnimeSource().getPopularAnime(1) }

        assertEquals(503, failure.code)
        assertEquals(listOf("/popular/1"), closed)
    }

    @Test
    fun `a step the source leaves out fails with the unsupported message after closing the response`() = runTest {
        val failure = assertFailsWith<UnsupportedOperationException> { DefaultsSource().getPopularAnime(1) }

        assertEquals("The source implements neither this step nor the call that uses it", failure.message)
        assertEquals(listOf("/popular/1"), closed)
    }

    @Test
    fun `a parsed source reads a listing page through its selectors`() = runTest {
        body = { """<div class="item"><a href="/a/1">One</a></div><div class="item"><a href="/a/2">Two</a></div><a class="next"></a>""" }

        val page = ListingSource().getPopularAnime(1)

        assertEquals(listOf("/a/1" to "One", "/a/2" to "Two"), page.animes.map { it.url to it.title })
        assertTrue(page.hasNextPage)
    }

    private class ClosingBody(private val delegate: ResponseBody, private val onClose: () -> Unit) : ResponseBody() {
        override fun contentType() = delegate.contentType()

        override fun contentLength() = delegate.contentLength()

        override fun source() = delegate.source()

        override fun close() {
            onClose()
            delegate.close()
        }
    }

    private class TestAnimeSource : AnimeHttpSource() {
        override val name = "Test"
        override val lang = "en"
        override val baseUrl = "https://anime.test"
        override val supportsLatest = true

        override fun popularAnimeRequest(page: Int) = GET("$baseUrl/popular/$page")

        override fun popularAnimeParse(response: Response) = page(response)

        override fun latestUpdatesRequest(page: Int) = GET("$baseUrl/latest/$page")

        override fun latestUpdatesParse(response: Response) = page(response)

        override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList) = GET("$baseUrl/search/$page/$query")

        override fun searchAnimeParse(response: Response) = page(response)

        override fun animeDetailsRequest(anime: SAnime) = GET("$baseUrl/details${anime.url}")

        override fun animeDetailsParse(response: Response) = anime(response.body.string())

        override fun episodeListRequest(anime: SAnime) = GET("$baseUrl/episodes${anime.url}")

        override fun episodeListParse(response: Response) = listOf(episode(response.body.string()))

        override fun seasonListRequest(anime: SAnime) = GET("$baseUrl/seasons${anime.url}")

        override fun seasonListParse(response: Response) = listOf(anime(response.body.string()))

        override fun hosterListRequest(episode: SEpisode) = GET("$baseUrl/hosters${episode.url}")

        override fun hosterListParse(response: Response) = listOf(Hoster(hosterUrl = response.body.string()))

        override fun videoListRequest(hoster: Hoster) = GET("$baseUrl/videos/hoster${hoster.hosterUrl}")

        override fun videoListParse(response: Response, hoster: Hoster) = listOf(Video(videoUrl = response.body.string()))

        override fun videoListRequest(episode: SEpisode) = GET("$baseUrl/videos/episode${episode.url}")

        override fun videoListParse(response: Response) = listOf(Video(videoUrl = response.body.string()))

        override fun videoUrlRequest(video: Video) = GET("$baseUrl/video-url${video.url}")

        override fun videoUrlParse(response: Response) = response.body.string()

        private fun page(response: Response) = AnimesPage(listOf(anime(response.body.string())), hasNextPage = false)
    }

    private class DefaultsSource : AnimeHttpSource() {
        override val name = "Defaults"
        override val lang = "en"
        override val baseUrl = "https://anime.test"
        override val supportsLatest = false

        override fun popularAnimeRequest(page: Int) = GET("$baseUrl/popular/$page")

        override fun animeDetailsParse(response: Response) = anime("")

        override fun episodeListParse(response: Response) = emptyList<SEpisode>()

        override fun seasonListParse(response: Response) = emptyList<SAnime>()

        override fun hosterListParse(response: Response) = emptyList<Hoster>()

        override fun videoListParse(response: Response, hoster: Hoster) = emptyList<Video>()

        override fun videoListParse(response: Response) = emptyList<Video>()

        override fun videoUrlParse(response: Response) = ""
    }

    private class ListingSource : ParsedAnimeHttpSource() {
        override val name = "Listing"
        override val lang = "en"
        override val baseUrl = "https://anime.test"
        override val supportsLatest = false

        override fun popularAnimeRequest(page: Int) = GET("$baseUrl/popular/$page")

        override fun popularAnimeSelector() = "div.item"

        override fun popularAnimeFromElement(element: Element) = anime(element.select("a").attr("href")).also {
            it.title = element.text()
        }

        override fun popularAnimeNextPageSelector() = "a.next"

        override fun searchAnimeSelector(): String = unused()

        override fun searchAnimeFromElement(element: Element): SAnime = unused()

        override fun searchAnimeNextPageSelector(): String? = unused()

        override fun latestUpdatesSelector(): String = unused()

        override fun latestUpdatesFromElement(element: Element): SAnime = unused()

        override fun latestUpdatesNextPageSelector(): String? = unused()

        override fun animeDetailsParse(document: Document): SAnime = unused()

        override fun episodeListSelector(): String = unused()

        override fun episodeFromElement(element: Element): SEpisode = unused()

        override fun seasonListSelector(): String = unused()

        override fun seasonFromElement(element: Element): SAnime = unused()

        override fun hosterListSelector(): String = unused()

        override fun hosterFromElement(element: Element): Hoster = unused()

        override fun videoListSelector(): String = unused()

        override fun videoFromElement(element: Element): Video = unused()

        override fun videoUrlParse(document: Document): String = unused()

        private fun unused(): Nothing = throw AssertionError("Not called by this test")
    }

    private companion object {
        fun anime(url: String): SAnime = SAnime.create().also {
            it.url = url
            it.title = ""
        }

        fun episode(url: String): SEpisode = SEpisode.create().also {
            it.url = url
            it.name = ""
        }
    }
}
