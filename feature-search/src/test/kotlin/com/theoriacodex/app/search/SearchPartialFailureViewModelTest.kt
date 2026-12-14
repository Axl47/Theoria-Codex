package com.theoriacodex.app.search

import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal class SearchPartialFailureViewModelTest : SearchViewModelTestFixture() {
    @Test fun `retrying a failed source keeps the successful results`() = runTest(mainDispatcherRule.dispatcher) {
        val pixiv = ViewModelSearchAdapter()
        val aibooru = ViewModelSearchAdapter(SourceKey.AIBOORU).apply { failingTags += "fox" }
        val owner = viewModel(pixiv, additionalAdapters = listOf(aibooru))
        restore(owner)
        owner.onAction(SearchAction.SelectMode(QueryMode.Source(SourceKey.PIXIV)))
        owner.onAction(SearchAction.ToggleTemporarySource(SourceKey.AIBOORU))
        owner.onAction(SearchAction.AddIncludeTerm(SearchTerm("fox")))
        owner.onAction(SearchAction.ApplyDraft)
        advanceUntilIdle()

        assertOneOfTwoSucceeded(owner)
        val successful = resultIds(owner)
        assertEquals(listOf("fox-result"), successful)

        owner.onAction(SearchAction.RetrySource(SourceKey.AIBOORU))
        advanceUntilIdle()
        assertOneOfTwoSucceeded(owner)
        assertEquals(successful, resultIds(owner))

        aibooru.failingTags.clear()
        val pixivRequests = pixiv.searchCount
        owner.onAction(SearchAction.RetrySource(SourceKey.AIBOORU))
        advanceUntilIdle()
        assertNull(owner.state.value.partialSourceOutcome)
        assertEquals("fox-result", resultIds(owner).first())
        assertEquals(pixivRequests, pixiv.searchCount)
    }

    private fun assertOneOfTwoSucceeded(owner: SearchViewModel) {
        val outcome = requireNotNull(owner.state.value.partialSourceOutcome)
        assertEquals(1, outcome.succeeded)
        assertEquals(2, outcome.attempted)
        assertEquals(listOf(SourceKey.AIBOORU), outcome.failures.map { it.source })
    }
}
