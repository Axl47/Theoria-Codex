package com.theoriacodex.domain.orchestration

import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.adapter.SearchMetadataSourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceCapabilities
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SearchTermGroup
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.theoriacodex.domain.testing.FakeSourceAdapter

class SearchMetadataHydrationTest {
    @Test
    fun `overlapping branches hydrate each original post id once (ADR 0011)`() = runTest {
        val resolved = mutableListOf<String>()
        val adapter = SparseAdapter(
            search = { query, _ ->
                Page(if ("cat" in query.includeTags) listOf(post("a"), post("shared"))
                    else listOf(post("shared"), post("alias"), post("gone")), "next")
            },
            resolve = { sparse ->
                resolved += sparse.id.sourcePostId
                when (sparse.id.sourcePostId) {
                    "a", "alias" -> post("canonical", "cat", "red")
                    "shared" -> post("shared", "dog", "green")
                    else -> null
                }
            },
        )

        val page = testOrchestrator().searchSource(adapter, groupedQuery(), null)

        assertEquals(listOf("canonical"), page.items.map { it.id.sourcePostId })
        assertEquals(listOf("a", "shared", "alias", "gone"), resolved)
        assertNotNull(page.nextPageToken)
    }

    @Test
    fun `a search of one source checks each card's own tags before leaving out excluded ones`() = runTest {
        val adapter = SparseAdapter(
            search = { _, _ -> Page(listOf(post("a"), post("b")), "next") },
            resolve = { sparse -> post(sparse.id.sourcePostId, if (sparse.id.sourcePostId == "a") "Long Hair" else "short hair") },
        )
        val query = plainQuery().copy(mode = QueryMode.Source(SourceKey.RULE34VIDEO), excludeTerms = listOf(SearchTerm("long_hair")))

        val page = testOrchestrator().searchSource(adapter, query, null)

        assertEquals(listOf("b"), page.items.map { it.id.sourcePostId })
        assertEquals("next", page.nextPageToken)
    }

    @Test
    fun `search without local predicates keeps sparse cards and does not hydrate`() = runTest {
        val sparse = post("a")
        val adapter = SparseAdapter(search = { _, _ -> Page(listOf(sparse), "next") })

        val page = testOrchestrator().searchSource(adapter, plainQuery(), null)

        assertEquals(listOf(sparse), page.items)
        assertEquals("next", page.nextPageToken)
    }

    @Test
    fun `metadata deadline cancels at most five active resolutions and preserves another source`() = runTest {
        var active = 0
        var maximum = 0
        val sparse = SparseAdapter(
            search = { _, _ -> Page((1..8).map { post(it.toString()) }, "next") },
            resolve = {
                active += 1
                maximum = maxOf(maximum, active)
                try { awaitCancellation() } finally { active -= 1 }
            },
        )
        val healthy = SparseAdapter(
            sourceKey = SourceKey.GELBOORU,
            search = { _, _ -> Page(listOf(post("healthy", "cat", "red").copy(
                id = PostId(SourceKey.GELBOORU, "healthy"),
            )), null) },
            resolve = { it },
        )
        val result = testOrchestrator(
            mapOf(sparse.sourceKey to sparse, healthy.sourceKey to healthy), sourceTimeoutMs = 100L,
        ).search(groupedQuery(), setOf(sparse.sourceKey, healthy.sourceKey), emptyMap(), emptyMap())

        assertEquals(5, maximum)
        assertEquals(0, active)
        assertEquals(listOf("healthy"), result.items.map { it.id.sourcePostId })
        assertEquals(SourceFailureReason.NETWORK, result.statuses.single { it.source == sparse.sourceKey }.failureReason)
    }

    @Test
    fun `leaving during metadata acquisition cancels work without publishing a page`() = runTest {
        val started = CompletableDeferred<Unit>()
        var cancelled = false
        var result: Page<Post>? = null
        val adapter = SparseAdapter(
            search = { _, _ -> Page(listOf(post("a")), "next") },
            resolve = {
                started.complete(Unit)
                try { awaitCancellation() } finally { cancelled = true }
            },
        )
        val job = launch {
            result = testOrchestrator().searchSource(adapter, groupedQuery(), null)
        }
        started.await()
        job.cancelAndJoin()

        assertTrue(cancelled)
        assertEquals(null, result)
    }

    @Test
    fun `metadata failures remain failures instead of becoming empty successful results (ADR 0008, 0011)`() = runTest {
        val adapter = SparseAdapter(
            search = { _, _ -> Page(listOf(post("a")), "next") },
            resolve = { throw SourceAdapterException(SourceFailureReason.PARSE, "Changed detail page") },
        )
        val result = testOrchestrator(mapOf(adapter.sourceKey to adapter))
            .search(groupedQuery(), setOf(adapter.sourceKey), emptyMap(), emptyMap())

        assertTrue(result.items.isEmpty())
        assertEquals(SourceRunState.FAILED, result.statuses.single().state)
        assertEquals(SourceFailureReason.PARSE, result.statuses.single().failureReason)
    }

