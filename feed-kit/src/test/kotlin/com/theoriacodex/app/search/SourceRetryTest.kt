package com.theoriacodex.app.search
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.adapter.UnifiedQueryTranslatingSourceAdapter
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.UnifiedSearchOrchestrator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.theoriacodex.domain.testing.FakeRegistry

class SourceRetryTest {
    @Test
    fun `another source's unknown error is not reported as Pixiv's`() = runTest {
        val registry = FakeRegistry(listOf(TestAdapter(SourceKey.GELBOORU)))
        val failing = object : SourceAdapterRegistry by registry {
            override fun unifiedOrchestrator(): UnifiedSearchOrchestrator =
                throw SourceAdapterException(SourceFailureReason.UNKNOWN, "Gelbooru broke")
        }
        val owner = testSearchCoordinator(failing)

        val result = owner.executeInitial(unifiedQuery("tag"), SearchSourceScope.GlobalUnified)

        assertEquals("Gelbooru broke", (result as SearchExecutionResult.Failure).message)
    }

    @Test
    fun `a single-source first page failure reaches Diagnostics`() = runTest {
        val pixiv = TestAdapter(SourceKey.PIXIV).apply {
            failure = SourceAdapterException(SourceFailureReason.AUTH_REQUIRED, "credentials required")
        }
        val reports = mutableListOf<String>()
        Diagnostics.install { area, message, _ -> reports += "$area: $message" }
        try {
            val owner = testSearchCoordinator(FakeRegistry(listOf(pixiv)))
            owner.executeInitial(query(SourceKey.PIXIV, "tag"), SearchSourceScope.Single(SourceKey.PIXIV))
        } finally {
            Diagnostics.install { _, _, _ -> }
        }

        assertEquals(listOf("source: ${SourceKey.PIXIV.id} failed: AUTH_REQUIRED"), reports)
    }

    @Test
    fun `a failed next page stops automatic demand and Retry asks for exactly that page`() = runTest {
        val pixiv = TestAdapter(SourceKey.PIXIV)
        val gelbooru = TestAdapter(SourceKey.GELBOORU)
        val owner = testSearchCoordinator(FakeRegistry(listOf(pixiv, gelbooru)))
        owner.initializeRoute()
        val query = unifiedQuery("retry")
        val initial = owner.executeInitial(query, SearchSourceScope.GlobalUnified) as SearchExecutionResult.Success
        gelbooru.failure = SourceAdapterException(SourceFailureReason.NETWORK, "offline")
        val page = owner.executePage(initial.continuation) as SearchPageResult.Success
        assertEquals("next", page.continuation.cursor.pageTokens[SourceKey.GELBOORU])
        assertEquals(null, page.continuation.cursor.pageTokens[SourceKey.PIXIV])
        assertFalse(page.continuation.canLoadMore)
        gelbooru.failure = null
        val gelbooruCalls = gelbooru.searchedTags.size
        owner.executePage(page.continuation)
        assertEquals(gelbooruCalls, gelbooru.searchedTags.size)
        val pixivCalls = pixiv.searchedTags.size
        val retry = owner.retrySource(query, SearchSourceScope.GlobalUnified, page.continuation,
            SourceKey.GELBOORU) as SearchPageResult.Success
        assertEquals(pixivCalls, pixiv.searchedTags.size)
        assertEquals(listOf("retry-1"), retry.posts.map { it.id.sourcePostId })
        assertEquals(initial.executionKey, retry.executionKey)
        assertTrue(retry.continuation.failedSources.isEmpty())
        assertFalse(retry.continuation.canLoadMore)
    }

    @Test
    fun `sources retried one after another with no answer to continue each search their own spelling`() = runTest {
        val hitomi = TestAdapter(SourceKey.HITOMI)
        val translating = object : SourceAdapter by hitomi, UnifiedQueryTranslatingSourceAdapter {
            override fun translateUnifiedQuery(query: Query): Query =
                query.withIncludeTermsAsRequired(query.includeTerms.map { SearchTerm("${it.value} translated") })
        }
        val owner = testSearchCoordinator(FakeRegistry(listOf(TestAdapter(SourceKey.PIXIV), translating)))
        owner.initializeRoute()
        val query = unifiedQuery("cat")

        val first = owner.retrySource(query, SearchSourceScope.GlobalUnified, null, SourceKey.PIXIV) as SearchPageResult.Success
        owner.retrySource(query, SearchSourceScope.GlobalUnified, first.continuation, SourceKey.HITOMI)

        assertEquals(listOf(listOf("cat translated")), hitomi.searchedTags)
    }

    @Test
    fun `single source retry preserves native facets and excludes other providers`() = runTest {
        val adapter = TestAdapter(SourceKey.NHENTAI)
        val owner = testSearchCoordinator(FakeRegistry(listOf(adapter)))
        owner.initializeRoute()
        val query = query(SourceKey.NHENTAI, "").withIncludeTermsAsRequired(listOf(SearchTerm("japanese", SearchFacet.LANGUAGE)))
        val result = owner.retrySource(query, SearchSourceScope.Single(SourceKey.NHENTAI), null,
            SourceKey.NHENTAI) as SearchPageResult.Success
        assertEquals(query, adapter.searchedQueries.single())
        assertEquals("next", result.continuation.cursor.pageTokens[SourceKey.NHENTAI])
    }
}
