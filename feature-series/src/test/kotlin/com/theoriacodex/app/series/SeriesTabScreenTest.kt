package com.theoriacodex.app.series

import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.assertIsNotDisplayed
import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.theoriacodex.app.ui.components.SETTINGS_LABEL
import com.theoriacodex.data.repository.EntryProgressRestore
import com.theoriacodex.data.repository.FollowedSeries
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.model.SortChoice
import com.theoriacodex.domain.model.SortDirection
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.ExtensionAlerts
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntries
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesFilter
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesPage
import com.theoriacodex.domain.series.SeriesSource
import com.theoriacodex.domain.series.languageName
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onLast
import com.theoriacodex.domain.series.ApkIcon
import com.theoriacodex.domain.series.InstalledExtension
import com.theoriacodex.domain.series.RepoExtension
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.extensionSourceKey
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import com.theoriacodex.data.repository.SeriesShelf
import com.theoriacodex.data.repository.SeriesShelfRepository
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w411dp-h914dp-xxhdpi")
class SeriesTabScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun globalSearchHeadersShowLanguageSubtitleAndOpenTheirSourceWithTheQuery() {
        val sources = listOf(
            FakeSeriesSource("custom_mihon_1", "Paper Lantern", "en", count = 4),
            FakeSeriesSource("custom_mihon_2", "Paper Lantern", "es-419", count = 4),
        )
        val viewModel = SeriesTabViewModel(EmptySeriesRepository, { sources }) { _, _ -> NOTHING_CHECKED }
        val opened = mutableListOf<Pair<SourceKey, String>>()
        compose.setContent {
            MaterialTheme {
                SeriesTabScreen(viewModel, onOpenSeries = {}, onOpenExtensions = {}, onOpenSettings = {}, onOpenSource = { key, query -> opened += key to query })
            }
        }
        compose.waitForIdle()

        compose.onNodeWithTag(SERIES_SEARCH_INPUT_TAG).performTextInput("reincarnation")
        compose.onNodeWithTag(SERIES_SEARCH_INPUT_TAG).performImeAction()
        compose.waitForIdle()

        compose.onNodeWithText(languageName("en")).assertIsDisplayed()
        compose.onNodeWithText(languageName("es-419")).assertIsDisplayed()

        compose.onNodeWithText(languageName("en")).performClick()
        compose.waitForIdle()