    @Test
    fun `a source-wide failure on one detail page still fails the page (ADR 0011)`() = runTest {
        val adapter = SparseAdapter(
            search = { _, _ -> Page(listOf(post("blocked"), post("a")), "next") },
            resolve = { sparse ->
                if (sparse.id.sourcePostId == "blocked") {
                    throw SourceAdapterException(SourceFailureReason.RATE_LIMITED, "Too many requests")
                }
                post(sparse.id.sourcePostId, "cat", "red")
            },
        )
        val result = testOrchestrator(mapOf(adapter.sourceKey to adapter))
            .search(groupedQuery(), setOf(adapter.sourceKey), emptyMap(), emptyMap())

        assertEquals(SourceFailureReason.RATE_LIMITED, result.statuses.single().failureReason)
    }

    @Test
    fun `one unparseable detail page drops only that post and keeps the page (ADR 0011)`() = runTest {
        val adapter = SparseAdapter(
            search = { _, _ -> Page(listOf(post("broken"), post("a")), "next") },
            resolve = { sparse ->
                if (sparse.id.sourcePostId == "broken") {
                    throw SourceAdapterException(SourceFailureReason.PARSE, "page missing playable video URL")
                }
                post(sparse.id.sourcePostId, "cat", "red")
            },
        )
        val result = testOrchestrator(mapOf(adapter.sourceKey to adapter))
            .search(groupedQuery(), setOf(adapter.sourceKey), emptyMap(), emptyMap())

        assertEquals(listOf("a"), result.items.map { it.id.sourcePostId })
        assertEquals(null, result.statuses.single().failureReason)
    }

    @Test
    fun `a post the source reports gone is dropped even when its listing matches (ADR 0011)`() = runTest {
        val adapter = SparseAdapter(
            search = { _, _ -> Page(listOf(post("gone", "cat", "red"), post("a", "cat", "red")), null) },
            resolve = { sparse -> if (sparse.id.sourcePostId == "gone") null else post(sparse.id.sourcePostId, "cat", "red") },
        )

        val page = testOrchestrator().searchSource(adapter, groupedQuery(), null)

        assertEquals(listOf("a"), page.items.map { it.id.sourcePostId })
    }

    @Test
    fun `hydration leaves the provider's continuation token as it was (ADR 0011)`() = runTest {
        val adapter = SparseAdapter(
            search = { _, _ -> Page(listOf(post("gone"), post("a")), "provider-next") },
            resolve = { sparse -> if (sparse.id.sourcePostId == "gone") null else post("a", "cat") },
        )

        val result = testOrchestrator(mapOf(adapter.sourceKey to adapter)).search(
            plainQuery().copy(excludeTerms = listOf(SearchTerm("blocked"))), setOf(adapter.sourceKey), emptyMap(), emptyMap(),
        )

        assertEquals(listOf("a"), result.items.map { it.id.sourcePostId })
        assertEquals("provider-next", result.nextPageTokens[adapter.sourceKey])
    }

    private class SparseAdapter(
        sourceKey: SourceKey = SourceKey.RULE34VIDEO,
        search: suspend (Query, String?) -> Page<Post>,
        private val resolve: suspend (Post) -> Post? = { error("Unexpected metadata resolution") },
    ) : SourceAdapter by FakeSourceAdapter(
        sourceKey,
        SourceCapabilities(true, true, true, false, false, false, false),
        onSearch = search,
        onResolve = { error("Use metadata capability") },
    ),
        SearchMetadataSourceAdapter {
        override suspend fun resolveSearchMetadata(post: Post) = resolve(post)
    }

    private fun plainQuery() = Query(
        mode = QueryMode.Unified, includeTerms = emptyList(), excludeTerms = emptyList(),
        sort = SortMode.NEWEST, dateRange = null,
    )

    private fun groupedQuery() = plainQuery().withIncludeTermGroups(listOf(
        SearchTermGroup(listOf(SearchTerm("cat"), SearchTerm("dog"))),
        SearchTermGroup(listOf(SearchTerm("red"), SearchTerm("blue"))),
    ))

    private fun post(id: String, vararg tags: String) = Post(
        id = PostId(SourceKey.RULE34VIDEO, id), preview = ImageRef("https://example.test/$id.jpg", null, "image/jpeg"),
        full = null, pageUrl = null, width = null, height = null, canonicalTags = tags.toList(),
        rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
    )
}
