package com.theoriacodex.sources.danbooru

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.CommentHint
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.testing.FakeHttpClient
import com.theoriacodex.sources.testing.commentTestPost
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DanbooruLooseJsonTest {
    private fun adapter(body: String, statusCode: Int = 200) = DanbooruSourceAdapter(
        DanbooruSite.DANBOORU,
        FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(statusCode, body) },
    )

    private suspend fun resolve(body: String) = adapter(body).resolvePost(PostId(SourceKey.DANBOORU, "5"))

    private suspend fun failureOf(block: suspend () -> Unit): SourceAdapterException? = try {
        block()
        null
    } catch (failure: SourceAdapterException) {
        failure
    }

    @Test
    fun `a post reads numbers as strings and skips wrong types`() = runTest {
        val post = requireNotNull(
            resolve(
                """
                {"id":"5","file_url":"https://cdn/x.jpg","large_file_url":null,"file_ext":"jpg",
                 "image_width":"640","image_height":480.9,"tag_string":"a  b","tag_string_artist":7,
                 "preview_file_url":"https://cdn/p.jpg","created_at":null,"md5":[],"source":{},
                 "pixiv_id":"9","last_commented_at":null,
                 "media_asset":{"duration":"1.5","variants":[null,"x",{"type":"720x720","url":null}]}}
                """,
            ),
        )

        assertEquals("5", post.id.sourcePostId)
        assertEquals(listOf("a", "b"), post.canonicalTags)
        assertEquals(640 to 480, post.width to post.height)
        assertEquals("https://cdn/p.jpg", post.preview.url)
        assertEquals("7", post.authorName)
        assertEquals("https://www.pixiv.net/artworks/9", post.originUrl)
        assertEquals(CommentHint.None, post.commentHint)
        assertEquals(1_500L, post.durationMs)
    }

    @Test
    fun `the comment hint tells an absent field from a null one`() = runTest {
        val absent = requireNotNull(resolve("""{"id":1,"file_url":"https://cdn/x.jpg"}"""))
        val dated = requireNotNull(resolve("""{"id":1,"file_url":"https://cdn/x.jpg","last_commented_at":"2024"}"""))

        assertNull(absent.commentHint)
        assertEquals(CommentHint.Some, dated.commentHint)
    }

    @Test
    fun `a record with a null id is not a hidden post and a body that is not an object fails`() = runTest {
        assertNull(resolve("""{"success":false}"""))
        assertEquals(SourceFailureReason.AUTH_REQUIRED, failureOf { resolve("""{"id":null}""") }?.reason)
        listOf("", "null", "[]", "Unauthorized", "{").forEach { body ->
            assertEquals(body, SourceFailureReason.PARSE, failureOf { resolve(body) }?.reason)
        }
    }

    @Test
    fun `comments, tags and the provider's message are read loosely`() = runTest {
        val comments = adapter(
            """[null,"x",{"id":"1","is_deleted":"TRUE"},{"id":"2","is_deleted":0,"body":3,"creator":[]},
                {"id":3,"creator":{"id":"4","name":null}}]""",
        ).comments(commentTestPost(SourceKey.DANBOORU, "5"), pageToken = null)
        val tags = adapter("""[null,"x",{"name":null},{"name":"a","post_count":"5"},{"name":2,"count":7}]""")
            .trendingTags(10)
        val refused = failureOf { adapter("""{"message":" You cannot search that "}""", 422).trendingTags(10) }

        assertEquals(listOf("2", "3"), comments.comments.map { it.id })
        assertEquals("3", comments.comments[0].body)
        assertEquals("4", comments.comments[1].author?.displayName)
        assertEquals(2, comments.total)
        assertEquals(listOf("a" to 5, "2" to 7), tags.map { it.text to it.count })
        assertEquals(true, refused?.message?.contains("You cannot search that"))
    }
}
