package com.theoriacodex.sources.rule34

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.testing.FakeHttpClient
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Rule34GenSourceAdapterTest {
    @Test
    fun `search parses cards, their thumbnail size and next page url (ADR 0052)`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(statusCode = 200, body = SAMPLE_RULE34GEN_SEARCH_HTML)
        }
        val adapter = KvsVideoSourceAdapter(KvsVideoSite.RULE34GEN, httpClient = httpClient)

        val page = adapter.search(sampleQuery(), pageToken = null)

        assertEquals("https://rule34gen.com/search/genshin/", httpClient.lastGet?.url)
        assertEquals("8255", page.items.first().id.sourcePostId)
        assertEquals(496 to 372, page.items.first().let { it.width to it.height })
        assertEquals(125_000L, page.items.first().durationMs)
        assertEquals("https://rule34gen.com/search/genshin/2/", page.nextPageToken)
    }

    @Test
    fun `next page links stay on rule34gen over https and an off-site token is refused before any request (ADR 0268)`() = runTest {
        suspend fun nextFrom(link: String): String? {
            val html = SAMPLE_RULE34GEN_SEARCH_HTML.replace("data-block-next=\"https://rule34gen.com/search/genshin/2/\"", "data-block-next=\"$link\"")
            val httpClient = FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(statusCode = 200, body = html) }
            return KvsVideoSourceAdapter(KvsVideoSite.RULE34GEN, httpClient = httpClient).search(sampleQuery(), pageToken = null).nextPageToken
        }
        val pageClient = FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(statusCode = 200, body = SAMPLE_RULE34GEN_SEARCH_HTML) }
        KvsVideoSourceAdapter(KvsVideoSite.RULE34GEN, httpClient = pageClient).search(sampleQuery(), pageToken = "http://rule34gen.com/search/genshin/3/")
        val refusedClient = FakeHttpClient()
        val refused = runCatching {
            KvsVideoSourceAdapter(KvsVideoSite.RULE34GEN, httpClient = refusedClient).search(sampleQuery(), pageToken = "https://evil.example/search/genshin/2/")
        }.exceptionOrNull()

        assertEquals("https://rule34gen.com/search/genshin/2/", nextFrom("/search/genshin/2/"))
        assertEquals("https://rule34gen.com/search/genshin/2/", nextFrom("http://rule34gen.com/search/genshin/2/"))
        assertNull(nextFrom("https://evil.example/search/genshin/2/"))
        assertNull(nextFrom("https://rule34gen.com.evil.example/search/genshin/2/"))
        assertNull(nextFrom("//evil.example/search/genshin/2/"))
        assertEquals("https://rule34gen.com/search/genshin/3/", pageClient.lastGet?.url)
        assertEquals(SourceFailureReason.PARSE, (refused as? SourceAdapterException)?.reason)
        assertNull(refusedClient.lastGet)
    }

    @Test
    fun `no tags reads the listing page and finds thumbnails behind lazy-load placeholders (ADR 0052)`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(statusCode = 200, body = SAMPLE_RULE34GEN_LAZY_LISTING_HTML)
        }
        val adapter = KvsVideoSourceAdapter(KvsVideoSite.RULE34GEN, httpClient = httpClient)

        val page = adapter.search(sampleQuery(tags = emptyList()), pageToken = null)

        assertEquals("https://rule34gen.com/latest-updates/", httpClient.lastGet?.url)
        assertEquals(
            listOf("https://rule34gen.com/thumbs/eager.jpg", "https://rule34gen.com/thumbs/lazy.jpg"),
            page.items.map { it.preview.url },
        )
        assertTrue(page.items.all { it.isVideo })
    }

    @Test
    fun `a card's address comes from data-original, then data-rd-src, then src, skipping inline placeholders (ADR 0052)`() = runTest {
        val thumbs = "https://rule34gen.com/thumbs"
        fun card(id: Int, attributes: String) =
            """<div class="item thumb"><a class="th" href="https://rule34gen.com/video/$id/v/"><img class="thumb" $attributes /></a></div>"""
        val listing = listOf(
            card(1, """data-original="$thumbs/o.jpg" data-rd-src="$thumbs/rd.jpg" src="$thumbs/src.jpg""""),
            card(2, """data-rd-src="$thumbs/rd.jpg" src="$thumbs/src.jpg""""),
            card(3, """data-original="data:image/gif;base64,R0lGOD" src="$thumbs/src.jpg""""),
        ).joinToString("", "<html><body>", "</body></html>")
        val httpClient = FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(statusCode = 200, body = listing) }

        val page = KvsVideoSourceAdapter(KvsVideoSite.RULE34GEN, httpClient = httpClient).search(sampleQuery(tags = emptyList()), pageToken = null)

        assertEquals(
            listOf("$thumbs/o.jpg", "$thumbs/rd.jpg", "$thumbs/src.jpg"),
            page.items.map { it.preview.url },
        )
        assertEquals(listOf<Int?>(null, null, null), page.items.map { it.width })
    }

    @Test
    fun `resolve extracts direct mp4 and tags`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(statusCode = 200, body = SAMPLE_RULE34GEN_POST_HTML)
        }
        val adapter = KvsVideoSourceAdapter(KvsVideoSite.RULE34GEN, httpClient = httpClient)

        val post = adapter.resolvePost(PostId(source = SourceKey.RULE34GEN, sourcePostId = "8255"))

        assertEquals("https://rule34gen.com/video/8255/claire-russell-futa-cumshot-kiyuxaai/", post?.pageUrl)
        assertEquals("https://rule34gen.com/contents/videos_screenshots/8000/8255/preview.jpg", post?.preview?.url)
        assertEquals("https://rule34gen.com/get_file/3/0e3f96a19803858eb0c8782ad84e8a60/8000/8255/8255_480p.mp4/", post?.full?.url)
        assertEquals(30_000L, post?.durationMs)
        assertTrue(post?.canonicalTags?.contains("cumshot") == true)
        assertTrue(post?.canonicalTags?.contains("3d") == true)
    }

    private fun sampleQuery(tags: List<String> = listOf("genshin")): Query {
        return Query(
            mode = QueryMode.Source(SourceKey.RULE34GEN),
            includeTags = tags,
            excludeTags = emptyList(),
            sort = SortMode.NEWEST,
            dateRange = null,
            minScore = null,
        )
    }
}

