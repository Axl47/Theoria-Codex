package com.theoriacodex.app.search

import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.SourceRunState
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.theoriacodex.domain.testing.FakeSourceAdapter

@OptIn(ExperimentalCoroutinesApi::class)
internal class SearchSourceRecoveryViewModelTest : SearchViewModelTestFixture() {
    private val a = ViewModelSearchAdapter()
    private val b = RecoveringSource(SourceKey.AIBOORU) { IOException("connection reset") }
    private val c = RecoveringSource(SourceKey.DANBOORU) { SourceAdapterException(SourceFailureReason.RATE_LIMITED, "slow down") }
    private val reconnections = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    @Test fun `retrying a failed source asks only that source again, keeps the others' results and clears its failure`() =
        runTest(mainDispatcherRule.dispatcher) {
            val owner = searched()
            val kept = resultIds(owner)
            val before = asked()
            b.failure = null

            owner.onAction(SearchAction.RetrySource(SourceKey.AIBOORU))
            advanceUntilIdle()

            assertEquals(listOf(before[0], before[1] + 1, before[2]), asked())
            assertTrue(resultIds(owner).containsAll(kept + "AIBOORU-fox"))
            assertEquals(SourceRunState.SUCCESS, owner.status(SourceKey.AIBOORU))
            assertEquals(SourceRunState.FAILED, owner.status(SourceKey.DANBOORU))
        }

    @Test fun `retrying a source while a request runs does nothing`() = runTest(mainDispatcherRule.dispatcher) {
        val owner = searched()
        val before = asked()
        b.failure = null
        val gate = CompletableDeferred<Unit>().also { b.gate = it }
        owner.onAction(SearchAction.RetrySource(SourceKey.AIBOORU))
        runCurrent()
        val running = checkNotNull(owner.state.value.execution.activeRequestId)

        owner.onAction(SearchAction.RetrySource(SourceKey.AIBOORU))
        runCurrent()
        assertEquals(running, owner.state.value.execution.activeRequestId)
        assertEquals(before[1] + 1, b.searchCount)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(before[0], before[1] + 1, before[2]), asked())
    }

    @Test fun `retrying a source that succeeded does nothing`() = runTest(mainDispatcherRule.dispatcher) {
        val owner = searched()
        val before = asked()
        val state = owner.state.value

        owner.onAction(SearchAction.RetrySource(SourceKey.PIXIV))
        advanceUntilIdle()

        assertEquals(before, asked())
        assertEquals(state, owner.state.value)
    }

    @Test fun `a reconnect after a partial failure retries the dropped source once and never the rate-limited one`() =
        runTest(mainDispatcherRule.dispatcher) {
            val owner = searched()
            assertNull(owner.state.value.content.error)
            val before = asked()

            reconnections.emit(Unit)
            advanceUntilIdle()

            assertEquals(listOf(before[0], before[1] + 1, before[2]), asked())
            assertEquals(SourceRunState.FAILED, owner.status(SourceKey.AIBOORU))
            assertEquals(SourceRunState.FAILED, owner.status(SourceKey.DANBOORU))
        }

    @Test fun `a reconnect retries two dropped sources one after the other`() = runTest(mainDispatcherRule.dispatcher) {
        c.failure = { IOException("connection reset") }
        val owner = searched()
        val sources = listOf(b, c)
        val before = sources.map(RecoveringSource::searchCount)
        sources.forEach { it.failure = null }
        val gates = sources.associateWith { CompletableDeferred<Unit>().also { gate -> it.gate = gate } }

        reconnections.emit(Unit)
        runCurrent()
        val started = sources.filterIndexed { index, source -> source.searchCount > before[index] }
        assertEquals(1, started.size)
        val first = started.single()
        val second = sources.single { it != first }

        gates.getValue(first).complete(Unit)
        runCurrent()
        assertEquals(before[sources.indexOf(second)] + 1, second.searchCount)

        gates.getValue(second).complete(Unit)
        advanceUntilIdle()
        assertEquals(before.map { it + 1 }, sources.map(RecoveringSource::searchCount))
        assertEquals(SourceRunState.SUCCESS, owner.status(SourceKey.AIBOORU))
        assertEquals(SourceRunState.SUCCESS, owner.status(SourceKey.DANBOORU))
    }

    private suspend fun TestScope.searched(): SearchViewModel {
        val owner = viewModel(a, additionalAdapters = listOf(b, c), reconnections = reconnections)
        restore(owner)
        owner.onAction(SearchAction.SelectMode(QueryMode.Source(SourceKey.PIXIV)))
        owner.onAction(SearchAction.ToggleTemporarySource(SourceKey.AIBOORU))
        owner.onAction(SearchAction.ToggleTemporarySource(SourceKey.DANBOORU))
        owner.onAction(SearchAction.AddIncludeTerm(SearchTerm("fox")))
        owner.onAction(SearchAction.ApplyDraft)
        advanceUntilIdle()
        assertEquals(listOf("fox-result"), resultIds(owner))
        assertEquals(SourceRunState.FAILED, owner.status(SourceKey.AIBOORU))
        assertEquals(SourceRunState.FAILED, owner.status(SourceKey.DANBOORU))
        return owner
    }

    private fun asked(): List<Int> = listOf(a.searchCount, b.searchCount, c.searchCount)

    private fun SearchViewModel.status(source: SourceKey): SourceRunState? =
        state.value.content.statuses.firstOrNull { it.source == source }?.state
}

private class RecoveringSource(sourceKey: SourceKey, var failure: (() -> Exception)?) : FakeSourceAdapter(sourceKey) {
    val searchCount: Int get() = searches.size
    var gate: CompletableDeferred<Unit>? = null

    init {
        onSearch = { query, _ ->
            gate?.await()
            failure?.let { throw it() }
            Page(listOf(testPost(sourceKey, "${sourceKey.id}-${query.includeTags.first()}")), null)
        }
    }
}