        assertEquals(listOf(sources[0].key to "reincarnation"), opened)
    }

    @Test
    fun aSourceOpenedFromGlobalSearchShowsItsHandedOverResultsWithoutLoading() {
        val sources = listOf(FakeSeriesSource("custom_mihon_1", "Paper Lantern", "en", count = 40))
        val handover = SourceResultsHandover()
        val tab = SeriesTabViewModel(EmptySeriesRepository, { sources }, handover = handover) { _, _ -> NOTHING_CHECKED }
        var results: SeriesSourceResultsViewModel? by mutableStateOf(null)
        compose.setContent {
            MaterialTheme {
                val shown = results
                if (shown == null) {
                    SeriesTabScreen(tab, onOpenSeries = {}, onOpenExtensions = {}, onOpenSettings = {}, onOpenSource = { key, query ->
                        results = SeriesSourceResultsViewModel(key, null, EmptySeriesRepository, { sources }, query = query, handover = handover)
                    })
                } else {
                    SeriesSourceResultsScreen(shown, onBack = {}, onOpenSeries = {})
                }
            }
        }
        compose.runOnIdle { tab.search("reincarnation") }
        compose.waitForIdle()
        assertEquals(1, sources.single().searches)
        compose.onNodeWithText("Paper Lantern").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(LISTING_CONTROLS_TAG).assertIsDisplayed()
        compose.onNodeWithText("reincarnation 1").assertIsDisplayed()
        assertEquals(1, sources.single().searches)
    }

    @Test
    fun aSourcesListingFiltersStayClearOfTheCollapsedSearch() {
        val sources = listOf(FakeSeriesSource("custom_mihon_1", "Paper Lantern", "en", count = 40))
        val viewModel = SeriesSourceResultsViewModel(sources.single().key, null, EmptySeriesRepository, { sources })
        compose.setContent { MaterialTheme { SeriesSourceResultsScreen(viewModel, onBack = {}, onOpenSeries = {}) } }
        compose.waitForIdle()

        compose.onRoot().performTouchInput { swipeUp() }
        compose.waitForIdle()

        val strip = compose.onNodeWithTag("collapsed-search-strip").fetchSemanticsNode().boundsInRoot
        val filter = compose.onNodeWithContentDescription(FILTER).fetchSemanticsNode().boundsInRoot
        assertTrue("$filter overlaps $strip", filter.right <= strip.left)
    }

    @Test
    fun scrollingDownHidesTheViewSwitchUntilAnyScrollUpWhileSearchAndSettingsStayPinned_adr_0330() {
        val followed = (1..40).map { FollowedSeries(Series(SeriesId(SeriesKind.MANGA.extensionSourceKey(1), "/$it"), "Series $it"), unreadCount = 0) }
        val viewModel = SeriesTabViewModel(StubSeriesRepository(followed), { listOf(FakeSeriesSource("custom_mihon_1", "Ink Harbor", "en", count = 1)) }) { _, _ -> NOTHING_CHECKED }
        compose.setContent { MaterialTheme { SeriesTabScreen(viewModel, onOpenSeries = {}, onOpenExtensions = {}, onOpenSettings = {}) } }
        compose.waitForIdle()
        val following = compose.onNodeWithTag(seriesViewTag(SeriesView.FOLLOWING))
        following.assertIsDisplayed()

        compose.onRoot().performTouchInput { swipeUp() }
        compose.waitForIdle()
        following.assertIsNotDisplayed()
        compose.onNodeWithTag("collapsed-search-strip").assertIsDisplayed()
        compose.onNodeWithContentDescription(SETTINGS_LABEL).assertIsDisplayed()

        compose.onRoot().performTouchInput { swipeDown(startY = centerY, endY = centerY + 150f) }
        compose.waitForIdle()
        following.assertIsDisplayed()
    }

    @Test
    fun `the Series settings button opens Settings and badges extension alerts (ADR 0221)`() {
        val viewModel = SeriesTabViewModel(EmptySeriesRepository, { emptyList() }) { _, _ -> NOTHING_CHECKED }
        var alerts by mutableStateOf(ExtensionAlerts(missing = 2, updates = 1))
        var opened = 0
        compose.setContent {
            MaterialTheme { SeriesTabScreen(viewModel, onOpenSeries = {}, onOpenExtensions = {}, onOpenSettings = { opened++ }, extensionAlerts = alerts) }
        }
        compose.waitForIdle()

        val button = compose.onNodeWithContentDescription(SETTINGS_LABEL)
        button.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "2 series need their extension, 1 update"))
        compose.onNodeWithText("3").assertIsDisplayed()
        button.performClick()
        assertEquals(1, opened)

        alerts = ExtensionAlerts()
        compose.waitForIdle()
        button.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        compose.onNodeWithText("3").assertDoesNotExist()
    }

    @Test
    fun theFollowingSortShowsAShortNameButTalkBackHearsTheFullOne() {
        val followed = listOf(
            FollowedSeries(Series(SeriesId(SeriesKind.MANGA.extensionSourceKey(1), "/m"), "Paper Moon"), unreadCount = 0),
            FollowedSeries(Series(SeriesId(SeriesKind.ANIME.extensionSourceKey(2), "/a"), "Night Reel"), unreadCount = 0),
        )
        val viewModel = SeriesTabViewModel(StubSeriesRepository(followed), { emptyList() }) { _, _ -> NOTHING_CHECKED }
        compose.setContent { MaterialTheme { SeriesTabScreen(viewModel, onOpenSeries = {}, onOpenExtensions = {}, onOpenSettings = {}) } }
        compose.waitForIdle()
        compose.runOnIdle {
            viewModel.chooseKind(SeriesKind.ANIME)
            viewModel.chooseLibrary(LibraryOptions(SortChoice(LibrarySort.RECENTLY_READ, SortDirection.DESCENDING)))
        }
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Last watched")
            .assert(hasText("Watched"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Descending"))
    }

    @Test
    fun aListingAndItsQueryOrKindComeFromOneSnapshot() {
        val shelves = MutableSharedFlow<List<SeriesShelf>>(replay = 1)
        val sources = listOf(FakeSeriesSource("custom_mihon_1", "Ink Harbor", "en", count = 1))
        val viewModel = SeriesTabViewModel(
            EmptySeriesRepository,
            { sources },
            saved = SavedStateHandle(mapOf("view" to SeriesView.BROWSE.name)),
            shelves = object : SeriesShelfRepository by NoSeriesShelves {
                override fun observeShelves() = shelves
            },
        ) { _, _ -> NOTHING_CHECKED }
        compose.setContent { MaterialTheme { SeriesTabScreen(viewModel, onOpenSeries = {}, onOpenExtensions = {}, onOpenSettings = {}) } }
        compose.runOnIdle { viewModel.search("alpha") }
        compose.waitForIdle()

        compose.onNodeWithText("alpha").assertDoesNotExist()

        compose.runOnIdle { shelves.tryEmit(emptyList()) }
        compose.waitForIdle()

        compose.onNodeWithTag(SERIES_SEARCH_INPUT_TAG).assert(hasText("alpha"))
        compose.onNodeWithText("alpha 1").assertIsDisplayed()
    }

    @Test
    fun browsePicksItsSourceAndListingFromOneHeader() {
        val sources = listOf(FakeSeriesSource("custom_mihon_1", "Ink Harbor", "en", count = 3), FakeSeriesSource("custom_aniyomi_2", "Moon Reel", "en", count = 3))
        val viewModel = SeriesTabViewModel(EmptySeriesRepository, { sources }) { _, _ -> NOTHING_CHECKED }
        compose.setContent { MaterialTheme { SeriesTabScreen(viewModel, onOpenSeries = {}, onOpenExtensions = {}, onOpenSettings = {}) } }
        compose.waitForIdle()

        compose.onNodeWithTag(seriesViewTag(SeriesView.BROWSE)).assertIsSelected()
        compose.onNodeWithTag(BROWSED_SOURCE_TAG).assert(hasText("Ink Harbor", substring = true))
        compose.onNodeWithText("Latest").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Latest 1").assertIsDisplayed()

        compose.onNodeWithTag(BROWSED_SOURCE_TAG).performClick()
        compose.onNodeWithText("Anime").assertIsDisplayed()
        compose.onNodeWithText("Moon Reel").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(BROWSED_SOURCE_TAG).assert(hasText("Moon Reel", substring = true))

        compose.onNodeWithTag(seriesViewTag(SeriesView.FOLLOWING)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Nothing followed").assertIsDisplayed()
    }
}

internal class FakeSeriesSource(
    id: String,
    override val name: String,
    override val language: String,
    private val count: Int,
) : SeriesSource {
    override val key = SourceKey.parseOrThrow(id)
    override val supportsLatest = true

    override suspend fun popular(page: Int) = page("Popular", page)
    override suspend fun latest(page: Int) = page("Latest", page)
    var searches = 0

    override suspend fun search(text: String, page: Int, filters: List<SeriesFilter>) = page(text, page).also { searches++ }
    override suspend fun details(series: Series) = series
    override suspend fun entries(series: Series, stored: List<SeriesEntry>) = SeriesEntries(emptyList())
    override suspend fun media(entry: SeriesEntry) = EntryMedia.Pages(emptyList())

    private fun page(prefix: String, page: Int): SeriesPage = SeriesPage(
        series = (1..count).map { index ->
            Series(SeriesId(key, "/$prefix-$page-$index"), "$prefix $index")
        },
        hasNextPage = false,
    )
}

private val EmptySeriesRepository = StubSeriesRepository()

internal class StubSeriesRepository(followed: List<FollowedSeries> = emptyList()) : SeriesRepository {
    private val followed = MutableStateFlow(followed)
    override fun observeFollowed(): Flow<List<FollowedSeries>> = followed
    override fun observeSeries(id: SeriesId): Flow<StoredSeries?> = emptyFlow()
    override fun observeEntries(id: SeriesId): Flow<List<StoredSeriesEntry>> = emptyFlow()
    override suspend fun series(id: SeriesId): StoredSeries? = null
    override suspend fun entries(id: SeriesId): List<StoredSeriesEntry> = emptyList()
    override suspend fun store(series: Series, entries: List<SeriesEntry>?) = emptyList<SeriesEntry>()
    override suspend fun storeEntries(id: SeriesId, entries: List<SeriesEntry>, seriesMemo: String?) = emptyList<SeriesEntry>()
    override suspend fun setFollowed(id: SeriesId, followed: Boolean) {
        if (!followed) this.followed.update { all -> all.filterNot { it.series.id == id } }
    }
    override suspend fun setReadingMode(id: SeriesId, mode: GalleryReadingMode) = Unit
    override suspend fun setPageLayout(id: SeriesId, layout: PageLayout) = Unit
    override suspend fun setDownloadNewChapters(id: SeriesId, on: Boolean) = Unit
    override suspend fun setPreferredGroup(id: SeriesId, group: String?) = Unit
    override suspend fun setChaptersShareFirstPage(id: SeriesId) = Unit
    override suspend fun setAllRead(id: SeriesId, read: Boolean) = EntryProgressRestore()
    override suspend fun setEntriesRead(id: SeriesId, entryAddresses: List<String>, read: Boolean) = EntryProgressRestore()
    override suspend fun restoreProgress(id: SeriesId, restore: EntryProgressRestore) = Unit
    override suspend fun recordProgress(id: SeriesId, entryAddress: String, position: Long, length: Long?, pageOffset: Float?) = Unit
    override suspend fun moveSeries(from: SeriesId, to: Series, entries: List<SeriesEntry>) = false
}
