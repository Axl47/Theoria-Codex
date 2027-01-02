package com.theoriacodex.sources.rule34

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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Rule34PahealSourceAdapterTest {
    @Test
    fun `search parses rss items and next link`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(statusCode = 200, body = SAMPLE_PAHEAL_RSS)
        }
        val adapter = Rule34PahealSourceAdapter(httpClient = httpClient)

        val page = adapter.search(sampleQuery(), pageToken = null)

        assertEquals("https://rule34.paheal.net/rss/images/genshin_impact/1", httpClient.lastGet?.url)
        assertEquals("https://rule34.paheal.net/rss/images/genshin_impact/2", page.nextPageToken)
        assertEquals("7242058", page.items.first().id.sourcePostId)
        assertEquals("https://rule34.paheal.net/post/view/7242058", page.items.first().pageUrl)
        assertEquals("https://r34i.paheal-cdn.net/b9/68/b968fffb55cb42905b457b6f82a2c54a", page.items.first().full?.url)
    }

    @Test
    fun `next links stay on paheal over https and an off-site token is refused before any request (ADR 0276)`() = runTest {
        suspend fun nextFrom(link: String): List<String?> {
            val rss = SAMPLE_PAHEAL_RSS.replace("href=\"/rss/images/genshin_impact/2\"", "href=\"$link\"")
            val listing = SAMPLE_PAHEAL_LISTING_HTML.replace("</body>", "<section id=\"paginator\"><a href=\"$link\">Next</a></section></body>")
            return listOf(rss to sampleQuery(), listing to sampleQuery(tags = emptyList())).map { (body, query) ->
                val httpClient = FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(statusCode = 200, body = body) }
                Rule34PahealSourceAdapter(httpClient = httpClient).search(query, pageToken = null).nextPageToken
            }
        }
        val pageClient = FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(statusCode = 200, body = SAMPLE_PAHEAL_LISTING_HTML) }
        Rule34PahealSourceAdapter(httpClient = pageClient).search(sampleQuery(), pageToken = "http://rule34.paheal.net/post/list/3")
        val refusedClient = FakeHttpClient()
        val refused = runCatching {
            Rule34PahealSourceAdapter(httpClient = refusedClient).search(sampleQuery(), pageToken = "https://evil.example/post/list/3")
        }.exceptionOrNull()

        val second = "https://rule34.paheal.net/post/list/2"
        assertEquals(listOf(second, second), nextFrom("/post/list/2"))
        assertEquals(listOf(second, second), nextFrom("http://rule34.paheal.net/post/list/2"))
        assertEquals(listOf(null, null), nextFrom("https://evil.example/post/list/2"))
        assertEquals(listOf(null, null), nextFrom("https://rule34.paheal.net.evil.example/post/list/2"))
        assertEquals("https://rule34.paheal.net/post/list/3", pageClient.lastGet?.url)
        assertEquals(SourceFailureReason.PARSE, (refused as? SourceAdapterException)?.reason)
        assertNull(refusedClient.lastGet)
    }

    @Test
    fun `rss types extensionless files from data-mime and keeps thumbnails as images (ADR 0053)`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = SAMPLE_PAHEAL_RSS.replace("data-ext='png'", "data-mime='video/mp4'"),
            )
        }

        val post = Rule34PahealSourceAdapter(httpClient = httpClient).search(sampleQuery(), pageToken = null).items.single()

        assertEquals("image/jpeg", post.preview.mime)
        assertEquals("video/mp4", post.full?.mime)
    }

    @Test
    fun `data-mime wins over data-ext and an older card's data-ext still types the file (ADR 0053)`() = runTest {
        suspend fun fullMime(rss: String): String? {
            val httpClient = FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(statusCode = 200, body = rss) }
            return Rule34PahealSourceAdapter(httpClient = httpClient).search(sampleQuery(), pageToken = null).items.single().full?.mime
        }

        assertEquals("image/png", fullMime(SAMPLE_PAHEAL_RSS))
        assertEquals("image/gif", fullMime(SAMPLE_PAHEAL_RSS.replace("data-ext='png'", "data-mime='image/gif; animated=true' data-ext='png'")))

        val postPage = SAMPLE_PAHEAL_POST_HTML.replace("data-mime=\"image/jpeg\"", "data-mime=\"image/gif; animated=true\"")
        val pageClient = FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(statusCode = 200, body = postPage) }
        val post = Rule34PahealSourceAdapter(httpClient = pageClient).resolvePost(PostId(source = SourceKey.RULE34PAHEAL, sourcePostId = "5773878"))
        assertEquals("image/gif", post?.full?.mime)
    }

    @Test
    fun `no tags reads the listing page with the same file types (ADR 0053)`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(statusCode = 200, body = SAMPLE_PAHEAL_LISTING_HTML)
        }

        val post = Rule34PahealSourceAdapter(httpClient = httpClient)
            .search(sampleQuery(tags = emptyList()), pageToken = null)
            .items.single()

        assertEquals("https://rule34.paheal.net/post/list", httpClient.lastGet?.url)
        assertEquals("image/jpeg", post.preview.mime)
        assertEquals("image/gif", post.full?.mime)
    }

    @Test
    fun `a picture's or video's md5 in its file address becomes the post's content hash (ADR 0006)`() = runTest {
        suspend fun search(rss: String) = Rule34PahealSourceAdapter(
            httpClient = FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(statusCode = 200, body = rss) },
        ).search(sampleQuery(), pageToken = null).items.single()

        val picture = search(SAMPLE_PAHEAL_RSS)
        val video = search(SAMPLE_PAHEAL_RSS.replace("data-ext='png'", "data-mime='video/mp4'"))

        assertEquals("image/png" to "b968fffb55cb42905b457b6f82a2c54a", picture.full?.mime to picture.contentHash)
        assertEquals("video/mp4" to "b968fffb55cb42905b457b6f82a2c54a", video.full?.mime to video.contentHash)
    }

    @Test
    fun `autocomplete parses browser search json`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """["genshin",["genshin_impact","genshinman"],[],[]]""",
            )
        }
        val adapter = Rule34PahealSourceAdapter(httpClient = httpClient)

        val suggestions = adapter.autocompleteTags("gensh", limit = 10)

        assertEquals(listOf("genshin_impact", "genshinman"), suggestions.map { it.text })
    }

    @Test
    fun `autocomplete reads any primitive suggestion and skips the rest`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """["a", [" spaced ", 2014, false, null, "", {"text": "x"}, ["y"]]]""",
            )
        }

        val suggestions = Rule34PahealSourceAdapter(httpClient = httpClient).autocompleteTags("a", limit = 10)

        assertEquals(listOf("spaced", "2014", "false"), suggestions.map { it.text })
    }

    @Test
    fun `autocomplete reads a body that starts with a byte order mark`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(statusCode = 200, body = "\uFEFF[\"a\", [\"ab\"]]")
        }

        val suggestions = Rule34PahealSourceAdapter(httpClient = httpClient).autocompleteTags("a", limit = 10)

        assertEquals(listOf("ab"), suggestions.map { it.text })
    }

    @Test
    fun `autocomplete returns nothing without a suggestion list and fails on a body that is not an array`() = runTest {
        val httpClient = FakeHttpClient()
        val adapter = Rule34PahealSourceAdapter(httpClient = httpClient)

        httpClient.nextGetResponse = SourceHttpResponse(statusCode = 200, body = """["a", {}]""")
        assertEquals(emptyList<String>(), adapter.autocompleteTags("a", limit = 10).map { it.text })

        listOf("", "null", "{}", "<html><body>Just a moment</body></html>", "[1,").forEach { body ->
            httpClient.nextGetResponse = SourceHttpResponse(statusCode = 200, body = body)
            assertEquals(body, SourceFailureReason.PARSE, sourceFailureReason { adapter.autocompleteTags("a", limit = 10) })
        }
    }

    @Test
    fun `resolve parses post view html`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(statusCode = 200, body = SAMPLE_PAHEAL_POST_HTML)
        }
        val adapter = Rule34PahealSourceAdapter(httpClient = httpClient)

        val post = adapter.resolvePost(PostId(source = SourceKey.RULE34PAHEAL, sourcePostId = "5773878"))

        assertNotNull(post)
        assertEquals("https://r34i.paheal-cdn.net/20/91/2091a152ad0b5ed6e0edb4bcad404c77", post?.full?.url)
        assertEquals(2685, post?.width)
        assertEquals(1645, post?.height)
        assertEquals(listOf("Neon Genesis Evangelion", "Asuka Langley Sohryu"), post?.canonicalTags)
        assertEquals("https://rule34.paheal.net/post/view/5773878", post?.pageUrl)
    }

    @Test
    fun `trending tags are ordered by one page of posts and carry no post count (ADR 0141)`() = runTest {
        val page = """<div class="shm-thumb thumb" data-tags="solo miku"></div><div class="shm-thumb thumb" data-tags="miku"></div>"""
        val httpClient = FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(statusCode = 200, body = page) }

        val tags = Rule34PahealSourceAdapter(httpClient = httpClient).trendingTags(limit = 2)

        assertEquals(listOf("miku" to null, "solo" to null), tags.map { it.text to it.count })
    }

    @Test
    fun `a refused trending listing is a failure, and one without posts is empty`() = runTest {
        suspend fun trending(status: Int) = Rule34PahealSourceAdapter(
            httpClient = FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(statusCode = status, body = "<html></html>") },
        ).trendingTags(limit = 2)

        assertEquals(SourceFailureReason.NETWORK, sourceFailureReason { trending(503) })
        assertEquals(SourceFailureReason.RATE_LIMITED, sourceFailureReason { trending(429) })
        assertTrue(trending(200).isEmpty())
    }

    @Test
    fun `trending cancellation is not degraded to an empty list`() = runTest {
        val expected = CancellationException("source changed")
        val adapter = Rule34PahealSourceAdapter(
            httpClient = object : SourceHttpClient {
                override suspend fun get(
                    url: String,
                    query: Map<String, String>,
                    headers: Map<String, String>,
                ): SourceHttpResponse = throw expected

                override suspend fun postForm(
                    url: String,
                    form: Map<String, String>,
                    headers: Map<String, String>,
                ): SourceHttpResponse = error("POST is not used by Rule34Paheal tests")
            },
        )

        var thrown: CancellationException? = null
        try {
            adapter.trendingTags(limit = 2)
        } catch (error: CancellationException) {
            thrown = error
        }

        assertTrue(thrown === expected)
    }

    private fun sampleQuery(tags: List<String> = listOf("genshin_impact")): Query {
        return Query(
            mode = QueryMode.Source(SourceKey.RULE34PAHEAL),
            includeTags = tags,
            excludeTags = emptyList(),
            sort = SortMode.NEWEST,
            dateRange = null,
        )
    }
}

