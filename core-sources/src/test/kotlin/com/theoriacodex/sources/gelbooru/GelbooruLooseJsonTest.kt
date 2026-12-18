package com.theoriacodex.sources.gelbooru

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.CommentHint
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.testing.FakeHttpClient
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GelbooruLooseJsonTest {
    private fun adapter(body: String, site: GelbooruSite = GelbooruSite.GELBOORU) = GelbooruSourceAdapter(
        site,
        FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(200, body) },
    )

    private suspend fun resolve(body: String) = adapter(body).resolvePost(PostId(SourceKey.GELBOORU, "5"))

    @Test
    fun `a post reads numbers as strings, skips wrong types and takes a lone object as the list`() = runTest {
        val post = requireNotNull(
            resolve(
                """
                {"@attributes":{"count":1},"post":{"id":5,"tags":"a &amp; b","width":"640","height":480.9,
                 "file_url":"https://img3.gelbooru.com/i/x.webm","sample":0,"sample_url":"https://s/x.jpg",
                 "preview_url":null,"owner":null,"creator_id":[1],"author":7,"created_at":1700000000,
                 "md5":null,"hash":"0123456789abcdef0123456789abcdef","source":{},"comment_count":"3",
                 "duration":"1:05","length":12.5,"unknown":null}}
                """,
            ),
        )

        assertEquals("5", post.id.sourcePostId)
        assertEquals(listOf("a", "&", "b"), post.canonicalTags)
        assertEquals(640 to 480, post.width to post.height)
        assertEquals("https://img3.gelbooru.com/i/x.webm", post.preview.url)
        assertEquals(emptyList<String>(), post.full?.progressiveUrls)
        assertEquals("7", post.authorName)
        assertEquals(1_700_000_000_000L, post.createdAtEpochMs)
        assertEquals("0123456789abcdef0123456789abcdef", post.contentHash)
        assertNull(post.originUrl)
        assertEquals(CommentHint(3), post.commentHint)
        assertEquals(65_000L, post.durationMs)
    }

    @Test
    fun `flags and ambiguous durations read from words and numbers`() = runTest {
        val some = requireNotNull(resolve("""[null,"x",{"id":"1","has_comments":"TRUE","length":12.5}]"""))
        val none = requireNotNull(resolve("""[{"id":"2","has_comments":false,"duration":1500,"video_duration":true}]"""))
        val unknown = requireNotNull(resolve("""[{"id":"3","has_comments":1,"comment_count":null}]"""))

        assertEquals(CommentHint.Some to 12_500L, some.commentHint to some.durationMs)
        assertEquals(CommentHint.None to 1_500L, none.commentHint to none.durationMs)
        assertNull(unknown.commentHint)
    }

    @Test
    fun `an empty, null or listless body has no posts and a bare value or broken body fails`() = runTest {
        listOf("", "null", "{}", "[]", """{"post":null}""", """{"post":"none"}""").forEach { body ->
            assertNull(body, resolve(body))
        }
        listOf("\"refused\"", "7", "true", "Unauthorized", "<html><body>no</body></html>", "[").forEach { body ->
            val reason = try {
                resolve(body)
                null
            } catch (failure: SourceAdapterException) {
                failure.reason
            }
            assertEquals(body, SourceFailureReason.PARSE, reason)
        }
    }

    @Test
    fun `tags and autocomplete skip what has no name and read counts from strings`() = runTest {
        val tags = adapter("""{"tag":[null,{"name":null,"count":1},{"name":"a","count":"5"},{"name":2,"post_count":7}]}""")
            .trendingTags(10)
        val suggestions = adapter(
            """[null,"x",{"label":"no value (3)"},{"value":"a","label":"a (1,200)"},{"value":2,"label":null}]""",
            GelbooruSite.RULE34XXX,
        ).autocompleteTags("a", 10)

        assertEquals(listOf("a" to 5, "2" to 7), tags.map { it.text to it.count })
        assertEquals(listOf("a" to 1200, "2" to null), suggestions.map { it.text to it.count })
    }
}
