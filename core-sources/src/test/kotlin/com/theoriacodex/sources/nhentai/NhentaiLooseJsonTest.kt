package com.theoriacodex.sources.nhentai

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.testing.FakeHttpClient
import com.theoriacodex.sources.testing.commentTestPost
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NhentaiLooseJsonTest {
    private val http = FakeHttpClient()
    private val adapter = NhentaiSourceAdapter(http, minRequestIntervalMs = 0L)
    private val id = PostId(SourceKey.NHENTAI, "5")

    private fun respond(body: String) {
        http.nextGetResponse = SourceHttpResponse(200, body)
    }

    @Test
    fun `a gallery reads numbers as strings, skips wrong types and takes a present null cover as a cover`() = runTest {
        respond(
            """
            {"id":"5","media_id":9,"upload_date":"1700000000","num_pages":"3","cover":null,
             "english_title":["x"],"title":{"english":null,"pretty":7},"unknown":{"a":[1]},
             "thumbnail_width":"250","thumbnail_height":353.9,
             "tags":[null,"loose",{"name":null},{"name":"  "},{"type":"tag"},
                     {"name":" solo ","type":" artist ","count":"12"},{"name":2014,"count":-1},
                     {"name":true,"type":null,"count":1.9}],
             "pages":null,"images":{"pages":[null,7,{"t":"p"}],"thumbnail":[]}}
            """,
        )

        val post = requireNotNull(adapter.resolvePost(id))

        assertEquals("5", post.id.sourcePostId)
        assertEquals("7", post.title)
        assertEquals(1_700_000_000_000L, post.createdAtEpochMs)
        assertEquals(listOf("solo", "2014", "true"), post.canonicalTags)
        assertEquals(listOf<Int?>(12, null, 1), post.taxonomy.map { it.count })
        assertEquals(1, post.mediaCount)
        assertEquals("https://i.nhentai.net/galleries/9/3.png", post.media.single().url)
        assertEquals("https://t.nhentai.net/galleries/9/thumb.jpg", post.preview.url)
        assertEquals(listOf("https://t.nhentai.net/galleries/9/cover.jpg"), post.media.single().progressiveUrls)
        assertEquals(250 to 353, post.width to post.height)
    }

    @Test
    fun `a gallery with nulls in place of its lists keeps its page count`() = runTest {
        respond("""{"id":5,"media_id":"m9","num_pages":4,"tags":null,"images":null,"pages":{},"title":"loose"}""")

        val post = requireNotNull(adapter.resolvePost(id))

        assertEquals(4, post.mediaCount)
        assertEquals(emptyList<String>(), post.canonicalTags)
        assertNull(post.title)
        assertEquals(null to null, post.width to post.height)
    }

    @Test
    fun `a gallery without an id is no post and a body that is not an object fails`() = runTest {
        respond("""{"id":null,"media_id":"9"}""")
        assertNull(adapter.resolvePost(id))

        listOf("", "null", "[]", "Unauthorized", "{").forEach { body ->
            respond(body)
            assertEquals(body, SourceFailureReason.PARSE, resolveFailure())
        }
        respond("  <html><body>Just a moment</body></html>")
        assertEquals(SourceFailureReason.NETWORK, resolveFailure())
    }

    private suspend fun resolveFailure(): SourceFailureReason? = try {
        adapter.resolvePost(id)
        null
    } catch (failure: SourceAdapterException) {
        failure.reason
    }

    @Test
    fun `comments read ids and dates from strings and drop what has no id`() = runTest {
        respond(
            """
            {"result":[null,"x",{"body":"no id"},{"id":"9","post_date":"1700000000","body":12,"poster":null},
                       {"id":10,"poster":{"id":"2","username":null,"slug":7,"avatar_url":""}}],
             "num_pages":"3","total":"12"}
            """,
        )

        val page = adapter.comments(commentTestPost(SourceKey.NHENTAI, "123"), pageToken = null)

        assertEquals(listOf("9", "10"), page.comments.map { it.id })
        assertEquals(listOf("12", ""), page.comments.map { it.body })
        assertEquals(1_700_000_000_000L, page.comments[0].createdAtEpochMs)
        assertNull(page.comments[0].author)
        assertNull(page.comments[1].authorAvatarUrl)
        assertEquals("2", page.comments[1].author?.displayName)
        assertEquals("https://nhentai.net/users/2/7", page.comments[1].author?.profileUrl)
        assertEquals(12, page.total)
        assertEquals("2", page.nextPageToken)
    }

    @Test
    fun `tag search needs an id, a name and a count`() = runTest {
        http.nextPostResponse = SourceHttpResponse(
            200,
            """
            [null,"x",{"id":"1","name":" a ","count":"5","type":"tag","url":null},{"id":2,"name":"no count"},
             {"id":3,"name":null,"count":1},{"name":"no id","count":1},{"id":4,"name":9,"count":2}]
            """,
        )

        val suggestions = adapter.autocompleteTags("a", limit = 10)

        assertEquals(listOf("a" to 5, "9" to 2), suggestions.map { it.text to it.count })
        assertEquals("""{"query":"a"}""", http.lastPost?.body)
    }
}
