package com.theoriacodex.app.series

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.theoriacodex.app.ui.components.LocalPostMenuActions
import com.theoriacodex.app.ui.components.PostMenuActions
import com.theoriacodex.data.repository.StoredSeriesEntry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w411dp-h914dp-xxhdpi")
class SeriesPageSharingTest {
    @get:Rule val compose = createComposeRule()

    private val opened = mutableListOf<Pair<String, SharedEntryFocus>>()
    private var focus by mutableStateOf<SharedEntryFocus?>(null)
    private var outcome = SharedEntryOpened.TRACKED

    @Test
    fun `a shared chapter far down the list is scrolled to, labelled, and opens once at its spot`() {
        val harness = pageHarness(chapterCount = 30)
        show(harness, SharedEntryFocus(entryAddress = "/c/4", page = 4))

        compose.onNodeWithText("Shared · Page 4").assertIsDisplayed()
        compose.onNodeWithText("Chapter 4").performClick()
        compose.waitForIdle()

        assertEquals(listOf("/c/4" to SharedEntryFocus(entryAddress = "/c/4", page = 4)), opened)
        compose.onNodeWithText("Shared · Page 4").assertDoesNotExist()
    }

    @Test
    fun `a shared chapter hidden by a filter shows a card that opens it`() {
        val harness = pageHarness(chapterCount = 4, readIndices = setOf(2))
        harness.page.setChapterFilter(ChapterFilter.UNREAD)
        show(harness, SharedEntryFocus(entryNumber = 2f))

        compose.onNodeWithText("Shared · Chapter 2").assertIsDisplayed()
        compose.onNodeWithText("Open").performClick()
        compose.waitForIdle()

        assertEquals(listOf("/c/2" to SharedEntryFocus(entryNumber = 2f)), opened)
        compose.onNodeWithText("Shared · Chapter 2").assertDoesNotExist()
    }

    @Test
    fun `a shared chapter that fails to open, or opens as a peek, stays highlighted and opens again as shared (ADR 0240)`() {
        show(pageHarness(chapterCount = 3), SharedEntryFocus(entryAddress = "/c/2", page = 7))

        outcome = SharedEntryOpened.NOT_OPENED
        compose.onNodeWithText("Chapter 2").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Shared · Page 7").assertIsDisplayed()

        outcome = SharedEntryOpened.PEEK
        repeat(2) {
            compose.onNodeWithText("Chapter 2").performClick()
            compose.waitForIdle()
        }
        compose.onNodeWithText("Shared · Page 7").assertIsDisplayed()
        assertEquals(List(3) { "/c/2" to SharedEntryFocus(entryAddress = "/c/2", page = 7) }, opened)
    }

    @Test
    fun `a chapter matched only by its number drops the shared spot, and its menu dismisses the highlight (ADR 0240)`() {
        show(pageHarness(chapterCount = 3), SharedEntryFocus(entryAddress = "/other/2", entryNumber = 2f, page = 7))

        compose.onNodeWithText("Shared").assertIsDisplayed()
        compose.onNodeWithText("Shared · Page 7").assertDoesNotExist()
        compose.onNodeWithText("Chapter 2").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText("Dismiss highlight").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Shared").assertDoesNotExist()
    }

    @Test
    fun `before any chapters load, the notice names the shared one without offering to open it (ADR 0240)`() {
        val harness = pageHarness(chapterCount = 0)
        show(harness, SharedEntryFocus(entryAddress = "/c/5", entryNumber = 5f, page = 3))

        compose.onNodeWithText("Shared · Chapter 5 · Page 3").assertIsDisplayed()
        compose.onNodeWithText("Open").assertDoesNotExist()
    }

    @Test
    fun `a shared chapter missing from the source says so until dismissed`() {
        show(pageHarness(chapterCount = 3), SharedEntryFocus(entryAddress = "/gone", entryNumber = 9f))

        compose.onNodeWithText("Shared chapter wasn't found in this source").assertIsDisplayed()
        compose.onNodeWithContentDescription("Dismiss").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Shared chapter wasn't found in this source").assertDoesNotExist()
    }

    @Test
    fun `share appears without a web address and chapters offer their own share`() {
        val harness = pageHarness(chapterCount = 3)
        var sharedSeries = 0
        val sharedEntries = mutableListOf<StoredSeriesEntry>()
        compose.setContent {
            CompositionLocalProvider(LocalPostMenuActions provides PostMenuActions()) {
                MaterialTheme {
                    SeriesPageScreen(
                        viewModel = harness.page,
                        onBack = {},
                        onOpenEntry = {},
                        onOpenExtensions = {},
                        switchSource = harness.switchSource,
                        onOpenSeries = {},
                        onSwitched = {},
                        onShareSeries = { sharedSeries++ },
                        onShareEntry = { sharedEntries += it },
                    )
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Share").performClick()
        compose.onNodeWithText("Chapter 2").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText("Share chapter").performClick()

        assertEquals(1, sharedSeries)
        assertEquals(listOf("/c/2"), sharedEntries.map { it.entry.address })
    }

    private fun show(harness: PageHarness, shared: SharedEntryFocus) {
        focus = shared
        compose.setContent {
            MaterialTheme {
                SeriesPageScreen(
                    viewModel = harness.page,
                    onBack = {},
                    onOpenEntry = {},
                    onOpenExtensions = {},
                    switchSource = harness.switchSource,
                    onOpenSeries = {},
                    onSwitched = {},
                    sharedFocus = focus,
                    onConsumeSharedFocus = { focus = null },
                    onOpenSharedEntry = { address, at ->
                        opened += address to at
                        outcome
                    },
                )
            }
        }
        compose.waitForIdle()
    }
}
