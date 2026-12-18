package com.theoriacodex.app.series

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.data.repository.FollowedSeries
import com.theoriacodex.data.repository.RemovedShelf
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.extensionSourceKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private val SOURCE = SeriesKind.MANGA.extensionSourceKey(1)

private fun followed(title: String) = FollowedSeries(Series(SeriesId(SOURCE, "/$title"), title), unreadCount = 1)

@OptIn(ExperimentalCoroutinesApi::class)
class SeriesShelfFilterTest {
    @After
    fun resetMainDispatcher() = Dispatchers.resetMain()

    private val library = listOf(followed("Alpha"), followed("Beta"), followed("Gamma"))
    private val shelves = FakeShelves("Weekly", "Later")
    private val members = mapOf(library[0].series.id to setOf(shelves.id("Weekly")), library[1].series.id to setOf(shelves.id("Later")))

    private fun shown(shelf: Long?) = SeriesTabState(library = LibraryOptions(shelf = shelf), libraryLoaded = true)
        .content(library, emptyMap(), shelves.shelves.value, members)

    @Test
    fun `a selected shelf shows only its members (ADR 0252)`() {
        val content = shown(shelves.id("Weekly"))
        assertEquals(listOf("Alpha"), content.following?.map { it.series.title })
        assertEquals(shelves.id("Weekly"), content.shelf)
    }

    @Test
    fun aShelfIdThatIsNoLongerListedReadsAsNoShelf() {
        val content = shown(99L)
        assertEquals(listOf("Alpha", "Beta", "Gamma"), content.following?.map { it.series.title })
        assertNull(content.shelf)
    }

    @Test
    fun aShelfChipNeverLightsTheFilterBadge() {
        assertTrue(LibraryOptions(shelf = 3L).isDefault)
        assertFalse(LibraryOptions(show = LibraryShow.UNREAD, shelf = 3L).isDefault)
    }

    @Test
    fun showAllClearsTheShelfAndItIsRememberedWhileChosen() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val kept = object : SeriesLibraryPreferences {
            var options = LibraryOptions()
            override suspend fun read() = options
            override fun write(options: LibraryOptions) { this.options = options }
        }
        val viewModel = SeriesTabViewModel(NothingStored, { emptyList() }, library = kept, shelves = shelves) { _, _ -> NOTHING_CHECKED }
        advanceUntilIdle()

        viewModel.chooseShelf(shelves.id("Later"))
        assertEquals(shelves.id("Later"), kept.options.shelf)

        runCurrent()
        assertEquals(shelves.id("Later"), viewModel.state.value.library.shelf)

