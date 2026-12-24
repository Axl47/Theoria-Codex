package com.theoriacodex.app.source

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PostResolutionFlightsTest {
    private val id = PostId(SourceKey.IWARA, "1")
    private val post = Post(
        id = id,
        preview = ImageRef("https://example.test/1.jpg", null, "image/jpeg"),
        full = null,
        media = emptyList(),
        pageUrl = "https://example.test/1",
        width = 1,
        height = 1,
        canonicalTags = emptyList(),
        rawTags = emptyList(),
        authorName = null,
        createdAtEpochMs = null,
    )

    @Test
    fun `overlapping callers share one request and later callers start a new one`() = runTest {
        val flights = PostResolutionFlights()
        val release = CompletableDeferred<Unit>()
        var requests = 0
        val fetch: suspend () -> Post? = { requests++; release.await(); post }

        val first = async { flights.resolve(id, fetch) }
        val second = async { flights.resolve(id, fetch) }
        runCurrent()
        release.complete(Unit)

        assertSame(post, first.await())
        assertSame(post, second.await())
        assertEquals(1, requests)
        assertSame(post, flights.resolve(id, fetch))
        assertEquals(2, requests)
    }
}