private const val SAMPLE_PAHEAL_RSS = """
<?xml version="1.0" encoding="utf-8" ?>
<rss version="2.0" xmlns:media="http://search.yahoo.com/mrss" xmlns:atom="http://www.w3.org/2005/Atom">
  <channel>
    <title>Rule 34</title>
    <atom:link rel="next" href="/rss/images/genshin_impact/2" />
    <item>
      <title>7242058 - Genshin_Impact Jean_Gunnhildr TwistedScarlett</title>
      <link>https://rule34.paheal.net/post/view/7242058</link>
      <pubDate>Sat, 07 Mar 2026 05:55:50 +0000</pubDate>
      <description>&lt;div class='shm-thumb thumb' data-ext='png' data-tags='genshin_impact jean_gunnhildr twistedscarlett' data-post-id='7242058'&gt;&lt;img title='Genshin_Impact Jean_Gunnhildr TwistedScarlett
4000x2968 // 4.5MB // png
March 7, 2026; 05:55' src='https://r34t.paheal.net/b9/68/b968fffb55cb42905b457b6f82a2c54a' /&gt;&lt;a href='https://r34i.paheal-cdn.net/b9/68/b968fffb55cb42905b457b6f82a2c54a'&gt;File Only&lt;/a&gt;&lt;/div&gt;</description>
      <media:thumbnail url="https://r34t.paheal.net/b9/68/b968fffb55cb42905b457b6f82a2c54a"/>
      <media:content url="https://r34i.paheal-cdn.net/b9/68/b968fffb55cb42905b457b6f82a2c54a"/>
    </item>
  </channel>
</rss>
"""

private const val SAMPLE_PAHEAL_LISTING_HTML = """
<html>
  <body>
    <div class="shm-thumb thumb" data-mime="image/gif; animated=true" data-post-id="1" data-tags="one two">
      <a class="shm-thumb-link" href="/post/view/1"><img src="https://r34t.paheal.net/aa/bb/one" title="one two" /></a><br />
      <a href="https://r34i.paheal-cdn.net/aa/bb/one">File Only</a>
    </div>
  </body>
</html>
"""

private const val SAMPLE_PAHEAL_POST_HTML = """
<html>
  <head><title>Asuka - Rule 34</title></head>
  <body>
    <a class="tag_name" href="/post/list/Neon_Genesis_Evangelion/1">Neon Genesis Evangelion</a>
    <a class="tag_name" href="/post/list/Asuka_Langley_Sohryu/1">Asuka Langley Sohryu</a>
    <section id="Imagemain">
      <div class="blockbody">
        <img class="shm-main-image" id="main_image" src="https://r34i.paheal-cdn.net/20/91/2091a152ad0b5ed6e0edb4bcad404c77" data-width="2685" data-height="1645" data-mime="image/jpeg" />
      </div>
    </section>
  </body>
</html>
"""
