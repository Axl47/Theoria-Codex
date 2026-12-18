package com.theoriacodex.sources.iwara

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.testing.FakeHttpClient
import com.theoriacodex.sources.testing.ScriptedHttpClient
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IwaraLooseJsonTest {
    private val blankQuery = Query(
        mode = QueryMode.Source(SourceKey.IWARA),
        includeTags = emptyList(),
        excludeTags = emptyList(),
        sort = SortMode.NEWEST,
        dateRange = null,
        minScore = null,
    )

    private fun adapterReturning(body: String) = IwaraSourceAdapter(
        FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(200, body) },
    )

    @Test
    fun `a listing reads numbers as strings, skips wrong types and keeps what has an id`() = runTest {
        val adapter = adapterReturning(
            """
            {"page":"0","limit":"2","count":"5","unknown":null,"results":[null,"x",{"slug":"no id"},{"id":null},
              {"id":123,"title":" t ","slug":7,"thumbnail":"3","createdAt":"2024-01-02T03:04:05Z",
               "file":{"id":"f1","width":"640","height":480.7,"duration":"1:05"},
               "customThumbnail":null,"user":{"id":9,"name":null,"username":"u"},
               "tags":[null,"loose",{"id":" a "},{"id":""},{"type":"x"},{"id":5}]},
              {"id":"b","file":{"duration":12.5},"durationMs":null,"duration":true,"user":[],"tags":null,
               "customThumbnail":{"id":"c1","name":"pic.PNG","width":"100"}}
            ]}
            """,
        )

        val page = adapter.search(blankQuery, pageToken = null)

        assertEquals(listOf("123", "b"), page.items.map { it.id.sourcePostId })
        assertEquals("1", page.nextPageToken)
        val (first, second) = page.items
        assertEquals("t", first.title)
        assertEquals("https://www.iwara.tv/video/123/7", first.pageUrl)
        assertEquals("https://i.iwara.tv/image/thumbnail/f1/thumbnail-03.jpg", first.preview.url)
        assertEquals(640 to 480, first.width to first.height)
        assertEquals(65_000L, first.durationMs)
        assertEquals(1_704_164_645_000L, first.createdAtEpochMs)
        assertEquals("u" to "9", first.authorName to first.creatorProfile?.profileId)
        assertEquals(listOf("a", "5"), first.canonicalTags)
        assertEquals("https://i.iwara.tv/image/thumbnail/c1/c1.png", second.preview.url)
        assertEquals(12_500L, second.durationMs)
        assertEquals(100 to null, second.width to second.height)
        assertNull(second.creatorProfile)
    }

    @Test
    fun `tag autocomplete reads ids and types and fails on a body that is not an object`() = runTest {
        val adapter = adapterReturning(
            """{"results":[null,"x",{"id":null},{"id":" a1 ","type":null},{"id":"a2","type":3},{"id":"other"}]}""",
        )

        assertEquals(listOf("a1" to null, "a2" to "3"), adapter.autocompleteTags("a", 10).map { it.text to it.type })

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

    @Test
    fun `a video takes its best file variant and ignores entries that are not variants`() = runTest {
        val http = ScriptedHttpClient()
        http.enqueueGet(
            url = "https://api.iwara.tv/video/v1",
            body = """{"id":"v1","fileUrl":" https://files.iwara.tv/list ","file":{"mime":"video/mp4"}}""",
        )
        http.enqueueGet(
            url = "https://files.iwara.tv/list",
            body = """
                [null,"x",{"name":"Source","type":null,"src":{"view":"//cdn/s","download":"//cdn/d"}},
                 {"name":540,"src":{"view":"  ","download":"https://cdn/540"}},{"name":"360","src":[]},
                 {"name":"preview","src":{"view":"//cdn/p"}}]
            """,
        )

        val post = requireNotNull(IwaraSourceAdapter(http).resolvePost(PostId(SourceKey.IWARA, "v1")))

        assertEquals("https://cdn/s", post.full?.url)
        assertEquals("video/mp4", post.full?.mime)
        assertEquals(listOf("https://cdn/s", "https://cdn/540"), post.full?.videoVariants?.map { it.url })
        http.assertExhausted()
    }

    @Test
    fun `a video whose file list is not a list keeps the parsed post`() = runTest {
        listOf("""{"message":"no"}""", "null", "Unauthorized").forEach { list ->
            val http = ScriptedHttpClient()
            http.enqueueGet("https://api.iwara.tv/video/v1", body = """{"id":"v1","fileUrl":"https://f/l"}""")
            http.enqueueGet("https://f/l", body = list)

            val post = requireNotNull(IwaraSourceAdapter(http).resolvePost(PostId(SourceKey.IWARA, "v1")))

            assertNull(list, post.full)
        }
    }
}
