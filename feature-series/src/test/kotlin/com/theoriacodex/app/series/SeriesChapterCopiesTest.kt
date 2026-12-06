package com.theoriacodex.app.series

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.theoriacodex.data.repository.ChapterDownload
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.extensionSourceKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private val MANGA = SeriesKind.MANGA.extensionSourceKey(7)
private val ID = SeriesId(MANGA, "/title")

private fun row(address: String, order: Int, number: Float? = null, group: String? = null, read: Boolean = false) =
    StoredSeriesEntry(SeriesEntry(address, address, number, group), sourceOrder = order, firstSeenAtEpochMs = 1L, read = read)

@OptIn(ExperimentalCoroutinesApi::class)
class SeriesChapterCopiesTest {
    @After
    fun resetMainDispatcher() = Dispatchers.resetMain()

    private val interleaved = listOf(
        row("/12b", 0, number = 12f, group = "Beta"),
        row("/13", 1, number = 13f),
        row("/12a", 2, number = 12f, group = "Alpha"),
    )

    private fun TestScope.page(
        entries: List<StoredSeriesEntry>,
        preferred: String? = null,
        downloads: Map<String, ChapterDownload> = emptyMap(),
        lastOpened: String? = null,
    ): SeriesPageViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val stored = StoredSeries(Series(ID, "Title"), preferredGroup = preferred, lastOpenedEntry = lastOpened)
        val viewModel = SeriesPageViewModel(
            ID, Restored(stored, entries), loadSources = { emptyList() },
            downloadStates = flowOf(downloads), ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        backgroundScope.launch { viewModel.state.collect {} }
        advanceUntilIdle()
        return viewModel
    }

    private fun SeriesPageViewModel.shown() = state.value.visibleEntries.map { it.entry.address }

    @Test
    fun `choosing a group hides the other copies of each chapter and keeps rows that are not copies (ADR 0253)`() = runTest {
        val viewModel = page(listOf(row("/11", 4), row("/12a", 3, 12f, "Alpha"), row("/12b", 2, 12f, "Beta"), row("/13", 1)))
        assertEquals(listOf("/13", "/12b", "/12a", "/11"), viewModel.shown())

        viewModel.setPreferredGroup("Beta")
        advanceUntilIdle()
        assertEquals(listOf("/13", "/12b", "/11"), viewModel.shown())
        assertEquals(3, viewModel.state.value.positions.shown(viewModel.state.value.entries).size)
    }

    @Test
    fun `chapters keep their reading order when copies are interleaved, grouped or not (ADR 0253)`() = runTest {
        assertEquals(listOf("/13", "/12b"), page(interleaved, preferred = "Beta").shown())
        assertEquals(listOf("/13", "/12b", "/12a"), page(interleaved).shown())
    }

    @Test
    fun `with every copy listed, another group's copy of a read chapter shows read and leaves nothing to mark read (ADR 0253)`() = runTest {
        val viewModel = page(listOf(row("/12b", 0, 12f, "Beta"), row("/12a", 1, 12f, "Alpha", read = true)))

        assertEquals(listOf(true, true), viewModel.state.value.visibleEntries.map { it.read })
        assertFalse(viewModel.state.value.actions(canSwitchSource = false).anyUnfinished)
    }

    @Test
    fun `a chosen group's copy is listed even for the chapter opened last in another group (ADR 0253)`() = runTest {
        val viewModel = page(listOf(row("/11", 4), row("/12a", 3, 12f, "Alpha", read = true), row("/12b", 2, 12f, "Beta"), row("/13", 1)), preferred = "Beta", lastOpened = "/12a")

        assertEquals(listOf("/13", "/12b", "/11"), viewModel.shown())
    }

    @Test
    fun `a read copy makes the shown row read and the Unread filter always follows the chapter (ADR 0253)`() = runTest {
        val entries = listOf(row("/11", 4), row("/12a", 3, 12f, "Alpha", read = true), row("/12b", 2, 12f, "Beta"), row("/13", 1))
        val grouped = page(entries, preferred = "Beta")
        assertTrue(grouped.state.value.visibleEntries.first { it.entry.address == "/12b" }.read)

        val all = page(entries)
        all.setChapterFilter(ChapterFilter.UNREAD)
        advanceUntilIdle()
        assertEquals(listOf("/13", "/11"), all.shown())
    }

