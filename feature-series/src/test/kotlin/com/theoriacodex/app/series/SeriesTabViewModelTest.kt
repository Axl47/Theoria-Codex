package com.theoriacodex.app.series

import com.theoriacodex.data.repository.FollowedSeries
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.series.Inclusion
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesFilter
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.SeriesSource
import com.theoriacodex.domain.series.languageName
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import androidx.lifecycle.SavedStateHandle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SeriesTabViewModelTest {
    @After
    fun resetMainDispatcher() = Dispatchers.resetMain()

    @Test
    fun aSearchSentWhileExtensionsLoadRunsOnceTheyHave() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val sources = CompletableDeferred<List<SeriesSource>>()
        val viewModel = SeriesTabViewModel(NothingStored, { sources.await() }) { _, _ -> NOTHING_CHECKED }

        viewModel.search("one punch")
        advanceUntilIdle()
        assertEquals(emptyList<SeriesSourceListing>(), viewModel.state.value.search)

        sources.complete(listOf(Answering()))
        advanceUntilIdle()
        val listing = viewModel.state.value.search?.single()?.listing as SeriesListing.Loaded
        assertEquals(listOf("one punch"), listing.series.map { it.title })
    }

    @Test
    fun searchGroupsOfSourcesSharingANameNameTheirLanguage() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = SeriesTabViewModel(NothingStored, { listOf(Answering(), Answering("custom_mihon_8", language = "fr")) }) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()

        viewModel.search("one punch")
        advanceUntilIdle()

        assertEquals(listOf("Fake · ${languageName("en")}", "Fake · ${languageName("fr")}"), viewModel.state.value.search.orEmpty().map { it.name })
    }

    @Test
    fun aSearchOnScreenRunsInASourceTurnedOnMeanwhile() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        var offered = listOf<SeriesSource>(Answering())
        val changed = MutableStateFlow(0)
        val viewModel = SeriesTabViewModel(NothingStored, { offered }, changed) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        viewModel.search("one punch")
        advanceUntilIdle()

        offered = offered + Answering("custom_mihon_8")
        changed.value = 1
        advanceUntilIdle()

        val found = viewModel.state.value.search.orEmpty().map { (it.listing as SeriesListing.Loaded).series.single().id.source.id }
        assertEquals(listOf("custom_mihon_7", "custom_mihon_8"), found)
    }

    @Test
    fun theSearchAndBrowsedSourceShowAgainAfterProcessDeath() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val offered = listOf<SeriesSource>(Answering(), Answering("custom_mihon_8"))
        val saved = SavedStateHandle()
        val before = SeriesTabViewModel(NothingStored, { offered }, saved = saved) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        before.browse(offered[1].key)
        before.search("one punch")
        advanceUntilIdle()

        val after = SeriesTabViewModel(NothingStored, { offered }, saved = SavedStateHandle(saved.keys().associateWith { saved.get<String>(it) })) { _, _ -> NOTHING_CHECKED }
        assertEquals(emptyList<SeriesSourceListing>(), after.state.value.search)
        advanceUntilIdle()

        val found = after.state.value.search.orEmpty().map { (it.listing as SeriesListing.Loaded).series.single().title }
        assertEquals(listOf("one punch", "one punch"), found)
        after.clearSearch()
        advanceUntilIdle()
        assertEquals(offered[1].key, after.state.value.browse?.key)
    }

    @Test
    fun moreAddsASourcesNextPageOfResults() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val source = Answering(pages = 2)
        val viewModel = SeriesTabViewModel(NothingStored, { listOf(source) }) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        viewModel.search("one punch")
        advanceUntilIdle()

        viewModel.searchMore(source.key)
        advanceUntilIdle()

        val listing = viewModel.state.value.search?.single()?.listing as SeriesListing.Loaded
        assertEquals(listOf("/found", "/found2"), listing.series.map { it.id.address })
        assertEquals(null, listing.nextPage)
    }

    @Test
    fun theSameSearchSubmittedAgainDropsAPageStillLoadingForTheFirst() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val source = Answering(pages = 2)
        val viewModel = SeriesTabViewModel(NothingStored, { listOf(source) }) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        viewModel.search("one punch")
        advanceUntilIdle()
        val more = CompletableDeferred<Unit>()
        source.laterPagesWait = more
        viewModel.searchMore(source.key)
        advanceUntilIdle()

        viewModel.search("one punch")
        advanceUntilIdle()
        more.complete(Unit)
        advanceUntilIdle()

        val listing = viewModel.state.value.search?.single()?.listing as SeriesListing.Loaded
        assertEquals(listOf("/found"), listing.series.map { it.id.address })
        assertEquals(2, listing.nextPage)
    }

    @Test
    fun aFailedSourceSaysSoAndRetriesTheSameSearch() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val source = Answering().apply { failure = SourceAdapterException(SourceFailureReason.NETWORK) }
        val viewModel = SeriesTabViewModel(NothingStored, { listOf(source) }) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        viewModel.search("one punch")
        advanceUntilIdle()
        assertTrue(viewModel.state.value.search?.single()?.listing is SeriesListing.Failed)

        source.failure = null
        viewModel.retrySearch(source.key)
        advanceUntilIdle()

        assertTrue(viewModel.state.value.search?.single()?.listing is SeriesListing.Loaded)
    }

    @Test
    fun theFilteredListingPagesLikePopularAndCountsWhatChanged() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val source = Answering(pages = 2)
        val defaults = listOf(SeriesFilter.Check("Completed", false), SeriesFilter.Check("Colored", false))
        source.offered = { defaults }
        val viewModel = SeriesTabViewModel(NothingStored, { listOf(source) }) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        viewModel.openFilters()
        advanceUntilIdle()
        assertEquals(defaults, viewModel.state.value.filterSheet?.draft)

        val chosen = listOf(SeriesFilter.Check("Completed", true), SeriesFilter.Check("Colored", false))
        viewModel.editFilters { it.copy(text = " one punch ", draft = chosen) }
        viewModel.searchSource()
        advanceUntilIdle()
        viewModel.browseMore()
        advanceUntilIdle()

        assertEquals(null, viewModel.state.value.filterSheet)
        assertEquals(BrowseKind.Filtered("one punch", chosen, changed = 1), viewModel.state.value.browseKind)
        assertEquals(listOf("one punch", "one punch"), browsed(viewModel))
        assertEquals(listOf(chosen, chosen), source.searchedWith)

        viewModel.openFilters()
        advanceUntilIdle()
        assertEquals(FilterSheetState("one punch", defaults, chosen), viewModel.state.value.filterSheet)

        viewModel.closeFilters()
        viewModel.choose(BrowseKind.Latest)
        advanceUntilIdle()
        assertEquals(listOf("latest"), browsed(viewModel))
    }

    @Test
    fun searchSentBeforeTheFiltersLoadKeepsTheFiltersOnScreen() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val defaults = listOf(SeriesFilter.Check("Completed", false))
        val chosen = listOf(SeriesFilter.Check("Completed", true))
        val slow = CompletableDeferred<List<SeriesFilter>>()
        val answers = ArrayDeque(listOf(CompletableDeferred(defaults), slow))
        val source = Answering().apply { offered = { answers.removeFirst().await() } }
        val viewModel = SeriesTabViewModel(NothingStored, { listOf(source) }) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        viewModel.openFilters()
        advanceUntilIdle()
        viewModel.editFilters { it.copy(text = "one", draft = chosen) }
        viewModel.searchSource()
        advanceUntilIdle()

        viewModel.openFilters()
        advanceUntilIdle()
        viewModel.editFilters { it.copy(text = "two") }
        viewModel.searchSource()
        advanceUntilIdle()

        assertEquals(BrowseKind.Filtered("two", chosen, changed = 1), viewModel.state.value.browseKind)
        assertEquals(chosen, source.searchedWith.last())
    }

    @Test
    fun filtersLoadedForASheetClosedMeanwhileNeverReachTheOneOpenNow() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val slow = CompletableDeferred<List<SeriesFilter>>()
        val answers = ArrayDeque(listOf(slow, CompletableDeferred(listOf(SeriesFilter.Check("Completed", false)))))
        val source = Answering().apply { offered = { answers.removeFirst().await() } }
        val viewModel = SeriesTabViewModel(NothingStored, { listOf(source) }) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        viewModel.openFilters()
        advanceUntilIdle()
        viewModel.closeFilters()
        viewModel.openFilters()
        advanceUntilIdle()
        val edited = listOf(SeriesFilter.Check("Completed", true))
        viewModel.editFilters { it.copy(draft = edited) }

        slow.complete(listOf(SeriesFilter.Header("Stale")))
        advanceUntilIdle()

        assertEquals(edited, viewModel.state.value.filterSheet?.draft)
    }

    @Test
    fun aPageAskedForUnderAnEarlierListingIsDropped() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val source = Answering(pages = 2)
        val viewModel = SeriesTabViewModel(NothingStored, { listOf(source) }) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        val more = CompletableDeferred<Unit>()
        source.laterPagesWait = more
        viewModel.browseMore()
        advanceUntilIdle()

        viewModel.choose(BrowseKind.Latest)
        advanceUntilIdle()
        more.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("latest"), browsed(viewModel))
    }

    @Test
    fun aFailedBrowsedListingIsRetriedAsTheSameKindAndPage() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val source = Answering(pages = 2)
        val viewModel = SeriesTabViewModel(NothingStored, { listOf(source) }) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        source.failure = SourceAdapterException(SourceFailureReason.NETWORK)
        viewModel.choose(BrowseKind.Latest)
        advanceUntilIdle()
        assertTrue(viewModel.state.value.browse?.listing is SeriesListing.Failed)

        source.failure = null
        viewModel.retryBrowse()
        advanceUntilIdle()
        assertEquals(listOf("latest"), browsed(viewModel))

        source.failure = SourceAdapterException(SourceFailureReason.NETWORK)
        viewModel.browseMore()
        advanceUntilIdle()
        assertEquals(true, (viewModel.state.value.browse?.listing as SeriesListing.Loaded).moreFailed)

        source.failure = null
        viewModel.browseMore()
        advanceUntilIdle()
        val listing = viewModel.state.value.browse?.listing as SeriesListing.Loaded
        assertEquals(listOf("latest", "latest"), browsed(viewModel))
        assertEquals(false, listing.moreFailed)
    }

    @Test
    fun switchingSourceOrLeavingTheTabDropsTheFilters() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val offered = listOf(Answering(), Answering("custom_mihon_8"))
        val viewModel = SeriesTabViewModel(NothingStored, { offered }) { _, _ -> NOTHING_CHECKED }
        val shown = MutableStateFlow(true)
        viewModel.followShown(shown)
        advanceUntilIdle()
        searchFor(viewModel, "one punch")

        viewModel.openFilters()
        shown.value = false
        advanceUntilIdle()
        assertEquals(null, viewModel.state.value.filterSheet)
        assertEquals(BrowseKind.Popular, viewModel.state.value.browseKind)
        assertEquals(listOf("popular"), browsed(viewModel))

        searchFor(viewModel, "one punch")
        viewModel.openFilters()
        viewModel.browse(offered[1].key)
        advanceUntilIdle()
        assertEquals(null, viewModel.state.value.filterSheet)
        assertEquals(BrowseKind.Popular, viewModel.state.value.browseKind)
        assertEquals(listOf("popular"), browsed(viewModel))
    }

    @Test
    fun aBrowsedSourceReplacedByAnUpdateIsBrowsedAfresh() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        var offered = listOf(Answering())
        val changed = MutableStateFlow(0)
        val viewModel = SeriesTabViewModel(NothingStored, { offered }, changed) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        viewModel.choose(BrowseKind.Latest)
        advanceUntilIdle()

        offered = listOf(Answering())
        changed.value = 1
        advanceUntilIdle()

        assertEquals(BrowseKind.Popular, viewModel.state.value.browseKind)
        assertEquals(listOf("popular"), browsed(viewModel))
    }

    @Test
    fun filtersThatFailToLoadOfferNone() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val source = Answering().apply { offered = { error("no filters") } }
        val viewModel = SeriesTabViewModel(NothingStored, { listOf(source) }) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()

        viewModel.openFilters()
        advanceUntilIdle()

        assertEquals(emptyList<SeriesFilter>(), viewModel.state.value.filterSheet?.draft)
    }

    @Test
    fun theKindFilterShowsOnlyWithBothKindsAndNarrowsFollowingAndSearchButNotBrowse() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val manga = Answering("custom_mihon_7")
        val anime = Answering("custom_aniyomi_7")
        val followed = MutableStateFlow(listOf(FollowedSeries(Series(SeriesId(manga.key, "/m"), "M"), unreadCount = 0)))
        var offered = listOf<SeriesSource>(manga)
        val changed = MutableStateFlow(0)
        val viewModel = SeriesTabViewModel(Following(followed), { offered }, changed) { _, _ -> NOTHING_CHECKED }
        val collecting = launch { viewModel.content.collect {} }
        advanceUntilIdle()
        assertFalse(viewModel.content.value.offersFilter)

        followed.value += FollowedSeries(Series(SeriesId(anime.key, "/a"), "A"), unreadCount = 0)
        offered = listOf(manga, anime)
        changed.value = 1
        viewModel.search("one punch")
        advanceUntilIdle()
        assertTrue("Both kinds show together, marked apart", viewModel.content.value.offersFilter && viewModel.content.value.marked)

        viewModel.chooseKind(SeriesKind.ANIME)
        advanceUntilIdle()
        val content = viewModel.content.value
        assertFalse(content.marked)
        assertEquals(listOf(anime.key), content.following?.map { it.series.id.source })
        assertEquals("Browse groups every source by kind instead", listOf(manga.key, anime.key), content.sources?.map { it.key })
        assertEquals(listOf(anime.key), content.search?.map { it.key })
        assertEquals(EntryWords.EPISODES, content.words)
        viewModel.clearSearch()
        viewModel.chooseView(SeriesView.BROWSE)
        advanceUntilIdle()
        assertEquals(manga.key, viewModel.content.value.browse?.key)
        collecting.cancel()
    }

    @Test
    fun openingOnFollowingBrowsesNoSourceUntilBrowseShows() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val manga = Answering("custom_mihon_7")
        val followed = MutableStateFlow(listOf(FollowedSeries(Series(SeriesId(manga.key, "/m"), "M"), unreadCount = 0)))
        val viewModel = SeriesTabViewModel(Following(followed), { listOf(manga) }) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        assertEquals(SeriesView.FOLLOWING to null, viewModel.state.value.view to viewModel.state.value.browse)

        viewModel.chooseView(SeriesView.BROWSE)
        advanceUntilIdle()
        assertEquals(manga.key, viewModel.state.value.browse?.key)
        assertTrue(viewModel.state.value.browse?.listing is SeriesListing.Loaded)
    }

    @Test
    fun theTabOpensOnFollowingOnlyWithSomethingFollowedAndKeepsTheViewAfterwards() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val manga = Answering("custom_mihon_7")
        val followed = MutableStateFlow(emptyList<FollowedSeries>())
        val viewModel = SeriesTabViewModel(Following(followed), { listOf(manga) }) { _, _ -> NOTHING_CHECKED }
        val collecting = launch { viewModel.content.collect {} }
        advanceUntilIdle()
        assertEquals(SeriesView.BROWSE, viewModel.content.value.view)

        followed.value = listOf(FollowedSeries(Series(SeriesId(manga.key, "/m"), "M"), unreadCount = 0))
        advanceUntilIdle()
        assertEquals(SeriesView.BROWSE, viewModel.content.value.view)

        val reopened = SeriesTabViewModel(Following(followed), { listOf(manga) }) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        assertEquals(SeriesView.FOLLOWING, reopened.state.value.view)

        val restored = SeriesTabViewModel(Following(followed), { listOf(manga) }, saved = SavedStateHandle(mapOf("view" to "BROWSE", "search" to "moon"))) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        assertEquals(SeriesView.BROWSE to "moon", restored.state.value.view to restored.state.value.searchQuery)
        collecting.cancel()
    }

    @Test
    fun aTitleSearchThatFindsNothingFollowedGoesOnToEverySource() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = SeriesTabViewModel(NothingStored, { emptyList() }) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        viewModel.chooseView(SeriesView.FOLLOWING)
        viewModel.chooseKind(SeriesKind.MANGA)
        viewModel.filterFollowing("blue")

        viewModel.searchAllSources()
        runCurrent()
        val state = viewModel.state.value
        assertEquals(Triple(SeriesView.BROWSE, "", "blue"), Triple(state.view, state.followingQuery, state.searchQuery))
        assertEquals("Results of both kinds show", null, state.kind)
    }

    @Test
    fun theFollowedSeriesWaitForTheSavedSortAndFilter() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val manga = Answering("custom_mihon_7")
        val saved = CompletableDeferred<LibraryOptions>()
        val slow = object : SeriesLibraryPreferences {
            override suspend fun read() = saved.await()
            override fun write(options: LibraryOptions) = Unit
        }
        val followed = MutableStateFlow(listOf(FollowedSeries(Series(SeriesId(manga.key, "/m"), "M"), unreadCount = 0)))
        val viewModel = SeriesTabViewModel(Following(followed), { listOf(manga) }, library = slow) { _, _ -> NOTHING_CHECKED }
        val collecting = launch { viewModel.content.collect {} }
        advanceUntilIdle()
        assertEquals(null, viewModel.content.value.following)
        viewModel.chooseView(SeriesView.FOLLOWING)
        advanceUntilIdle()
        assertEquals(null, viewModel.content.value.following)

        saved.complete(LibraryOptions(sort = LibrarySort.TITLE.choice()))
        advanceUntilIdle()
        assertEquals(listOf("M"), viewModel.content.value.following?.map { it.series.title })
        assertEquals(LibrarySort.TITLE, viewModel.content.value.library.sort.key)
        collecting.cancel()
    }

    @Test
    fun followingOptionsAreRememberedAndShowAllClearsEveryFilter() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val kept = object : SeriesLibraryPreferences {
            var options = LibraryOptions(sort = LibrarySort.TITLE.choice())
            override suspend fun read() = options
            override fun write(options: LibraryOptions) { this.options = options }
        }
        val viewModel = SeriesTabViewModel(NothingStored, { emptyList() }, library = kept) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        assertEquals(LibrarySort.TITLE, viewModel.state.value.library.sort.key)

        viewModel.chooseLibrary(LibraryOptions(LibrarySort.TITLE.choice(), LibraryShow.NOT_STARTED))
        viewModel.chooseKind(SeriesKind.ANIME)
        viewModel.filterFollowing("saga")
        assertEquals(LibraryShow.NOT_STARTED, kept.options.show)

        runCurrent()
        assertEquals(SeriesKind.ANIME, viewModel.state.value.kind)

        viewModel.showAllFollowing()
        runCurrent()
        val state = viewModel.state.value
        assertEquals(LibraryOptions(LibrarySort.TITLE.choice(), LibraryShow.ALL), kept.options)
        assertEquals(Triple(null, "", LibraryShow.ALL), Triple(state.kind, state.followingQuery, state.library.show))
    }

    @Test
    fun openingDedicatedSearchFromGlobalSearchReusesLoadedResultsAndPreservesGlobalSearch() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val first = Answering("custom_mihon_7", pages = 2, language = "en")
        val second = Answering("custom_mihon_8", pages = 1, language = "es-419")
        val viewModel = SeriesTabViewModel(NothingStored, { listOf(first, second) }) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()

        viewModel.search("reincarnation")
        advanceUntilIdle()
        assertEquals(1, first.searchedWith.size)

        viewModel.openDedicatedSearch(first.key)
        advanceUntilIdle()

        val dedicated = viewModel.state.value.dedicated!!
        assertEquals(first.key, dedicated.source.key)
        assertEquals("Fake", dedicated.source.sourceName)
        assertEquals("en", dedicated.source.language)
        assertEquals(BrowseKind.Filtered("reincarnation", emptyList(), changed = 0), dedicated.kind)
        assertEquals(1, first.searchedWith.size)
        assertEquals(listOf("/found"), (dedicated.source.listing as SeriesListing.Loaded).series.map { it.id.address })

        viewModel.dedicatedMore()
        advanceUntilIdle()
        val paged = viewModel.state.value.dedicated!!.source.listing as SeriesListing.Loaded
        assertEquals(listOf("/found", "/found2"), paged.series.map { it.id.address })

        viewModel.closeDedicatedSearch()
        runCurrent()
        assertEquals(null, viewModel.state.value.dedicated)
        assertEquals(2, viewModel.state.value.search?.size)
    }

    @Test
    fun dedicatedSearchSupportsQueryEditingSwitchingKindsAndFiltersWithoutAlteringBrowse() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val defaults = listOf(SeriesFilter.Check("Completed", false))
        val chosen = listOf(SeriesFilter.Check("Completed", true))
        val source = Answering().apply { offered = { defaults } }
        val viewModel = SeriesTabViewModel(NothingStored, { listOf(source) }) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        viewModel.search("reincarnation")
        advanceUntilIdle()

        viewModel.openDedicatedSearch(source.key)
        advanceUntilIdle()

        viewModel.openFilters()
        advanceUntilIdle()
        viewModel.editFilters { it.copy(text = "solo", draft = chosen) }
        viewModel.searchSource()
        advanceUntilIdle()

        assertEquals(BrowseKind.Filtered("solo", chosen, changed = 1), viewModel.state.value.dedicated?.kind)
        assertEquals(BrowseKind.Popular, viewModel.state.value.browseKind)

        viewModel.searchDedicated("tower")
        advanceUntilIdle()
        assertEquals(BrowseKind.Filtered("tower", chosen, changed = 1), viewModel.state.value.dedicated?.kind)

        viewModel.chooseDedicated(BrowseKind.Latest)
        advanceUntilIdle()
        assertEquals(BrowseKind.Latest, viewModel.state.value.dedicated?.kind)
        assertEquals(listOf("latest"), (viewModel.state.value.dedicated?.source?.listing as SeriesListing.Loaded).series.map { it.title })

        viewModel.searchDedicated("")
        advanceUntilIdle()
        assertEquals(BrowseKind.Popular, viewModel.state.value.dedicated?.kind)
    }

    @Test
    fun dedicatedSearchClosesWhenItsSourceIsTurnedOff() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        var offered = listOf(Answering("custom_mihon_7"), Answering("custom_mihon_8"))
        val changed = MutableStateFlow(0)
        val viewModel = SeriesTabViewModel(NothingStored, { offered }, changed) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()
        viewModel.search("reincarnation")
        advanceUntilIdle()
        viewModel.openDedicatedSearch(offered[1].key)
        advanceUntilIdle()
        assertEquals(offered[1].key, viewModel.state.value.dedicated?.source?.key)

        offered = listOf(offered[0])
        changed.value = 1
        advanceUntilIdle()
        assertEquals(null, viewModel.state.value.dedicated)
    }

    @Test
    fun openGenreSearchAppliesMatchingGenreFilterOrFallsBackToSourceTextSearch() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val source = Answering("custom_mihon_1").apply {
            offered = {
                listOf(
                    SeriesFilter.Group(
                        "Genres",
                        listOf(
                            SeriesFilter.TriState("Fantasy", Inclusion.IGNORE),
                            SeriesFilter.Check("Action", checked = false),
                        ),
                    ),
                )
            }
        }
        val viewModel = SeriesTabViewModel(NothingStored, { listOf(source) }) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()

        viewModel.openGenreSearch(source.key, "fantasy")
        advanceUntilIdle()

        val filtered = viewModel.state.value.dedicated?.kind as BrowseKind.Filtered
        assertEquals("", filtered.text)
        assertEquals(1, filtered.changed)
        val group = filtered.filters.single() as SeriesFilter.Group
        assertEquals(Inclusion.INCLUDE, (group.filters.first() as SeriesFilter.TriState).state)

        viewModel.openGenreSearch(source.key, "Mecha")
        advanceUntilIdle()
        val fallback = viewModel.state.value.dedicated?.kind as BrowseKind.Filtered
        assertEquals("Mecha", fallback.text)
        assertEquals(0, fallback.changed)
    }

    private fun TestScope.searchFor(viewModel: SeriesTabViewModel, text: String) {
        viewModel.openFilters()
        advanceUntilIdle()
        viewModel.editFilters { it.copy(text = text) }
        viewModel.searchSource()
        advanceUntilIdle()
    }

}