        viewModel.showAllFollowing()
        runCurrent()
        assertNull(viewModel.state.value.library.shelf)
        assertNull(kept.options.shelf)
    }

    @Test
    fun `deleting the chosen shelf clears it and Undo brings it back (ADR 0252)`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val chosen = shelves.id("Weekly")
        shelves.members.value = members
        val viewModel = SeriesTabViewModel(Following(MutableStateFlow(library)), { emptyList() }, library = chosenOptions(chosen), shelves = shelves) { _, _ -> NOTHING_CHECKED }
        val collecting = launch { viewModel.content.collect {} }
        advanceUntilIdle()
        assertEquals(listOf("Alpha"), viewModel.content.value.following?.map { it.series.title })

        var removed: RemovedShelf? = null
        viewModel.removeShelf(chosen) { removed = it }
        advanceUntilIdle()
        assertEquals(listOf("Later"), viewModel.content.value.shelves.map { it.name })
        assertEquals(3, viewModel.content.value.following?.size)

        viewModel.shelves.restore(removed!!)
        advanceUntilIdle()
        assertEquals(listOf("Alpha"), viewModel.content.value.following?.map { it.series.title })
        collecting.cancel()
    }

    @Test
    fun renamingToATakenOrBlankNameFailsAndAFreshNameSucceeds() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = SeriesTabViewModel(NothingStored, { emptyList() }, shelves = shelves) { _, _ -> NOTHING_CHECKED }
        val results = mutableListOf<Boolean>()
        listOf("Weekly", "  ", " Soon ").forEach { viewModel.renameShelf(shelves.id("Later"), it) { ok -> results += ok } }
        advanceUntilIdle()
        assertEquals(listOf(false, false, true), results)
        assertEquals(listOf("Weekly", "Soon"), shelves.shelves.value.map { it.name })
    }

    private fun chosenOptions(shelf: Long) = object : SeriesLibraryPreferences {
        override suspend fun read() = LibraryOptions(shelf = shelf)
        override fun write(options: LibraryOptions) = Unit
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SeriesLibraryOptionsStorageTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun anOldStoredValueStillParsesAndAShelfRoundTrips() = runBlocking {
        context.getSharedPreferences("series_library_options", Context.MODE_PRIVATE).edit()
            .putString("sort", "TITLE").putString("direction", "ASCENDING").putString("show", "UNREAD").commit()
        val preferences = SharedPreferencesSeriesLibraryPreferences(context)
        val old = preferences.read()
        assertEquals(LibrarySort.TITLE, old.sort.key)
        assertEquals(LibraryShow.UNREAD, old.show)
        assertNull(old.shelf)

        preferences.write(old.copy(shelf = 7L))
        assertEquals(7L, preferences.read().shelf)
        preferences.write(old)
        assertNull(preferences.read().shelf)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w411dp-h914dp-xxhdpi")
class SeriesShelvesScreenTest {
    @get:Rule val compose = createComposeRule()

    private val library = listOf(followed("Alpha"), followed("Beta"))
    private val shelves = FakeShelves("Weekly", "Later").also { fake ->
        fake.members.value = mapOf(library[0].series.id to setOf(fake.id("Weekly")), library[1].series.id to setOf(fake.id("Later")))
    }

    private fun showTab() {
        val viewModel = SeriesTabViewModel(StubSeriesRepository(library), { listOf(FakeSeriesSource(SOURCE.toString(), "Ink Harbor", "en", count = 1)) }, shelves = shelves) { _, _ -> NOTHING_CHECKED }
        compose.setContent { MaterialTheme { SeriesTabScreen(viewModel, onOpenSeries = {}, onOpenExtensions = {}, onOpenSettings = {}) } }
        compose.waitForIdle()
    }

    @Test
    fun tappingAShelfChipFiltersTheGridAndTappingItAgainClears() {
        showTab()
        compose.onNodeWithText("Alpha").assertIsDisplayed()
        compose.onNodeWithText("Beta").assertIsDisplayed()

        compose.onNodeWithText("Weekly").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Alpha").assertIsDisplayed()
        compose.onNodeWithText("Beta").assertDoesNotExist()

        compose.onNodeWithText("Weekly").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Beta").assertIsDisplayed()
    }

    @Test
    fun longPressingAShelfChipOffersRenameAndDeleteAndDeleteRemovesIt() {
        showTab()
        compose.onNodeWithText("Later").performTouchInput { longClick() }
        compose.onNodeWithText("Rename").assertIsDisplayed()
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()
        assertEquals(listOf("Weekly"), shelves.shelves.value.map { it.name })
        compose.onNodeWithText("Later").assertDoesNotExist()
    }

    @Test
    fun `the hold menu opens the shelf sheet for that series (ADR 0252)`() {
        showTab()
        compose.onNodeWithText("Beta").performTouchInput { longClick() }
        compose.onNodeWithText(SHELVES).performClick()
        compose.waitForIdle()

        compose.onNodeWithText("New shelf").assertIsDisplayed()
        compose.onAllNodesWithText("Later").assertCountEquals(2)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w411dp-h914dp-xxhdpi")
class ShelfSheetTest {
    @get:Rule val compose = createComposeRule()

    private val series = SeriesId(SOURCE, "/tide")
    private val shelves = FakeShelves("Weekly")

    private fun showSheet() {
        compose.setContent { MaterialTheme { ShelfSheet(series, shelves, onDismiss = {}) } }
        compose.waitForIdle()
    }

    @Test
    fun aShelfRowTogglesMembership() {
        showSheet()
        compose.onNodeWithText("Weekly").performClick()
        compose.waitForIdle()
        assertEquals(setOf(shelves.id("Weekly")), shelves.members.value[series])

        compose.onNodeWithText("Weekly").performClick()
        compose.waitForIdle()
        assertTrue(shelves.members.value[series].orEmpty().isEmpty())
    }

    @Test
    fun aNewShelfIsCreatedWithTheSeriesOnItAndATakenNameSaysSo() {
        showSheet()
        val field = hasSetTextAction()
        compose.onNode(field).performTextInput("Weekly")
        compose.onNode(field).performImeAction()
        compose.waitForIdle()
        compose.onNodeWithText("Name in use").assertIsDisplayed()
        assertEquals(1, shelves.shelves.value.size)

        compose.onNode(field).performTextReplacement("Fresh")
        compose.onNode(field).performImeAction()
        compose.waitForIdle()
        assertEquals(listOf("Weekly", "Fresh"), shelves.shelves.value.map { it.name })
        assertEquals(setOf(shelves.id("Fresh")), shelves.members.value[series])
    }

    @Test
    fun aBlankNameDoesNothing() {
        showSheet()
        compose.onNode(hasSetTextAction()).performTextInput("   ")
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.waitForIdle()
        assertEquals(listOf("Weekly"), shelves.shelves.value.map { it.name })
    }
}

class SeriesShelvesMenuTest {
    private val id = SeriesId(SOURCE, "/tide")

    @Test
    fun `the Series page offers Shelves only while the series is followed (ADR 0252)`() {
        fun offered(followed: Boolean) = SeriesPageState(stored = StoredSeries(Series(id, "Tide"), followed = followed))
            .actions(canSwitchSource = false).items.any { it.action == SeriesAction.SHELVES }
        assertTrue(offered(followed = true))
        assertFalse(offered(followed = false))
    }
}
