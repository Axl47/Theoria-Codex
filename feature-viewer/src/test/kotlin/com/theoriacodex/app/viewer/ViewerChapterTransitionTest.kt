package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import coil.Coil
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.app.viewer.state.createViewerUiState
import com.theoriacodex.app.viewer.state.reduceViewerState
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerChapterTransitionTest {
    @get:Rule val compose = createComposeRule()

    private val image = ImageRef(url = null, localPath = "/missing/page.jpg", mime = "image/jpeg")
    private fun chapter(id: String, pages: Int = 2) = Post(
        id = PostId(SourceKey.NHENTAI, id), preview = image, full = image, media = List(pages) { image.copy(localPath = "/missing/$id-$it.jpg") },
        pageUrl = null, width = 800, height = 1000, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
        title = "Series · $id",
    )
    private val ids = listOf("c1", "c2", "c4")
    private val chapters = ids.map { chapter(it) }
    private val session = ViewerSessionIdentity("chapters")
    private val reading = ViewerSeries.Reading(GalleryReadingMode.LEFT_TO_RIGHT, missingBefore = mapOf(chapters[2].id to listOf(3..3)))
    private val state = mutableStateOf(createViewerUiState(session, chapters, series = reading))

    @Before fun failImageLoads() { installFailingLoader() }
    @After fun resetCoil() = Coil.reset()

    private fun spot(post: Int, media: Int, count: Int = 2, complete: Boolean = true, paged: Boolean = true) =
        ViewerChapterSpot(chapters[post].id, post, media, count - 1, complete, paged)

    @Test fun `only a forward step from a chapter's last page into the next chapter starts a card (ADR 0254)`() {
        val transitions = ViewerChapterTransitions()
        transitions.moved(spot(0, 0))
        transitions.moved(spot(0, 1))
        assertNull(transitions.pending)
        transitions.moved(spot(1, 0))
        assertEquals(ViewerTransition.Crossed(chapters[0].id, chapters[1].id), transitions.pending)
        transitions.moved(spot(1, 1))
        assertNull("a step inside the chapter clears it", transitions.pending)
        transitions.moved(spot(1, 0))
        transitions.moved(spot(0, 1))
        assertNull("a backward move shows nothing", transitions.pending)
        transitions.moved(spot(2, 0))
        assertNull("skipping a chapter shows nothing", transitions.pending)
    }

    @Test fun `a jump from the strip, scrubber or overview starts no card, and the next swipe still does (ADR 0254)`() {
        val transitions = ViewerChapterTransitions()
        transitions.moved(spot(0, 1))
        transitions.jump(chapters[1].id)
        transitions.moved(spot(1, 0))
        assertNull(transitions.pending)
        transitions.moved(spot(1, 1))
        transitions.moved(spot(2, 0))
        assertNotNull(transitions.pending)
    }

    @Test fun `the chapter reached by a swipe finishing its own load keeps the card, and a vertical reader gets none (ADR 0254)`() {
        val transitions = ViewerChapterTransitions()
        transitions.moved(spot(0, 1))
        transitions.moved(spot(1, 0, count = 1, complete = false))
        val crossing = transitions.pending
        transitions.moved(spot(1, 0, count = 5))
        assertEquals(crossing, transitions.pending)
        transitions.moved(spot(1, 4, count = 5))
        transitions.moved(spot(1, 4, count = 5, paged = false))
        transitions.moved(spot(2, 0, paged = false))
        assertNull(transitions.pending)
    }

    @Test fun `the card waits while the next chapter loads and appears once its pages arrive or fail (ADR 0254)`() {
        val loading = createViewerUiState(session, chapters, requiresResolution = { it.id == chapters[1].id }, series = reading)
            .pages.map { page -> if (page.post.id == chapters[1].id) page.copy(media = page.media.take(1), post = page.post.copy(media = emptyList(), full = null, galleryLengthUnknown = true)) else page }
        val crossing = ViewerTransition.Crossed(chapters[0].id, chapters[1].id)
        assertNull(viewerChapterCard(crossing, loading, reading))

        val failed = reduceViewerState(
            createViewerUiState(session, chapters, requiresResolution = { it.id == chapters[1].id }, series = reading),
            ViewerAction.ResolutionFailed(session, chapters[1].id, "offline", recoverable = true),
        ).state.pages
        assertEquals(ViewerChapterCard("Series · c1", "Series · c2", null), viewerChapterCard(crossing, failed, reading))

        val resolved = state.value.pages
        assertEquals(
            ViewerChapterCard("Series · c2", "Series · c4", listOf(3..3)),
            viewerChapterCard(ViewerTransition.Crossed(chapters[1].id, chapters[2].id), resolved, reading),
        )
    }

    @Test fun `a forward turn past the last page of the last chapter says the series ends, and only then (ADR 0254)`() {
        val pages = state.value.pages
        val last = ViewerHorizontalSwipeTarget(2, 1)
        val transitions = ViewerChapterTransitions()
        transitions.blocked(ViewerHorizontalSwipeTarget(2, 0), ViewerHorizontalSwipeDirection.Next, pages, reading, paged = true)
        transitions.blocked(ViewerHorizontalSwipeTarget(1, 1), ViewerHorizontalSwipeDirection.Next, pages, reading, paged = true)
        transitions.blocked(last, ViewerHorizontalSwipeDirection.Previous, pages, reading, paged = true)
        transitions.blocked(last, ViewerHorizontalSwipeDirection.Next, pages, reading, paged = false)
        transitions.blocked(last, ViewerHorizontalSwipeDirection.Next, pages, null, paged = true)
        assertNull(transitions.pending)
        val pendingPages = createViewerUiState(session, chapters, requiresResolution = { it.id == chapters[2].id }, series = reading).pages
        transitions.blocked(ViewerHorizontalSwipeTarget(2, 0), ViewerHorizontalSwipeDirection.Next, pendingPages, reading, paged = true)
        assertNull("pages still arriving", transitions.pending)
        transitions.blocked(last, ViewerHorizontalSwipeDirection.Next, pages, reading, paged = true)
        assertEquals(ViewerTransition.SeriesEnd(chapters[2].id), transitions.pending)
        assertEquals(ViewerChapterCard("Series · c4", null, null), viewerChapterCard(transitions.pending!!, pages, reading))
    }

    @Test fun `a crossing survives its destination restoring a saved page beyond the first (ADR 0254)`() {
        val transitions = ViewerChapterTransitions()
        transitions.moved(spot(0, 1))
        transitions.moved(spot(1, 0, count = 1, complete = false))
        val crossing = transitions.pending
        assertNotNull(crossing)
        transitions.moved(spot(1, 3, count = 6))
        assertEquals(crossing, transitions.pending)
        transitions.moved(spot(1, 4, count = 6))
        assertNull(transitions.pending)
    }

    @Test fun `leaving a vertical chapter into a paged one shows no card (ADR 0254)`() {
        val transitions = ViewerChapterTransitions()
        transitions.moved(spot(0, 1, paged = false))
        transitions.moved(spot(1, 0))
        assertNull(transitions.pending)
    }

    @Test fun `over any history of moves, jumps, mode switches, sessions and hiding, a real crossing shows one card and a jump shows none (ADR 0254)`() {
        val random = Random(254)
        repeat(500) { run ->
            val transitions = ViewerChapterTransitions()
            var current = ViewerSessionIdentity("s0")
            repeat(random.nextInt(20)) { step ->
                when (random.nextInt(4)) {
                    0 -> transitions.moved(spot(random.nextInt(3), random.nextInt(2), paged = random.nextBoolean()), current)
                    1 -> transitions.jump(chapters[random.nextInt(3)].id)
                    2 -> current = ViewerSessionIdentity("s$run-$step")
                    else -> transitions.visible(current, hidden = random.nextBoolean())
                }
            }
            val k = random.nextInt(2)
            val crossing = ViewerTransition.Crossed(chapters[k].id, chapters[k + 1].id)
            transitions.moved(spot(if (k == 0) 2 else 0, 0), current)
            transitions.moved(spot(k, 1), current)
            transitions.moved(spot(k + 1, 0), current)
            assertEquals("run $run", crossing, transitions.visible(current, hidden = false))
            assertNull("run $run hidden", transitions.visible(current, hidden = true))
            assertNull("run $run other session", transitions.visible(ViewerSessionIdentity("other"), hidden = false))
            assertEquals("run $run after hiding", crossing, transitions.visible(current, hidden = false))
            transitions.dismiss(crossing)
            transitions.moved(spot(k + 1, 0), current)
            assertNull("run $run dismissed", transitions.visible(current, hidden = false))
            transitions.moved(spot(k + 1, 1), current)
            transitions.moved(spot(k, 1), current)
            transitions.jump(chapters[k + 1].id)
            transitions.moved(spot(k + 1, 0), current)
            assertNull("run $run jump", transitions.visible(current, hidden = false))
        }
    }

    @Test fun `missing chapters read as one number or a range`() {
        assertEquals("Missing chapter 13", listOf(13..13).missingChaptersLabel())
        assertEquals("Missing chapters 13–14", listOf(13..14).missingChaptersLabel())
        assertEquals("Missing chapters 13, 15–16", listOf(13..13, 15..16).missingChaptersLabel())
    }

    @Test fun `a swipe from a chapter's last page shows the card with the missing chapter, which then fades (ADR 0254)`() {
        state.value = createViewerUiState(
            session, chapters, initialPageIndex = 1, initialMediaIndices = mapOf(chapters[1].id to 1), series = reading,
        )
        show()
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals(2, state.value.currentPageIndex)
        compose.onNodeWithText("Finished").assertIsDisplayed()
        compose.onNodeWithText("Missing chapter 3").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        compose.onNodeWithText("Missing chapter 3").assertDoesNotExist()
    }

    @Test fun `lifting the finger held through a crossing keeps the card, and the next touch-down dismisses it (ADR 0254)`() {
        state.value = createViewerUiState(
            session, chapters, initialPageIndex = 1, initialMediaIndices = mapOf(chapters[1].id to 1), series = reading,
        )
        show()
        compose.onRoot().performTouchInput { down(center) }
        state.value = createViewerUiState(session, chapters, initialPageIndex = 2, series = reading)
        compose.waitForIdle()
        compose.onNodeWithText("Missing chapter 3").assertIsDisplayed()
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle()
        compose.onNodeWithText("Missing chapter 3").assertIsDisplayed()
        compose.onRoot().performTouchInput { down(center) }
        compose.waitForIdle()
        compose.onNodeWithText("Missing chapter 3").assertDoesNotExist()
    }

    @Test fun `a swipe past the last chapter says there is no next chapter (ADR 0254)`() {
        state.value = createViewerUiState(
            session, chapters, initialPageIndex = 2, initialMediaIndices = mapOf(chapters[2].id to 1), series = reading,
        )
        show()
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals(2, state.value.currentPageIndex)
        compose.onNodeWithText("No next chapter").assertIsDisplayed()
    }

    private fun show() {
        compose.setContent {
            MaterialTheme {
                ViewerScreen(
                    uiState = state.value,
                    host = ViewerScreenHost(onAction = { state.value = reduceViewerState(state.value, it).state }),
                    config = ViewerScreenConfig(galleryReadingModes = chapters.associate { it.id to GalleryReadingMode.LEFT_TO_RIGHT }),
                )
            }
        }
        compose.waitForIdle()
    }
}
