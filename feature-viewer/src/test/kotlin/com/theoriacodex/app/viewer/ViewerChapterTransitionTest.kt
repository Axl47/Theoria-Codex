package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerPanel
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.app.viewer.state.reduceViewerState
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w400dp-h800dp-port")
class ViewerChapterTransitionTest {
    @get:Rule val compose = createComposeRule()
    private val chapters = (1..2).map { chapter ->
        val pages = (1..PAGES).map { ImageRef(null, "/missing/c$chapter-$it.jpg", "image/jpeg") }
        testPost(sourcePostId = "c$chapter").copy(title = "Series · Chapter $chapter", preview = pages.first(), full = pages.first(), media = pages)
    }
    private val actions = mutableListOf<ViewerAction>()
    private val reported = mutableListOf<Pair<PostId, Int>>()
    private var reporting by mutableStateOf(true)
    private lateinit var state: ViewerTestState
    private var modes by mutableStateOf(emptyMap<PostId, GalleryReadingMode>())

    @Test
    fun `turns walk every page and one transition page after each chapter, however fast they come (ADR 0312)`() {
        show(startChapter = 0, mode = GalleryReadingMode.LEFT_TO_RIGHT)
        compose.mainClock.autoAdvance = false
        val random = Random(296)
        var position = 0
        var forward = true
        repeat(120) { step ->
            val quick = random.nextInt(3) == 0
            if (!quick) settle()
            if (!quick && random.nextBoolean()) forward = !forward
            position = (position + if (forward) 1 else -1).coerceIn(0, LAST_POSITION)
            compose.onRoot().performTouchInput {
                if (forward) swipeLeft(startX = width * 0.8f, endX = width * 0.2f) else swipeRight(startX = width * 0.2f, endX = width * 0.8f)
            }
            if (quick) {
                compose.mainClock.advanceTimeBy(48)
            } else {
                settle()
                assertAt(position, "step $step")
            }
            assertTrue("step $step reported $reported", reported.all { it.second in 1..PAGES })
        }
    }

    @Test
    fun `the transition page names both chapters and the gap, and keeps the next chapter's first page prefetched (ADR 0312)`() {
        show(startChapter = 0, mode = GalleryReadingMode.LEFT_TO_RIGHT, missing = listOf(2..3))
        turn(forward = true)
        actions.clear()
        turn(forward = true)
        assertCard("Chapter 1", "Chapter 2")
        assertEquals(1, compose.onAllNodesWithText("Missing chapters 2–3").fetchSemanticsNodes().size)
        val spoken = compose.onNodeWithText("Finished").fetchSemanticsNode().config
        val offered = spoken[SemanticsActions.CustomActions].map { it.label }
        assertTrue("$offered", "Next page" in offered && "Previous page" in offered && offered.none { "zoom" in it.lowercase() })
        assertTrue("the page is read by its own text", SemanticsProperties.ContentDescription !in spoken)
        compose.runOnIdle { assertEquals(PAGES - 1, state.value.currentPage?.selectedMediaIndex) }
        val queued = actions.filterIsInstance<ViewerAction.QueuePrefetch>().lastOrNull()
            ?: error("the card must not stop prefetch: $actions")
        assertTrue(queued.requests.any { it.key == ViewerMediaKey(chapters[1].id, 0) })
        assertTrue(actions.none { it is ViewerAction.SelectMedia })
    }

    @Test
    fun `turning back onto an unread chapter's transition page records no progress there (ADR 0312)`() {
        show(startChapter = 1, mode = GalleryReadingMode.LEFT_TO_RIGHT)
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { swipeRight(startX = width * 0.2f, endX = width * 0.8f) }
        compose.mainClock.advanceTimeBy(64)
        assertEquals("sliding in", 1, compose.onAllNodesWithText("Finished").fetchSemanticsNodes().size)
        compose.mainClock.autoAdvance = true
        assertCard("Chapter 1", "Chapter 2")
        compose.runOnIdle {
            assertEquals(0, state.value.currentPage?.selectedMediaIndex)
            assertTrue("$reported", reported.none { it.first == chapters[0].id })
        }
        turn(forward = false)
        compose.runOnIdle {
            assertEquals(PAGES - 1, state.value.currentPage?.selectedMediaIndex)
            assertTrue("$reported", chapters[0].id to PAGES in reported)
        }
    }