    @Test
    fun `mark previous read follows the chapter's position, not the raw source order (ADR 0253)`() = runTest {
        val viewModel = page(interleaved)
        assertFalse(viewModel.state.value.positions.hasPreviousUnread("/12b"))
        assertTrue(viewModel.state.value.positions.hasPreviousUnread("/13"))

        var fromCopy: BulkReadUndo? = null
        viewModel.markPreviousRead("/12b") { fromCopy = it }
        advanceUntilIdle()
        assertNull(fromCopy)
        assertTrue(viewModel.state.value.entries.none { it.read })

        var fromNext: BulkReadUndo? = null
        viewModel.markPreviousRead("/13") { fromNext = it }
        advanceUntilIdle()
        assertNotNull(fromNext)
        assertEquals("Marked 1 chapter as read", fromNext?.label)
        assertEquals(mapOf("/12b" to true, "/13" to false, "/12a" to true), viewModel.state.value.entries.associate { it.entry.address to it.read })
    }

    @Test
    fun markingUnreadWithAGroupChosenClearsEveryCopyOfTheChapter() = runTest {
        val viewModel = page(
            listOf(row("/12a", 1, 12f, "Alpha", read = true), row("/12b", 0, 12f, "Beta")),
            preferred = "Beta",
        )
        assertTrue(viewModel.state.value.visibleEntries.single().read)

        viewModel.setEntryRead("/12b", false)
        advanceUntilIdle()
        assertTrue(viewModel.state.value.entries.none { it.read })
    }

    @Test
    fun theContinueButtonPrefersACopyThatIsOnTheDevice() = runTest {
        val copies = listOf(row("/12b", 0, 12f, "Beta"), row("/12a", 1, 12f, "Alpha"))
        assertEquals("/12a", page(copies).state.value.continueWith?.entry?.address)
        assertEquals("/12b", page(copies, downloads = mapOf("/12b" to ChapterDownload.OnDevice)).state.value.continueWith?.entry?.address)
    }

    private val state = SeriesPageState(stored = StoredSeries(Series(ID, "Title")), entries = listOf(row("/b", 3, 1f, "Beta"), row("/a", 2, 1f, "Alpha")))

    @Test
    fun theGroupSectionNeedsTwoListedGroupsOrAStoredChoiceAndNeverAppearsForAnime() {
        val choices = state.groupChoices {}
        assertEquals(listOf("Beta", "Alpha"), choices?.groups)
        assertTrue(choices?.all == true)

        val oneGroup = state.copy(entries = listOf(row("/a", 2, 1f, "Alpha"), row("/dropped", -1, 2f, "Gone")))
        assertNull(oneGroup.groupChoices {})
        val kept = oneGroup.copy(stored = StoredSeries(Series(ID, "Title"), preferredGroup = "Gone"))
        assertEquals(listOf("Alpha"), kept.groupChoices {}?.groups)
        assertFalse(kept.groupChoices {}?.all == true)
        assertNull(kept.groupChoices {}?.selected)

        val anime = SeriesId(SeriesKind.ANIME.extensionSourceKey(1), "/show")
        assertNull(state.copy(kind = SeriesKind.ANIME, stored = StoredSeries(Series(anime, "Show"))).groupChoices {})
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w411dp-h914dp-xxhdpi")
class ChapterOptionsGroupSheetTest {
    @get:Rule val compose = createComposeRule()

    private fun show(groups: GroupChoices?) {
        compose.setContent {
            MaterialTheme {
                ChapterOptionsSheet(
                    sort = ChapterSort.SOURCE_ORDER, descending = true, filter = ChapterFilter.ALL, canDownload = false,
                    words = SeriesKind.MANGA.words, hasActiveOptions = false, onSelectSort = {}, onSelectFilter = {},
                    groups = groups, onReset = {}, onDismiss = {},
                )
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun theGroupSectionListsAllAndEachGroupAndSelectingOneReportsIt() {
        var chosen: String? = "unset"
        show(GroupChoices(listOf("Alpha", "Beta"), selected = null, all = true) { chosen = it })
        compose.onNodeWithText("Group").assertIsDisplayed()
        compose.onNodeWithText("Alpha").assertIsDisplayed()
        compose.onNodeWithText("Beta").performClick()
        assertEquals("Beta", chosen)
        compose.onAllNodesWithText("All")[1].performClick()
        assertNull(chosen)
    }

    @Test
    fun withoutGroupChoicesThereIsNoGroupSection() {
        show(null)
        compose.onNodeWithText("Group").assertDoesNotExist()
    }
}
