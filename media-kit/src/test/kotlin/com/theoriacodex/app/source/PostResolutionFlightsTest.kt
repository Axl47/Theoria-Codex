package com.theoriacodex.app.source

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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

    @Test
    fun `the first caller leaving does not cancel the request another caller waits on`() = runTest {
        val flights = PostResolutionFlights()
        val release = CompletableDeferred<Unit>()
        var requests = 0
        val fetch: suspend () -> Post? = { requests++; release.await(); post }

        val first = launch { flights.resolve(id, fetch) }
        val second = async { flights.resolve(id, fetch) }
        runCurrent()
        first.cancel()
        runCurrent()
        release.complete(Unit)

        assertSame(post, second.await())
        assertEquals(1, requests)
    }

    @Test
    fun `the request is cancelled once every caller has left`() = runTest {
        val flights = PostResolutionFlights()
        val cancelled = CompletableDeferred<Unit>()
        val fetch: suspend () -> Post? = { try { awaitCancellation() } finally { cancelled.complete(Unit) } }

        val caller = launch { flights.resolve(id, fetch) }
        runCurrent()
        caller.cancel()
        advanceUntilIdle()

        assertTrue(cancelled.isCompleted)
    }

    @Test
    fun `a failure reaches every caller with its source failure reason`() = runTest {
        val flights = PostResolutionFlights()
        val release = CompletableDeferred<Unit>()
        val failure = SourceAdapterException(SourceFailureReason.RATE_LIMITED, "slow down")
        val fetch: suspend () -> Post? = { release.await(); throw failure }

        val callers = List(2) { async { runCatching { flights.resolve(id, fetch) }.exceptionOrNull() } }
        runCurrent()
        release.complete(Unit)

        callers.forEach {
            assertEquals(SourceFailureReason.RATE_LIMITED, (it.await() as SourceAdapterException).reason)
        }
    }

    @Test
    fun `a resolved post is reused within its time, never across credential scopes, and is forgotten on request (ADR 0229)`() = runTest {
        var scope = "signed-in"
        var nowMs = 0L
        val flights = PostResolutionFlights(credentialScope = { scope }, now = { nowMs })
        var requests = 0
        val fetch: suspend () -> Post? = { requests++; post }

        flights.resolve(id, fetch)
        nowMs = RESOLVED_TTL_MS
        assertSame(post, flights.resolve(id, fetch))
        assertEquals(1, requests)

        scope = "signed-out"
        assertNull(flights.cached(id))
        flights.resolve(id, fetch)
        assertEquals(2, requests)

        flights.forget(id)
        assertNull(flights.cached(id))
        nowMs += RESOLVED_TTL_MS + 1
        flights.resolve(id, fetch)
        nowMs += RESOLVED_TTL_MS + 1
        assertNull(flights.cached(id))
        assertEquals(3, requests)
    }

    @Test
    fun `a sign-out or a failed open during a resolution keeps its result out of the cache (ADR 0229)`() = runTest {
        var cookies = "session=a"
        val flights = PostResolutionFlights(resolvedPostCredentialScope({ 0L }, siteCookies = { cookies }))

        flights.resolve(id) { cookies = ""; post }
        assertNull(flights.cached(id))

        flights.resolve(id) { flights.forget(id); post }
        assertNull(flights.cached(id))
    }

    @Test
    fun `callers under different credential scopes never share a resolution (ADR 0229)`() = runTest {
        var scope = "signed-in"
        val flights = PostResolutionFlights(credentialScope = { scope })
        val release = CompletableDeferred<Unit>()
        val signedOut = post.copy(pageUrl = "https://example.test/signed-out")
        val first = async { flights.resolve(id) { release.await(); post } }
        runCurrent()

        scope = "signed-out"
        val second = async { flights.resolve(id) { signedOut } }
        release.complete(Unit)

        assertSame(post, first.await())
        assertSame(signedOut, second.await())
        assertSame(signedOut, flights.cached(id))
    }

    @Test
    fun `the credential scope follows the site's cookies and leaves out a source that keeps its own credentials (ADR 0229)`() {
        var cookies = "session=a"
        val extension = requireNotNull(SourceKey.parse("custom_extension_test"))
        val scope = resolvedPostCredentialScope({ 0L }, { it == extension }) { cookies }
        val signedIn = scope(SourceKey.IWARA)

        cookies = "session=b"

        assertNotEquals(signedIn, scope(SourceKey.IWARA))
        assertNull(scope(extension))
    }

    @Test
    fun `a resolution started ahead is joined by a later open for a bounded time and starts nothing itself (ADR 0229)`() = runTest {
        var scope = "signed-in"
        val flights = PostResolutionFlights(credentialScope = { scope })
        val release = CompletableDeferred<Unit>()
        var requests = 0

        assertNull(flights.settled(id, waitMs = 1_000))
        flights.resolveAhead(id, backgroundScope) { requests++; release.await(); post }
        runCurrent()
        assertNull(flights.settled(id, waitMs = 100))
        scope = "signed-out"
        assertNull(flights.settled(id, waitMs = 100))
        scope = "signed-in"
        release.complete(Unit)

        assertSame(post, flights.settled(id, waitMs = 100))
        assertEquals(1, requests)
    }
}
