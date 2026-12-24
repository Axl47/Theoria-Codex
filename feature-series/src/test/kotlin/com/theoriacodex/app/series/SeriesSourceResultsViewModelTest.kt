package com.theoriacodex.app.series

import com.theoriacodex.domain.series.Inclusion
import com.theoriacodex.domain.series.SeriesFilter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SeriesSourceResultsViewModelTest {
    @After
    fun resetMainDispatcher() = Dispatchers.resetMain()

    private val genres: List<SeriesFilter> = listOf(
        SeriesFilter.Group("Genres", listOf(SeriesFilter.TriState("Fantasy", Inclusion.IGNORE), SeriesFilter.Check("Action", checked = false))),
    )

    private fun TestScope.open(genre: String, source: Answering, on: () -> List<Answering> = { listOf(source) }, changed: MutableStateFlow<Int> = MutableStateFlow(0)) =
        SeriesSourceResultsViewModel(source.key, genre, NothingStored, { on() }, changed).also { advanceUntilIdle() }

    private fun SeriesSourceResultsViewModel.kind() = state.value.results?.kind

    private fun SeriesSourceResultsViewModel.titles() = (state.value.results?.source?.listing as SeriesListing.Loaded).series.map { it.title }

    @Test
    fun aGenreTheSourceFiltersByIsAppliedAndAnyOtherIsSearchedAsText() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val source = Answering().apply { offered = { genres } }

        val matched = open("fantasy", source).kind() as BrowseKind.Filtered
        val searched = open("Mecha", source).kind() as BrowseKind.Filtered

        assertEquals("" to 1, matched.text to matched.changed)
        val group = matched.filters.single() as SeriesFilter.Group
        assertEquals(Inclusion.INCLUDE, (group.filters.first() as SeriesFilter.TriState).state)
        assertEquals("Mecha" to 0, searched.text to searched.changed)
    }

    @Test
    fun aSearchMadeWhileTheGenreIsStillBeingMatchedIsNotReplacedByIt() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val source = Answering()
        val filters = CompletableDeferred<List<SeriesFilter>>()
        source.offered = { filters.await() }
        val viewModel = open("Fantasy", source)

        viewModel.search("four")
        filters.complete(emptyList())
        advanceUntilIdle()

        assertEquals(BrowseKind.Filtered("four", emptyList(), changed = 0), viewModel.kind())
        assertEquals(listOf("four"), viewModel.titles())
    }

    @Test
    fun anExtensionReloadedWhileTheGenreIsStillBeingMatchedMatchesItAgain() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val slow = Answering().apply { offered = { CompletableDeferred<List<SeriesFilter>>().await() } }
        val reloaded = Answering().apply { offered = { genres } }
        var on = listOf(slow)
        val changed = MutableStateFlow(0)
        val viewModel = open("Action", slow, { on }, changed)

        on = listOf(reloaded)
        changed.value = 1
        advanceUntilIdle()

        assertEquals(1, (viewModel.kind() as BrowseKind.Filtered).changed)
        assertEquals(emptyList<String>(), slow.asked)
    }

    @Test
    fun anExtensionReplacedBeforeTheReaderChoseMatchesTheGenreAgainstItsOwnFilters() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val source = Answering().apply { offered = { genres } }
        val updated = Answering().apply { offered = { listOf(SeriesFilter.Group("Tags", listOf(SeriesFilter.Check("Action", checked = false)))) } }
        var on = listOf(source)
        val changed = MutableStateFlow(0)
        val viewModel = open("Action", source, { on }, changed)

        on = listOf(updated)
        changed.value = 1
        advanceUntilIdle()

        val group = (viewModel.kind() as BrowseKind.Filtered).filters.single() as SeriesFilter.Group
        assertEquals("Tags", group.name)
        assertTrue((group.filters.single() as SeriesFilter.Check).checked)
    }

    @Test
    fun anExtensionReloadedKeepsWhatTheReaderChose() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val source = Answering().apply { offered = { genres } }
        val reloaded = Answering().apply { offered = { genres } }
        var on = listOf(source)
        val changed = MutableStateFlow(0)
        val viewModel = open("Action", source, { on }, changed)
        viewModel.choose(BrowseKind.Popular)
        advanceUntilIdle()

        on = listOf(reloaded)
        changed.value = 1
        advanceUntilIdle()

        assertEquals(BrowseKind.Popular, viewModel.kind())
        assertTrue(reloaded.asked.isNotEmpty())
    }

    @Test
    fun anExtensionTurnedOffEndsTheResultsAndAsksItNothingMore() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val filters = CompletableDeferred<List<SeriesFilter>>()
        val source = Answering().apply { offered = { filters.await() } }
        var on = listOf(source)
        val changed = MutableStateFlow(0)
        val viewModel = open("Fantasy", source, { on }, changed)

        on = emptyList()
        changed.value = 1
        advanceUntilIdle()
        filters.complete(emptyList())
        advanceUntilIdle()

        assertTrue(viewModel.state.value.sourceGone)
        assertNull(viewModel.state.value.results)
        assertEquals(emptyList<String>(), source.asked)
    }

    @Test
    fun theFilterSheetSearchesTheSameSourceWithItsText() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val source = Answering().apply { offered = { genres } }
        val viewModel = open("Action", source)

        viewModel.openFilters()
        advanceUntilIdle()
        viewModel.editFilters { it.copy(text = "saga") }
        viewModel.applyFilters()
        advanceUntilIdle()

        assertNull(viewModel.state.value.filterSheet)
        assertEquals("saga", (viewModel.kind() as BrowseKind.Filtered).text)
        assertEquals(listOf("saga"), viewModel.titles())
    }
}
