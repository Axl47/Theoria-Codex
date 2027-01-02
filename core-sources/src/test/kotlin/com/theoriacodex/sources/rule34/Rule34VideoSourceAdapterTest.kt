package com.theoriacodex.sources.rule34

import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.testing.FakeHttpClient
import com.theoriacodex.sources.testing.sourceFailureReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Rule34VideoSourceAdapterTest {
    @Test
    fun `search parses result cards, their thumbnail size and next token (ADR 0052)`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(statusCode = 200, body = SAMPLE_RULE34VIDEO_SEARCH_HTML)
        }
        val adapter = KvsVideoSourceAdapter(KvsVideoSite.RULE34VIDEO, httpClient = httpClient)

        val page = adapter.search(sampleQuery(), pageToken = null)

        assertEquals("https://rule34video.com/search/genshin/", httpClient.lastGet?.url)
        assertEquals("3089604", page.items.first().id.sourcePostId)
        assertEquals("https://rule34video.com/contents/videos_screenshots/3089000/3089604/320x180/1.jpg", page.items.first().preview.url)
        assertTrue(page.items.all { it.isVideo })
        assertEquals(320 to 180, page.items.first().let { it.width to it.height })
        assertEquals(65_000L, page.items.first().durationMs)
        assertTrue(page.nextPageToken?.contains("mode=async") == true)
        assertTrue(page.nextPageToken?.contains("from_videos=2") == true)
        assertTrue(page.nextPageToken?.contains("from_albums=2") == true)
    }

    @Test
    fun `a page token is requested on rule34video over https and an off-site token is refused before any request (ADR 0276)`() = runTest {
        val pager = "/search/genshin/?mode=async&function=get_block&block_id=videos&from_videos=2"
        suspend fun requestedFor(token: String): Pair<Throwable?, String?> {
            val httpClient = FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(statusCode = 200, body = SAMPLE_RULE34VIDEO_SEARCH_HTML) }
            val failure = runCatching {
                KvsVideoSourceAdapter(KvsVideoSite.RULE34VIDEO, httpClient = httpClient).search(sampleQuery(), pageToken = token)
            }.exceptionOrNull()
            return failure to httpClient.lastGet?.url
        }

        assertEquals(null to "https://rule34video.com$pager", requestedFor(pager))
        assertEquals(null to "https://rule34video.com$pager", requestedFor("http://rule34video.com$pager"))
        for (offSite in listOf("https://evil.example$pager", "https://rule34video.com.evil.example$pager", "//evil.example$pager", "javascript:alert(1)")) {
            val (failure, requested) = requestedFor(offSite)
            assertEquals(offSite, SourceFailureReason.PARSE, (failure as? SourceAdapterException)?.reason)
            assertEquals(offSite, null, requested)
        }
    }

    @Test
    fun `resolve extracts best mp4 preview tags and canonical url`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(statusCode = 200, body = SAMPLE_RULE34VIDEO_POST_HTML)
        }
        val adapter = KvsVideoSourceAdapter(KvsVideoSite.RULE34VIDEO, httpClient = httpClient)

        val post = adapter.resolvePost(PostId(source = SourceKey.RULE34VIDEO, sourcePostId = "3089604"))

        assertEquals("https://rule34video.com/video/3089604/gen-gen-gen-hmv-pmv-genshin-impact/", post?.pageUrl)
        assertEquals("https://rule34video.com/contents/videos_screenshots/3089000/3089604/preview.jpg", post?.preview?.url)
        assertTrue(post?.isVideo == true)
        assertEquals("https://rule34video.com/get_file/47/cb2f4505271f422a10a1244243bba9fa/3089000/3089604/3089604_1080p.mp4/", post?.full?.url)
        assertEquals("video/mp4", post?.media?.firstOrNull()?.mime)
        assertEquals(92_000L, post?.durationMs)
        assertTrue(post?.canonicalTags?.contains("genshin impact") == true)
        assertTrue(post?.canonicalTags?.contains("HorizontalSlope") == true)
    }

    @Test
    fun `a search card marks its preview clip as a stand-in and a resolved post carries no mark (ADR 0320)`() = runTest {
        val searchHtml = SAMPLE_RULE34VIDEO_SEARCH_HTML.replace(
            "<img class=\"thumb\"",
            "<div data-preview=\"https://rule34video.com/get_file/47/preview.mp4\"></div><img class=\"thumb\"",
        )
        val httpClient = QueueHttpClient(
            SourceHttpResponse(statusCode = 200, body = searchHtml),
            SourceHttpResponse(statusCode = 200, body = SAMPLE_RULE34VIDEO_POST_HTML),
        )
        val adapter = KvsVideoSourceAdapter(KvsVideoSite.RULE34VIDEO, httpClient = httpClient)

        val card = adapter.search(sampleQuery(), pageToken = null).items.first()
        val resolved = adapter.resolvePost(card.id)

        assertEquals(listOf(true), card.media.map { it.isStandIn })
        assertEquals(null, card.full)
        assertTrue(resolved?.media.orEmpty().isNotEmpty() && resolved?.media.orEmpty().none { it.isStandIn })
    }

    @Test
    fun `resolve and search preserve adaptive manifest MIME on HLS and DASH URLs (ADR 0268)`() = runTest {
        val adaptivePostHtml = SAMPLE_RULE34VIDEO_POST_HTML
            .replace("3089604_1080p.mp4/", "3089604_1080p.m3u8")
            .replace("3089604_360.mp4/", "3089604_360.mpd")
        val adaptiveSearchHtml = SAMPLE_RULE34VIDEO_SEARCH_HTML
            .replace(
                "<img class=\"thumb\"",
                "<div data-preview=\"https://rule34video.com/get_file/47/preview.m3u8\"></div><img class=\"thumb\"",
            )
        val httpClient = QueueHttpClient(
            SourceHttpResponse(statusCode = 200, body = adaptivePostHtml),
            SourceHttpResponse(statusCode = 200, body = adaptiveSearchHtml),
        )
        val adapter = KvsVideoSourceAdapter(KvsVideoSite.RULE34VIDEO, httpClient = httpClient)

        val resolved = adapter.resolvePost(PostId(source = SourceKey.RULE34VIDEO, sourcePostId = "3089604"))
        assertEquals("application/x-mpegURL", resolved?.full?.mime)
        assertEquals("application/dash+xml", resolved?.full?.videoVariants?.first { it.height == 360 }?.mime)

        val page = adapter.search(sampleQuery(), pageToken = null)
        assertEquals("application/x-mpegURL", page.items.first().media.first().mime)
    }

    @Test
    fun `trending tags falls back to prefixed tag lookup when provider returns empty default`() = runTest {
        val httpClient = QueueHttpClient(
            SourceHttpResponse(statusCode = 200, body = """{"total_count":0,"items":"","pagination":{"more":0}}"""),
            SourceHttpResponse(statusCode = 200, body = SAMPLE_RULE34VIDEO_TAGS_JSON),
        )
        val adapter = KvsVideoSourceAdapter(KvsVideoSite.RULE34VIDEO, httpClient = httpClient)

        val tags = adapter.trendingTags(limit = 2)

        assertEquals(
            listOf(
                "https://rule34video.com/tags_json.php?id=true&advanced_search=true",
                "https://rule34video.com/tags_json.php?id=true&advanced_search=true&q=anim",
            ),
            httpClient.requests.map { it.url },
        )
        assertEquals(listOf("animation", "anime"), tags.map { it.text })
        assertEquals(listOf("trending", "trending"), tags.map { it.type })
    }

    @Test
    fun `tag lookup reads loose titles and totals and skips what is not a tag`() = runTest {
        val body = """
            {"items": [
              {"title": " spaced ", "total": " 12 "},
              {"title": 2014, "total": 7},
              {"title": true, "total": 1.9},
              {"title": "no total"},
              {"title": "odd total", "total": "1.5"},
              {"title": "null total", "total": null},
              {"title": "list total", "total": [3], "extra": {"unknown": 1}},
              {"title": null, "total": "1"},
              {"title": "  "},
              {"total": "1"},
              "not an object", null, 5, []
            ]}
        """
        val adapter = KvsVideoSourceAdapter(
            KvsVideoSite.RULE34VIDEO,
            httpClient = QueueHttpClient(SourceHttpResponse(statusCode = 200, body = body)),
        )

        val tags = adapter.autocompleteTags(prefix = "a", limit = 20)

        assertEquals(
            listOf("spaced" to 12, "2014" to 7, "true" to 1, "no total" to null, "odd total" to null,
                "null total" to null, "list total" to null),
            tags.map { it.text to it.count },
        )
    }

    @Test
    fun `tag lookup fails on a body that is not an object and is empty without a list`() = runTest {
        suspend fun lookup(body: String) = KvsVideoSourceAdapter(
            KvsVideoSite.RULE34VIDEO,
            httpClient = QueueHttpClient(SourceHttpResponse(statusCode = 200, body = body)),
        ).autocompleteTags("a", limit = 5)

        listOf("", "  ", "null", "[]", "<html><body>Just a moment</body></html>", "Unauthorized", "{").forEach { body ->
            assertEquals(body, SourceFailureReason.PARSE, sourceFailureReason { lookup(body) })
        }
        listOf("""{"items": null}""", """{"items": {}}""", "{}").forEach { body ->
            assertEquals(body, emptyList<TagSuggestion>(), lookup(body))
        }
    }

    @Test
    fun `a refused tag lookup is a failure rather than an empty answer`() = runTest {
        suspend fun lookup(status: Int) = KvsVideoSourceAdapter(
            KvsVideoSite.RULE34GEN,
            httpClient = QueueHttpClient(SourceHttpResponse(statusCode = status, body = "")),
        ).autocompleteTags("a", limit = 5)

        assertEquals(SourceFailureReason.NETWORK, sourceFailureReason { lookup(503) })
        assertEquals(SourceFailureReason.RATE_LIMITED, sourceFailureReason { lookup(429) })
    }

    @Test
    fun `a refused trending lookup is a failure, unless another lookup found tags`() = runTest {
        val none = SourceHttpResponse(statusCode = 200, body = """{"items":""}""")
        val refused = SourceHttpResponse(statusCode = 503, body = "")
        val found = SourceHttpResponse(statusCode = 200, body = SAMPLE_RULE34VIDEO_TAGS_JSON)
        suspend fun trending(vararg answers: SourceHttpResponse) =
            KvsVideoSourceAdapter(KvsVideoSite.RULE34VIDEO, httpClient = QueueHttpClient(*answers)).trendingTags(limit = 2)

        assertEquals(SourceFailureReason.NETWORK, sourceFailureReason { trending(refused) })
        assertEquals(SourceFailureReason.NETWORK, sourceFailureReason { trending(none, refused, none, none, none) })
        assertEquals(listOf("animation", "anime"), trending(none, refused, found).map { it.text })
        assertTrue(trending(none, none, none, none, none).isEmpty())
    }

    @Test
    fun `tag lookup cancellation is not degraded to an empty list`() = runTest {
        assertCancellationEscapes(successfulResponses = 0) { trendingTags(limit = 2) }
        assertCancellationEscapes(successfulResponses = 1) { trendingTags(limit = 2) }
        assertCancellationEscapes(successfulResponses = 0) { autocompleteTags(prefix = "anim", limit = 2) }
    }

    private suspend fun assertCancellationEscapes(
        successfulResponses: Int,
        lookup: suspend KvsVideoSourceAdapter.() -> Unit,
    ) {
        val expected = CancellationException("source changed")
        val adapter = KvsVideoSourceAdapter(
            KvsVideoSite.RULE34VIDEO,
            httpClient = CancellationHttpClient(expected, successfulResponses),
        )

        val thrown = try {
            adapter.lookup()
            null
        } catch (error: CancellationException) {
            error
        }

        assertTrue(thrown === expected)
    }

    private fun sampleQuery(): Query {
        return Query(
            mode = QueryMode.Source(SourceKey.RULE34VIDEO),
            includeTags = listOf("genshin"),
            excludeTags = emptyList(),
            sort = SortMode.NEWEST,
            dateRange = null,
        )
    }

    private class QueueHttpClient(
        vararg responses: SourceHttpResponse,
    ) : com.theoriacodex.sources.http.SourceHttpClient {
        val requests = mutableListOf<com.theoriacodex.sources.testing.RecordedRequest>()
        private val queue = ArrayDeque(responses.toList())

        override suspend fun get(
            url: String,
            query: Map<String, String>,
            headers: Map<String, String>,
        ): SourceHttpResponse {
            requests += com.theoriacodex.sources.testing.RecordedRequest(url, query, headers)
            return queue.removeFirst()
        }

        override suspend fun postForm(
            url: String,
            form: Map<String, String>,
            headers: Map<String, String>,
        ): SourceHttpResponse {
            error("POST is not used by Rule34Video tests")
        }
    }

    private class CancellationHttpClient(
        private val cancellation: CancellationException,
        successfulResponsesBeforeCancellation: Int = 0,
    ) : SourceHttpClient {
        private var remainingSuccessfulResponses = successfulResponsesBeforeCancellation

        override suspend fun get(
            url: String,
            query: Map<String, String>,
            headers: Map<String, String>,
        ): SourceHttpResponse {
            if (remainingSuccessfulResponses > 0) {
                remainingSuccessfulResponses -= 1
                return SourceHttpResponse(
                    statusCode = 200,
                    body = """{"total_count":0,"items":"","pagination":{"more":0}}""",
                )
            }
            throw cancellation
        }

        override suspend fun postForm(
            url: String,
            form: Map<String, String>,
            headers: Map<String, String>,
        ): SourceHttpResponse = error("POST is not used by Rule34Video tests")
    }
}

