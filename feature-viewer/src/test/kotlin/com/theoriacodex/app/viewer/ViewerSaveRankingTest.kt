package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.theoriacodex.app.codex.LocalQuickSave
import com.theoriacodex.app.codex.QuickSave
import com.theoriacodex.app.codex.QuickSaveRecord
import com.theoriacodex.app.codex.SaveSuggestion
import com.theoriacodex.app.codex.SaveSuggestions
import com.theoriacodex.app.search.state.emptySearchQuery
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.app.viewer.state.createViewerUiState
import com.theoriacodex.app.viewer.state.reduceViewerState
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerSaveRankingTest {
    @get:Rule val compose = createComposeRule()

    private val quickSave = FakeRankings()
    private val screen = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }
    private var pages by mutableStateOf(listOf("a", "b", "c", "d", "e", "f").map(::post))
    private var index by mutableStateOf(0)
    private var context by mutableStateOf(ViewerSaveContext())
    private var docked by mutableStateOf(false)
    private var active by mutableStateOf(true)
    private var pickerOpened = 0

    @Test fun `neighbours are ranked with the dock gone, so paging to one saves to its own Codex at once (ADR 0175)`() {
        index = 1
        show()
        settle()
        compose.onNodeWithTag(DOCK).assertDoesNotExist()
        assertEquals(listOf("b", "c", "a"), quickSave.asked)

        change { index = 2; docked = true }

        compose.onNodeWithContentDescription("Save to Codex c").assertExists()
        tap()
        assertEquals(listOf("codex-c"), quickSave.saved)
    }

    @Test fun `the Viewer ranks the post on screen and its neighbours while its controls are hidden (ADR 0175)`() {
        val shown = createViewerUiState(ViewerSessionIdentity("feed"), pages, initialPageIndex = 1)
        val hidden = reduceViewerState(shown, ViewerAction.SetChromeVisible(false)).state
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalQuickSave provides quickSave) {
                MaterialTheme { ViewerScreen(hidden, ViewerScreenHost(onAction = {})) }
            }
        }
        settle()

        compose.onNodeWithTag(DOCK).assertDoesNotExist()
        assertEquals(setOf("a", "b", "c"), quickSave.collecting())
    }

    @Test fun `neighbours wait until the current post is ranked (ADR 0175)`() {
        quickSave.held += "a"
        show()
        settle()
        assertEquals(listOf("a"), quickSave.asked)

        compose.runOnIdle { quickSave.answer("a") }
        settle()

        assertEquals(listOf("a", "b"), quickSave.asked)
    }

    @Test fun `paging past posts faster than the settle pause ranks none of them (ADR 0175)`() {
        show()
        settle()
        quickSave.asked.clear()
        repeat(4) { step ->
            compose.mainClock.advanceTimeBy(100)
            change { index = step + 1 }
        }
        assertEquals(emptyList<String>(), quickSave.asked)

        settle()

        assertEquals(listOf("e", "f", "d"), quickSave.asked)
    }

    @Test fun `a post that stopped being ranked waits for the settle pause again (ADR 0175)`() {
        show()
        settle()
        quickSave.asked.clear()

        change { index = 4 }
        change { index = 2 }
        assertEquals(emptyList<String>(), quickSave.asked)

        settle()
        assertEquals(listOf("c", "d", "b"), quickSave.asked)
    }

    @Test fun `a neighbour that appears while the post stays current is ranked, and one left behind is dropped (ADR 0175)`() {
        pages = listOf(post("a"))
        show()
        settle()
        assertEquals(listOf("a"), quickSave.asked)

        change { pages = pages + post("b") }
        settle()
        assertEquals(listOf("a", "b"), quickSave.asked)

        change { pages = listOf("a", "b", "c", "d").map(::post); index = 3 }
        settle()
        assertEquals(setOf("c", "d"), quickSave.collecting())
    }

    @Test fun `returning to a post that stopped being ranked never saves to its old suggestion (ADR 0175)`() {
        docked = true
        show()
        settle()
        compose.onNodeWithContentDescription("Save to Codex a").assertExists()
        quickSave.held += listOf("a", "e")

        change { index = 4 }
        change { index = 0 }
        tap()

        assertEquals(emptyList<String>(), quickSave.saved)
        assertEquals(1, pickerOpened)
    }

    @Test fun `a new search never saves to the Codex ranked for the previous one (ADR 0175)`() {
        docked = true
        show()
        settle()
        compose.onNodeWithContentDescription("Save to Codex a").assertExists()

        change { context = ViewerSaveContext(emptySearchQuery()) }
        tap()

        assertEquals(emptyList<String>(), quickSave.saved)
        assertEquals(1, pickerOpened)
        settle()
        assertEquals(emptySearchQuery(), quickSave.queries.last())
    }

    @Test fun `tags that arrive after ranking rank the post again without blanking the button (ADR 0175)`() {
        docked = true
        pages = listOf(post("a"))
        show()
        settle()
        quickSave.held += "a"

        change { pages = listOf(post("a").copy(canonicalTags = listOf("fox"))) }
        settle()

        assertEquals(listOf("a", "a"), quickSave.asked)
        compose.onNodeWithContentDescription("Save to Codex a").assertExists()
    }

    @Test fun `nothing is ranked in picture-in-picture or while the screen is stopped (ADR 0175)`() {
        active = false
        show()
        settle()
        assertEquals(emptyList<String>(), quickSave.asked)

        change { active = true }
        settle()
        assertEquals(setOf("a", "b"), quickSave.collecting())

        compose.runOnIdle { screen.lifecycle.currentState = Lifecycle.State.CREATED }
        compose.waitForIdle()
        assertEquals(emptySet<String>(), quickSave.collecting())
    }

    private fun show() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalQuickSave provides quickSave, LocalLifecycleOwner provides screen) {
                val current = pages[index]
                ViewerSaveRanking(context, current, listOfNotNull(pages.getOrNull(index + 1), pages.getOrNull(index - 1)), active)
                if (docked) ViewerSaveButton(current, context, ViewerSaveFanState(), onInteraction = {}, onOpenPicker = { pickerOpened++ })
            }
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun change(block: () -> Unit) {
        compose.runOnUiThread {
            block()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
    }

    private fun settle() {
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
    }

    private fun tap() {
        compose.onNodeWithTag(DOCK).performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private class FakeRankings : QuickSave {
        val asked = mutableListOf<String>()
        val queries = mutableListOf<Query?>()
        val saved = mutableListOf<String>()
        val held = mutableSetOf<String>()
        private val pending = mutableMapOf<String, MutableStateFlow<SaveSuggestions?>>()
        override val lastQuickSave: StateFlow<QuickSaveRecord?> = MutableStateFlow(null)

        fun answer(id: String) {
            pending.getValue(id).value = ranked(id)
        }

        fun collecting(): Set<String> = pending.filterValues { it.subscriptionCount.value > 0 }.keys

        override fun suggestions(post: Post, query: Query?, limit: Int): Flow<SaveSuggestions> {
            val id = post.id.sourcePostId
            asked += id
            queries += query
            val answers = pending.getOrPut(id) { MutableStateFlow(null) }
            answers.value = ranked(id).takeUnless { id in held }
            return answers.filterNotNull()
        }

        override suspend fun quickSave(post: Post, codexId: String, query: Query?, fromForYou: Boolean): QuickSaveRecord {
            saved += codexId
            return QuickSaveRecord(post, codexId, codexId, 1, 0L)
        }

        override suspend fun saveToNew(post: Post, name: String, profileId: String, query: Query?, fromForYou: Boolean): QuickSaveRecord? = null

        override suspend fun undoQuickSave(record: QuickSaveRecord) = Unit

        private fun ranked(id: String) = SaveSuggestions(listOf(SaveSuggestion("codex-$id", "Codex $id", emptyList())))
    }

    private companion object {
        const val DOCK = "viewer-dock-save"
    }
}
