package com.theoriacodex.app.series

import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntries
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesFilter
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesPage
import com.theoriacodex.domain.series.SeriesSource
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SeriesTabListingOwnershipTest {
    @After
    fun resetMainDispatcher() = Dispatchers.resetMain()

    @Test
    fun answersArrivingInAnyOrderOnlyEverShowUnderTheQueryThatAskedForThem_adr_0164() = runTest {
        repeat(SEEDS) { seed ->
            Dispatchers.setMain(if (seed % 2 == 0) StandardTestDispatcher(testScheduler) else UnconfinedTestDispatcher(testScheduler))
            val random = Random(seed)
            val waiting = mutableListOf<CompletableDeferred<Boolean>>()
            val instances = mutableMapOf<String, Int>()
            fun installed(id: String) = Slow(id, instances.merge(id, 1, Int::plus)!!, waiting)
            var on = listOf(installed(FIRST), installed(SECOND))
            val changed = MutableStateFlow(0)
            val handover = SourceResultsHandover()
            val viewModel = SeriesTabViewModel(NothingStored, { on }, changed, handover = handover) { _, _ -> NOTHING_CHECKED }
            advanceUntilIdle()
            val trail = mutableListOf<String>()
            val emitted = mutableListOf<SeriesTabState>()
            val collecting = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect(emitted::add) }
            var searched = ""
            fun assertEveryEmission() {
                emitted.forEach { assertOwnAnswers("seed $seed: $trail", it) }
                emitted.clear()
            }
            fun key() = SourceKey.parseOrThrow(listOf(FIRST, SECOND).random(random))
            fun answerOne() {
                if (waiting.isNotEmpty()) waiting.removeAt(random.nextInt(waiting.size)).complete(random.nextInt(5) > 0)
            }
            val moves: List<Pair<String, () -> Unit>> = listOf(
                "search" to {
                    searched = listOf("one", "two", "").random(random)
                    viewModel.search(searched)
                },
                "clear" to {
                    searched = ""
                    viewModel.clearSearch()
                },
                "retry search" to { viewModel.retrySearch(key()) },
                "search more" to { viewModel.searchMore(key()) },
                "browse" to { viewModel.browse(key()) },
                "choose" to { viewModel.choose(listOf(BrowseKind.Popular, BrowseKind.Latest).random(random)) },
                "browse more" to { viewModel.browseMore() },
                "retry browse" to { viewModel.retryBrowse() },
                "open source" to {
                    viewModel.openSource(key()) { opened, query ->
                        handover.take(opened, query)?.let { handed ->
                            val shown = viewModel.state.value.copy(browse = null, searchQuery = query, search = listOf(SeriesSourceListing(opened, "", handed)))
                            assertOwnAnswers("seed $seed: $trail, handed over", shown)
                        }
                    }
                },
                "toggle a source" to {
                    val id = listOf(FIRST, SECOND).random(random)
                    on = if (on.any { it.key.id == id }) on.filter { it.key.id != id } else on + installed(id)
                    changed.value++
                },
                "reload a source" to {
                    val id = listOf(FIRST, SECOND).random(random)
                    on = on.map { if (it.key.id == id) installed(id) else it }
                    changed.value++
                },
            )

            repeat(STEPS) {
                if (random.nextInt(3) == 0) {
                    trail += "answer"
                    answerOne()
                } else {
                    val (name, move) = moves.random(random)
                    trail += name
                    move()
                }
                if (random.nextBoolean()) advanceUntilIdle()
                assertEveryEmission()
            }
            advanceUntilIdle()
            while (waiting.isNotEmpty()) {
                answerOne()
                advanceUntilIdle()
            }

            assertEveryEmission()
            collecting.cancel()
            val state = viewModel.state.value
            assertEquals("seed $seed: $trail", searched, state.searchQuery)
            assertEquals("seed $seed: $trail", on, state.sources)
            val stuck = state.listings().filter { (listing, _) ->
                listing.listing == SeriesListing.Loading || (listing.listing as? SeriesListing.Loaded)?.loadingMore == true
            }
            assertEquals("seed $seed: $trail", emptyList<Pair<SeriesSourceListing, BrowseKind>>(), stuck)
        }
    }

    private fun SeriesTabState.listings(): List<Pair<SeriesSourceListing, BrowseKind>> = buildList {
        browse?.let { add(it to browseKind) }
        search?.forEach { add(it to BrowseKind.Filtered(searchQuery, emptyList(), changed = 0)) }
    }

    private fun assertOwnAnswers(where: String, state: SeriesTabState) {
        state.listings().forEach { (listing, kind) ->
            val loaded = listing.listing as? SeriesListing.Loaded ?: return@forEach
            val source = state.sources.orEmpty().firstOrNull { it.key == listing.key } as Slow?
            checkNotNull(source) { "$where: ${listing.key.id} is shown but off" }
            val asked = when (kind) {
                BrowseKind.Popular -> "popular"
                BrowseKind.Latest -> "latest"
                is BrowseKind.Filtered -> words(kind.text, kind.filters)
            }
            assertEquals(where, List(loaded.series.size) { "${source.instance}:$asked" }, loaded.series.map { it.title })
        }
    }

    private class Slow(
        id: String,
        val instance: Int,
        private val waiting: MutableList<CompletableDeferred<Boolean>>,
    ) : SeriesSource {
        override val key = SourceKey.parseOrThrow(id)
        override val name = "Slow"
        override val language = "en"
        override val supportsLatest = true

        private suspend fun answered(): Boolean =
            withContext(NonCancellable) { CompletableDeferred<Boolean>().also(waiting::add).await() }

        private suspend fun listed(asked: String, page: Int): SeriesPage {
            check(answered()) { "Refused" }
            return SeriesPage(listOf(Series(SeriesId(key, "/$instance/$asked/$page"), "$instance:$asked")), hasNextPage = page < 3)
        }

        override suspend fun popular(page: Int) = listed("popular", page)
        override suspend fun latest(page: Int) = listed("latest", page)
        override suspend fun search(text: String, page: Int, filters: List<SeriesFilter>) = listed(words(text, filters), page)
        override suspend fun filters(): List<SeriesFilter> {
            check(answered()) { "Refused" }
            return listOf(SeriesFilter.Check("Fantasy", checked = false))
        }

        override suspend fun details(series: Series) = series
        override suspend fun entries(series: Series, stored: List<SeriesEntry>) = SeriesEntries(emptyList())
        override suspend fun media(entry: SeriesEntry) = EntryMedia.Pages(emptyList())
    }
}

private fun words(text: String, filters: List<SeriesFilter>) =
    text + filters.filterIsInstance<SeriesFilter.Check>().filter { it.checked }.joinToString { "+${it.name}" }

private const val FIRST = "custom_mihon_7"
private const val SECOND = "custom_mihon_8"
private const val SEEDS = 300
private const val STEPS = 40
