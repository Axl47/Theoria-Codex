package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.theoriacodex.app.media.LibraryTransfersStatus
import com.theoriacodex.app.media.TRANSFERS_LABEL
import com.theoriacodex.app.ui.undo.PendingRemoval
import com.theoriacodex.data.repository.CodexLibrarySort
import com.theoriacodex.domain.model.Codex
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CodexGridReorderUiTest {
    @get:Rule val compose = createComposeRule()

    private val sort = mutableStateOf(CodexLibrarySort.MANUAL)
    private var committed: List<String>? = null
    private val failures = MutableSharedFlow<List<String>>(extraBufferCapacity = 1)

    private fun showLibrary(
        deletes: CodexListDeletes = CodexListDeletes(),
        likesCodexId: String = "likes",
        onSearchLibrary: (() -> Unit)? = null,
        transfers: CodexListTransfers? = null,
    ) = compose.setContent { MaterialTheme {
        val library = testCodexLibrary(listOf(Codex("a", "Alpha", 1), Codex("b", "Beta", 2), Codex("c", "Gamma", 3)), likesCodexId = likesCodexId)
        CodexListScreen(
            library, testCodexActions(), onOpenCodex = {}, onImportCodex = {},
            onCommitReorder = { committed = it }, onCreateCodex = {},
            librarySort = sort.value, onLibrarySortChange = { sort.value = it }, deletes = deletes,
            reorderFailures = failures, onSearchLibrary = onSearchLibrary, transfers = transfers,
        )
    } }

    private fun showActions(likesCodexId: String = "likes", renameInPlace: Boolean = false) = compose.setContent { MaterialTheme {
        CodexActionsHost(
            "a", testCodexLibrary(listOf(Codex("a", "Alpha", 1)), likesCodexId = likesCodexId), testCodexActions(),
            onDismissed = {}, renameInPlace = renameInPlace,
        )
    } }

    @Test fun `a Codex waiting to be deleted keeps its cell, drawn as its Undo`() {
        var acted: String? = null
        showLibrary(CodexListDeletes(mapOf("b" to PendingRemoval("Deleted Beta")), act = { acted = it }))
        compose.onNodeWithText("Beta").assertDoesNotExist()
        compose.onNodeWithText("Deleted Beta").assertIsDisplayed()
        compose.onNodeWithText("Undo").performClick()
        compose.runOnIdle { assertEquals("b", acted) }
    }

    @Test fun `the menu of a Codex whose screen renames in place has no Rename row`() {
        showActions(renameInPlace = true)
        compose.onNodeWithText("Share").assertExists()
        compose.onNodeWithText("Rename").assertDoesNotExist()
    }

    @Test fun `the menu of the Likes Codex has no Rename row, since its name follows the profile`() {
        showActions(likesCodexId = "a")
        compose.onNodeWithText("Clear likes").assertExists()
        compose.onNodeWithText("Rename").assertDoesNotExist()
    }

    @Test fun `under Manual a long-press drag drops the tile into the cell it crosses and commits once`() {
        showLibrary()
        val centre = { name: String -> compose.onNodeWithText(name).fetchSemanticsNode().boundsInRoot.center }
        val travel = centre("Beta") - centre("Alpha")
        compose.onNodeWithText("Alpha").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            repeat(DRAG_STEPS) { moveBy(travel / DRAG_STEPS.toFloat()) }
            up()
        }
        compose.runOnIdle { assertEquals(listOf("b", "a", "c"), committed) }
        compose.onNodeWithText("Rename").assertDoesNotExist()
    }

    @Test fun `under Manual releasing a lifted tile where it was picked up opens its menu`() {
        showLibrary()
        compose.onNodeWithText("Beta").performTouchInput { longClick() }
        compose.onNodeWithText("Rename").assertIsDisplayed()
        compose.runOnIdle { assertNull(committed) }
    }

    @Test fun `a drag lifted from an order whose commit fails mid-drag ends on the presented order`() {
        showLibrary()
        compose.runOnIdle { assertTrue(moves("Gamma").single { it.label == "Move earlier" }.action()) }
        compose.runOnIdle { assertTrue(precedes("Gamma", "Beta")) }
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Alpha").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(LONG_PRESS_MILLIS)
        assertTrue(failures.tryEmit(listOf("a", "c", "b")))
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Alpha").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { assertTrue(precedes("Beta", "Gamma")) }
    }

    @Test fun `TalkBack moves a tile one place at a time under Manual only`() {
        showLibrary()
        assertEquals(listOf("Move later"), moveLabels("Alpha"))
        assertEquals(listOf("Move earlier", "Move later"), moveLabels("Beta"))
        compose.runOnIdle { assertTrue(moves("Gamma").single { it.label == "Move earlier" }.action()) }
        compose.runOnIdle { assertEquals(listOf("a", "c", "b"), committed) }

        sort.value = CodexLibrarySort.NAME_ASCENDING
        compose.waitForIdle()
        assertEquals(emptyList<String>(), moveLabels("Alpha"))
    }

    @Test fun `the header's Search chip opens Library search and Sort Codices says its mode and direction (ADR 0247)`() {
        var searched = false
        sort.value = CodexLibrarySort.NAME_DESCENDING
        showLibrary(onSearchLibrary = { searched = true })
        compose.onNodeWithText("Name").assertDoesNotExist()
        compose.onNodeWithContentDescription("Search Library").performClick()
        compose.runOnIdle { assertTrue(searched) }
        compose.onNodeWithContentDescription(LIBRARY_ACTIONS).performClick()
        compose.onNodeWithText(SORT_CODICES).assertTextContains("Name")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Descending"))
        compose.onNodeWithText(TRANSFERS_LABEL).assertDoesNotExist()
    }

    @Test fun `idle transfers sit in Library actions and running transfers stay in the header`() {
        var opened = 0
        val status = mutableStateOf(LibraryTransfersStatus(active = false, remaining = 0, hasContent = true))
        showLibrary(transfers = CodexListTransfers(status) { opened++ })
        compose.onNodeWithContentDescription(LIBRARY_ACTIONS).performClick()
        compose.onNodeWithText(TRANSFERS_LABEL).performClick()
        compose.runOnIdle { assertEquals(1, opened) }

        status.value = LibraryTransfersStatus(active = true, remaining = 3, hasContent = true)
        compose.onNodeWithContentDescription("Offline and downloads, 3 left").performClick()
        compose.runOnIdle { assertEquals(2, opened) }
        compose.onNodeWithContentDescription(LIBRARY_ACTIONS).performClick()
        compose.onNodeWithText(TRANSFERS_LABEL).assertDoesNotExist()
    }

    @Test fun `choosing Manual in the sort menu only selects it`() {
        sort.value = CodexLibrarySort.NAME_DESCENDING
        showLibrary()
        compose.onNodeWithContentDescription(LIBRARY_ACTIONS).performClick()
        compose.onNodeWithText(SORT_CODICES).performClick()
        compose.onNodeWithText("Manual").performClick()
        compose.runOnIdle { assertEquals(CodexLibrarySort.MANUAL, sort.value) }
        compose.onNodeWithContentDescription(LIBRARY_ACTIONS).performClick()
        compose.onNodeWithText(SORT_CODICES).assertTextContains("Manual")
        val left = { name: String -> compose.onNodeWithText(name).fetchSemanticsNode().boundsInRoot.left }
        assertTrue(left("Alpha") < left("Beta"))
        compose.runOnIdle { assertNull(committed) }
    }

    private fun moves(name: String) =
        compose.onNodeWithText(name).fetchSemanticsNode().config.getOrElse(SemanticsActions.CustomActions) { emptyList() }

    private fun precedes(first: String, second: String): Boolean {
        val bounds = { name: String -> compose.onNodeWithText(name).fetchSemanticsNode().boundsInRoot }
        val (a, b) = bounds(first) to bounds(second)
        return a.top < b.top || (a.top == b.top && a.left < b.left)
    }

    private fun moveLabels(name: String) = moves(name).map { it.label }

    private companion object {
        const val DRAG_STEPS = 12
        const val LONG_PRESS_MILLIS = 1_000L
    }
}