private const val SAMPLE_RULE34GEN_SEARCH_HTML = """
<html>
  <body>
    <div class="cards" data-block="ajax" data-block-id="list_videos_common_videos_list" data-block-next="https://rule34gen.com/search/genshin/2/">
      <div class="cards__item" data-item-id="8255">
        <a href="https://rule34gen.com/video/8255/claire-russell-futa-cumshot-kiyuxaai/" data-ajax="video" class="card" title="Claire Russell Futa Cumshot - KiyuxaAI">
          <img data-original="https://rule34gen.com/contents/videos_screenshots/8000/8255/496x372/1.jpg" data-preview="https://rule34gen.com/get_file/3/preview.mp4/" class="card__image" />
          <span class="duration">2:05</span>
        </a>
      </div>
    </div>
  </body>
</html>
"""

private const val SAMPLE_RULE34GEN_LAZY_LISTING_HTML = """
<html>
  <body>
    <div class="item thumb video_1"><a class="th" href="https://rule34gen.com/video/1/one/">
      <div class="img wrap_image"><img class="thumb" src="https://rule34gen.com/thumbs/eager.jpg" data-rd-jpg="https://rule34gen.com/thumbs/missing.jpg" loading="eager" /></div>
    </a></div>
    <div class="item thumb video_2"><a class="th" href="https://rule34gen.com/video/2/two/">
      <div class="img wrap_image"><img class="thumb" src="data:image/gif;base64,R0lGOD" data-rd-src="https://rule34gen.com/thumbs/lazy.jpg" data-rd-jpg="https://rule34gen.com/thumbs/missing.jpg" loading="lazy" /></div>
    </a></div>
    <div class="item thumb"><a class="th" href="https://rule34gen.com/v1/d.php?z=1"><img src="/ad.gif" /></a></div>
  </body>
</html>
"""

private const val SAMPLE_RULE34GEN_POST_HTML = """
<html>
  <head>
    <link rel="canonical" href="https://rule34gen.com/video/8255/claire-russell-futa-cumshot-kiyuxaai/" />
  </head>
  <body>
    <script>
      var tee22a13254 = {
        video_id: '8255',
        video_title: 'Claire Russell Futa Cumshot - KiyuxaAI',
        video_categories: '3d',
        video_tags: 'futanari, cum, cumshot',
        video_models: '',
        video_duration: '30',
        video_url: 'https://rule34gen.com/get_file/3/1611ab6e92db2e00601411bb656ffd07/8000/8255/8255_360.mp4/',
        video_url_text: '360p',
        video_alt_url: 'https://rule34gen.com/get_file/3/0e3f96a19803858eb0c8782ad84e8a60/8000/8255/8255_480p.mp4/',
        video_alt_url_text: '480p',
        preview_url: 'https://rule34gen.com/contents/videos_screenshots/8000/8255/preview.jpg'
      };
      window['player_obj'] = kt_player('kt_player', 'https://rule34gen.com/player/kt_player.swf', '100%', '100%', tee22a13254);
    </script>
  </body>
</html>
"""