    @Test
    fun `the last chapter ends on a page with no next chapter, and right to left turns the other way (ADR 0312)`() {
        show(startChapter = 1, mode = GalleryReadingMode.RIGHT_TO_LEFT)
        repeat(PAGES + 1) {
            compose.onRoot().performTouchInput { swipeRight(startX = width * 0.2f, endX = width * 0.8f) }
            compose.waitForIdle()
        }
        assertEquals(1, compose.onAllNodesWithText("No next chapter").fetchSemanticsNodes().size)
        compose.runOnIdle { assertEquals(1, state.value.currentPageIndex) }
    }

    @Test
    fun `a drag back into a chapter left partway shows its transition page from the first pixel (ADR 0312)`() {
        show(startChapter = 0, mode = GalleryReadingMode.LEFT_TO_RIGHT)
        jumpToChapter(2)
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, state.value.currentPageIndex) }
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { down(Offset(width * 0.02f, centerY)) }
        repeat(19) {
            compose.onRoot().performTouchInput { moveBy(Offset(width * 0.05f, 0f)) }
            compose.mainClock.advanceTimeBy(16)
        }
        compose.onNodeWithText("Finished").assertIsDisplayed()
    }

    @Test
    fun `a turn back into a chapter left partway slides in its transition page and records nothing (ADR 0312)`() {
        show(startChapter = 0, mode = GalleryReadingMode.LEFT_TO_RIGHT)
        jumpToChapter(2)
        compose.waitForIdle()
        compose.runOnIdle { reported.clear() }
        compose.mainClock.autoAdvance = false
        val previousPage = compose.onNodeWithContentDescription("Media actions").fetchSemanticsNode()
            .config[SemanticsActions.CustomActions].single { it.label == "Previous page" }
        compose.runOnUiThread { previousPage.action() }
        compose.mainClock.advanceTimeBy(96)
        compose.onNodeWithText("Finished").assertExists()
        compose.mainClock.autoAdvance = true
        assertCard("Chapter 1", "Chapter 2")
        compose.runOnIdle { assertTrue("$reported", reported.none { it.first == chapters[0].id }) }
    }

    @Test
    fun `a Viewer closing on a transition page keeps showing it`() {
        show(startChapter = 0, mode = GalleryReadingMode.LEFT_TO_RIGHT)
        repeat(PAGES) { turn(forward = true) }
        assertCard("Chapter 1", "Chapter 2")
        compose.runOnIdle { state.value = state.value.copy(session = null) }
        assertCard("Chapter 1", "Chapter 2")
    }

    @Test
    fun `a screen that starts listening after the Viewer opened hears about the post already shown`() {
        reporting = false
        show(startChapter = 0, mode = GalleryReadingMode.LEFT_TO_RIGHT)
        compose.runOnIdle { reported.clear(); reporting = true }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(listOf(chapters[0].id to 1), reported) }
    }

    @Test
    fun `switching to the vertical reader drops the transition page (ADR 0312)`() {
        show(startChapter = 0, mode = GalleryReadingMode.LEFT_TO_RIGHT)
        turn(forward = true)
        turn(forward = true)
        compose.runOnIdle { modes = chapters.associate { it.id to GalleryReadingMode.VERTICAL } }
        compose.waitForIdle()
        compose.runOnIdle { modes = chapters.associate { it.id to GalleryReadingMode.LEFT_TO_RIGHT } }
        compose.waitForIdle()
        compose.onAllNodesWithText("Finished").assertCountEquals(0)
    }

    @Test
    fun `a scrubber jump to the page under the transition page shows the page again (ADR 0312)`() {
        show(startChapter = 0, mode = GalleryReadingMode.LEFT_TO_RIGHT)
        turn(forward = true)
        turn(forward = true)
        compose.runOnIdle { state.onAction(ViewerAction.SetChromeVisible(true)) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Page $PAGES of $PAGES")
            .performTouchInput { click(Offset(width * 0.9f, centerY)) }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText("Finished").fetchSemanticsNodes().size)
    }

    @Test
    fun `a vertical reader's last chapter ends on a card and a push up there opens nothing (ADR 0312)`() {
        show(startChapter = 1, mode = GalleryReadingMode.VERTICAL)
        repeat(3) {
            compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.1f) }
            compose.waitForIdle()
        }
        assertEquals(1, compose.onAllNodesWithText("No next chapter").fetchSemanticsNodes().size)
        compose.runOnIdle { assertTrue(state.value.controls.panel != ViewerPanel.INFO) }
    }

    @Test
    fun `a vertical reader's next chapter card says which numbers are missing (ADR 0312)`() {
        show(startChapter = 0, mode = GalleryReadingMode.VERTICAL, missing = listOf(2..3))
        compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.1f) }
        compose.waitForIdle()
        compose.onNodeWithText("Missing chapters 2–3", useUnmergedTree = true).assertExists()
    }

    private fun turn(forward: Boolean) {
        compose.onRoot().performTouchInput {
            if (forward) swipeLeft(startX = width * 0.8f, endX = width * 0.2f) else swipeRight(startX = width * 0.2f, endX = width * 0.8f)
        }
        compose.waitForIdle()
    }

    private fun jumpToChapter(number: Int) {
        compose.runOnIdle { state.onAction(ViewerAction.SetChromeVisible(true)) }
        if (compose.mainClock.autoAdvance) compose.waitForIdle() else compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithContentDescription("Open Series · Chapter $number").performClick()
    }

    private fun settle() {
        compose.mainClock.advanceTimeBy(900)
    }

    private fun assertCard(finished: String, next: String) {
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithText("Finished").fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithText(finished, useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithText(next, useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    private fun assertAt(position: Int, step: String) {
        val chapter = position / (PAGES + 1)
        val page = position % (PAGES + 1)
        val card = page == PAGES
        compose.runOnIdle {
            assertEquals("$step position $position", chapter, state.value.currentPageIndex)
            assertEquals("$step position $position", page.coerceAtMost(PAGES - 1), state.value.currentPage?.selectedMediaIndex)
        }
        assertEquals("$step position $position", if (card) 1 else 0, compose.onAllNodesWithText("Finished").fetchSemanticsNodes().size)
    }

    private fun show(startChapter: Int, mode: GalleryReadingMode, missing: List<IntRange> = emptyList()) {
        val series = ViewerSeries.Reading(
            mode,
            chapters = mapOf(
                chapters[0].id to ViewerChapter("Chapter 1"),
                chapters[1].id to ViewerChapter("Chapter 2", missing),
            ),
        )
        val session = ViewerSession(
            chapters, ViewerLaunchContext("query", startChapter, ViewerStreamSource.SERIES, 0), sessionId = "transition", series = series,
        )
        state = ViewerTestState(reduceViewerState(ViewerUiState.Empty, session.toReplaceViewerSessionAction()).state)
        modes = chapters.associate { it.id to mode }
        compose.setContent {
            MaterialTheme {
                ViewerScreen(
                    uiState = state.value,
                    chrome = state.chrome,
                    host = ViewerScreenHost(
                        onAction = { actions += it; state.onAction(it) },
                        onVisibleMediaChanged = { post, number, _ -> reported += post.id to number },
                        onVisiblePostChanged = { post: Post, number: Int -> reported += post.id to number; Unit }.takeIf { reporting },
                    ),
                    config = ViewerScreenConfig(galleryReadingModes = modes),
                )
            }
        }
        compose.waitForIdle()
    }

    private companion object {
        const val PAGES = 2
        const val LAST_POSITION = 2 * (PAGES + 1) - 1
    }
}
