package com.theoriacodex.sources.pixiv

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.testing.FakeCredentialsProvider
import com.theoriacodex.sources.testing.FakeHttpClient
import com.theoriacodex.sources.testing.ScriptedHttpClient
import com.theoriacodex.sources.testing.commentTestPost
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PixivLooseJsonTest {
    private val credentials = FakeCredentialsProvider().apply {
        pixivTokens = PixivAuthTokens("access", "refresh", Long.MAX_VALUE)
    }

    private fun adapterReturning(body: String) = PixivSourceAdapter(
        httpClient = FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(200, body) },
        credentialsProvider = credentials,
        minRequestIntervalMs = 0L,
    )

    @Test
    fun `an illustration reads numbers as strings and skips wrong types and nulls`() = runTest {
        val adapter = adapterReturning(
            """
            {"illust":{"id":"7","type":3,"title":12,"width":"800","height":600.9,"create_date":null,
              "image_urls":{"medium":" https://i.pximg.net/m.jpg ","large":null,"square_medium":"x"},
              "meta_single_page":[],"meta_pages":[null,"x",{"image_urls":null},{"image_urls":{}},
                {"image_urls":{"original":"https://i.pximg.net/o.png","medium":"https://i.pximg.net/p.jpg"}}],
              "user":{"id":"3","name":" artist "},"unknown":{"a":1},
              "tags":[null,"x",{"name":null,"translated_name":"only"},{"name":"a","translated_name":null},
                      {"name":"a","translated_name":"ay"},{"name":5,"translated_name":6}]}}
            """,
        )

        val post = requireNotNull(adapter.resolvePost(PostId(SourceKey.PIXIV, "7")))

        assertEquals("7", post.id.sourcePostId)
        assertEquals("12", post.title)
        assertEquals(800 to 600, post.width to post.height)
        assertNull(post.createdAtEpochMs)
        assertEquals("https://i.pximg.net/m.jpg", post.preview.url)
        assertEquals("https://i.pximg.net/m.jpg", post.full?.url)
        assertEquals(listOf("https://i.pximg.net/o.png"), post.media.map { it.url })
        assertEquals("artist" to "3", post.authorName to post.creatorProfile?.profileId)
        assertEquals(listOf("only", "a", "ay", "5", "6"), post.canonicalTags)
        assertEquals(listOf("a" to "ay", "5" to "6"), post.taxonomy.map { it.value to it.translation })
    }

    @Test
    fun `ugoira frame delays count from strings and skip what is not a delay`() = runTest {
        val http = ScriptedHttpClient()
        http.enqueueGet(
            url = "https://app-api.pixiv.net/v1/illust/detail",
            query = mapOf("illust_id" to "9"),
            body = """{"illust":{"id":9,"type":"ugoira"}}""",
        )
        http.enqueueGet(
            url = "https://app-api.pixiv.net/v1/ugoira/metadata",
            query = mapOf("illust_id" to "9"),
            body = """{"ugoira_metadata":{"frames":[{"delay":"100"},{"delay":1},{"delay":null},{},null,"x"]}}""",
        )

        val adapter = PixivSourceAdapter(http, credentials, minRequestIntervalMs = 0L)

        assertEquals(116L, adapter.resolvePost(PostId(SourceKey.PIXIV, "9"))?.durationMs)
        http.assertExhausted()
    }

    @Test
    fun `comments read ids from strings and flags from words`() = runTest {
        val adapter = adapterReturning(
            """
            {"next_url":" ","comments":[null,"x",{"comment":"no id"},
              {"id":"1","comment":4,"user":null,"stamp":[],"has_replies":"TRUE","date":"bad"},
              {"id":2,"user":{"id":"8","name":null,"profile_image_urls":{"medium":""}},"has_replies":1}]}
            """,
        )

        val page = adapter.comments(commentTestPost(SourceKey.PIXIV, "5"), pageToken = "https://app-api.pixiv.net/next")

        assertEquals(listOf("1", "2"), page.comments.map { it.id })
        assertEquals(listOf("4", ""), page.comments.map { it.body })
        assertEquals(listOf(true, false), page.comments.map { it.hasReplies })
        assertNull(page.comments[0].author)
        assertNull(page.comments[1].authorAvatarUrl)
        assertEquals("8", page.comments[1].author?.displayName)
        assertNull(page.nextPageToken)
    }

    @Test
    fun `tag suggestions skip what has no name and a body that is not an object fails`() = runTest {
        val adapter = adapterReturning(
            """{"tags":[null,"x",{"name":null},{"name":" a ","translated_name":"A"},{"name":2,"translated_name":[1]},{"name":"b","translated_name":"b2"}]}""",
        )

        assertEquals(
            listOf("a" to null, "2" to null, "b" to "b2"),
            adapter.autocompleteTags("a", 10).map { it.text to it.alternateText },
        )

        listOf("", "null", "[]", "Unauthorized", "<html><body>no</body></html>").forEach { body ->
            val reason = try {
                adapterReturning(body).autocompleteTags("a", 10)
                null
            } catch (failure: SourceAdapterException) {
                failure.reason
            }
            assertEquals(body, SourceFailureReason.PARSE, reason)
        }
    }
}