private const val SAMPLE_RULE34VIDEO_SEARCH_HTML = """
<html>
  <body>
    <div class="item thumb video_1">
      <a class="th" href="https://rule34video.com/video/3089604/gen-gen-gen-hmv-pmv-genshin-impact/" title="GEN GEN GEN! HMV/PMV Genshin Impact">
        <img class="thumb" data-original="https://rule34video.com/contents/videos_screenshots/3089000/3089604/320x180/1.jpg" data-preview="https://rule34video.com/get_file/47/preview.mp4/" />
        <span class="duration">1:05</span>
      </a>
    </div>
    <div class="pager next">
      <a data-block-id="custom_list_videos_videos_list_search" data-parameters="q:genshin;sort_by:;from_videos+from_albums:2"></a>
    </div>
  </body>
</html>
"""

private const val SAMPLE_RULE34VIDEO_POST_HTML = """
<html>
  <head>
    <link rel="canonical" href="https://rule34video.com/video/3089604/gen-gen-gen-hmv-pmv-genshin-impact/" />
  </head>
  <body>
    <script>
      var tee22a13254 = {
        video_id: '3089604',
        video_title: 'GEN GEN GEN! HMV/PMV Genshin Impact',
        video_categories: 'Genshin Impact, 3D',
        video_tags: 'lumine (genshin impact), pmv, genshin impact',
        video_models: 'HorizontalSlope, Bewyx',
        video_duration: '1:32',
        video_url: 'https://rule34video.com/get_file/47/b192efbb159aca85ebc567507bad6926/3089000/3089604/3089604_360.mp4/',
        video_url_text: '360p',
        video_alt_url: 'https://rule34video.com/get_file/47/4d3b9bd4be4a22bd6e79fc2bc5b4220f/3089000/3089604/3089604_480p.mp4/',
        video_alt_url_text: '480p',
        video_alt_url2: 'https://rule34video.com/get_file/47/05334d7e2826bca73b56a8b9c2905326/3089000/3089604/3089604_720p.mp4/',
        video_alt_url2_text: '720p',
        video_alt_url3: 'https://rule34video.com/get_file/47/cb2f4505271f422a10a1244243bba9fa/3089000/3089604/3089604_1080p.mp4/',
        video_alt_url3_text: '1080p',
        preview_url: 'https://rule34video.com/contents/videos_screenshots/3089000/3089604/preview.jpg'
      };
      window['player_obj'] = kt_player('kt_player', 'https://rule34video.com/player/kt_player.swf', '100%', '100%', tee22a13254);
    </script>
  </body>
</html>
"""

private const val SAMPLE_RULE34VIDEO_TAGS_JSON = """
{
  "total_count": 2,
  "items": [
    {"id": "1144", "title": "animation", "total": "19538"},
    {"id": "1203", "title": "anime", "total": "4229"}
  ],
  "pagination": {"more": 0}
}
"""
