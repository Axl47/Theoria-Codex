package com.theoriacodex.app.search

import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class SearchPageRecoveryTest : SearchViewModelTestFixture() {
    @Test
    fun `later results show as each source answers while the page is still loading`() =
        runTest(mainDispatcherRule.dispatcher) {
            val release = CompletableDeferred<Unit>()
            val owner = viewModel(ViewModelSearchAdapter(), executionService = { delegate ->
                object : SearchExecutionService by delegate {
                    override suspend fun executePage(
                        continuation: SearchContinuation,
                        onPartial: (suspend (List<Post>) -> Unit)?,
                    ): SearchPageResult {
                        val finished = delegate.executePage(continuation) as SearchPageResult.Success
                        onPartial?.invoke(finished.posts)
                        release.await()
                        return finished
                    }
                }
            })
            restore(owner)
            owner.onAction(SearchAction.SelectMode(QueryMode.Source(SourceKey.PIXIV)))
            owner.onAction(SearchAction.AddIncludeTerm(SearchTerm("paged")))
            owner.onAction(SearchAction.ApplyDraft)
            advanceUntilIdle()
            val before = resultIds(owner)

            owner.onAction(SearchAction.LoadNextPage)
            advanceUntilIdle()
            val early = resultIds(owner)
            assertTrue(early.size > before.size)
            assertTrue(owner.state.value.loadingMore)

            release.complete(Unit)
            advanceUntilIdle()
            assertEquals(early, resultIds(owner))
            assertFalse(owner.state.value.loadingMore)
        }

    @Test fun `scrolling on while a refresh runs leaves it alone, and after it fails loads the next page (ADR 0082)`() =
        runTest(mainDispatcherRule.dispatcher) {
            val answer = CompletableDeferred<Unit>()
            var roots = 0
            val owner = viewModel(ViewModelSearchAdapter(), executionService = { delegate ->
                object : SearchExecutionService by delegate {
                    override suspend fun executeInitial(
                        query: Query,
                        sourceScope: SearchSourceScope,
                        sources: SearchSources,
                        onPartial: (suspend (SearchExecutionResult.Success) -> Unit)?,
                    ): SearchExecutionResult {
                        if (++roots == 1) return delegate.executeInitial(query, sourceScope, sources)
                        answer.await()
                        error("offline")
                    }
                }
            })
            restore(owner)
            owner.onAction(SearchAction.SelectMode(QueryMode.Source(SourceKey.PIXIV)))
            owner.onAction(SearchAction.AddIncludeTerm(SearchTerm("paged")))
            owner.onAction(SearchAction.ApplyDraft)
            advanceUntilIdle()

            owner.onAction(SearchAction.Retry)
            owner.onAction(SearchAction.LoadNextPage)
            runCurrent()
            assertTrue(owner.state.value.loading)
            assertEquals(listOf("paged-result"), resultIds(owner))

            answer.complete(Unit)
            advanceUntilIdle()
            assertEquals("offline", owner.state.value.content.error?.message)
            owner.onAction(SearchAction.LoadNextPage)
            advanceUntilIdle()
            assertEquals(2, roots)
            assertEquals(listOf("paged-result", "paged-page"), resultIds(owner))
        }

    @Test fun `Retry preserves healthy results and resumes the failed page instead of restarting Search`() =
        runTest(mainDispatcherRule.dispatcher) {
            var roots = 0
            val tokens = mutableListOf<String?>()
            val owner = viewModel(ViewModelSearchAdapter(), executionService = { delegate ->
                object : SearchExecutionService by delegate {
                    override suspend fun executeInitial(
                        query: Query,
                        sourceScope: SearchSourceScope,
                        sources: SearchSources,
                        onPartial: (suspend (SearchExecutionResult.Success) -> Unit)?,
                    ): SearchExecutionResult {
                        roots++
                        return delegate.executeInitial(query, sourceScope, sources)
                    }
                    override suspend fun executePage(
                        continuation: SearchContinuation,
                        onPartial: (suspend (List<Post>) -> Unit)?,
                    ): SearchPageResult {
                        tokens += continuation.cursor.pageTokens[SourceKey.PIXIV]
                        return if (tokens.size == 1) SearchPageResult.Failure(continuation.executionKey, emptyList(), "offline")
                        else delegate.executePage(continuation)
                    }
                }
            })
            restore(owner)
            owner.onAction(SearchAction.SelectMode(QueryMode.Source(SourceKey.PIXIV)))
            owner.onAction(SearchAction.AddIncludeTerm(SearchTerm("paged")))
            owner.onAction(SearchAction.ApplyDraft)
            advanceUntilIdle()
            owner.onAction(SearchAction.LoadNextPage)
            advanceUntilIdle()
            assertEquals(listOf("paged-result"), resultIds(owner))
            owner.onAction(SearchAction.Retry)
            advanceUntilIdle()
            assertEquals(1, roots)
            assertEquals(listOf("next", "next"), tokens)
            assertEquals(listOf("paged-result", "paged-page"), resultIds(owner))
        }
}
