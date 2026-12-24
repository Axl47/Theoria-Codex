package com.theoriacodex.app.viewer

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerMediaError
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.app.viewer.state.readThroughIndex
import com.theoriacodex.app.viewer.state.reduceViewerState
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w800dp-h400dp-land-mdpi")
class ViewerSpreadTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var state: ViewerTestState
    private val read = mutableListOf<Int>()
    private val chosen = mutableListOf<PageLayout>()
    private val id = PostId(SourceKey.NHENTAI, "spreads")

    @Test
    fun `the label names the pair on the first frame, before the pager is registered (ADR 0328)`() {
        compose.mainClock.autoAdvance = false
        show(widths = listOf(40, 40), layout = PageLayout.SPREAD)
        assertTrue(compose.onAllNodesWithText("1–2 / 2", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `a swipe moves by a pair, the wide page stays alone and the label names the pair (ADR 0328)`() {
        show(widths = listOf(40, 40, 120, 40, 40), layout = PageLayout.SPREAD)
        assertShown(selected = 0, label = "1–2 / 5")
        turn(forward = true)
        assertShown(selected = 2, label = "3 / 5")
        turn(forward = true)
        assertShown(selected = 3, label = "4–5 / 5")
        turn(forward = false)
        assertShown(selected = 2, label = "3 / 5")
    }

    @Test
    fun `keeping the cover alone pairs from the second page`() {
        show(widths = listOf(40, 40, 40), layout = PageLayout.SPREAD_COVER_ALONE)
        assertShown(selected = 0, label = "1 / 3")
        turn(forward = true)
        assertShown(selected = 1, label = "2–3 / 3")
    }

    @Test
    fun `turning back onto a pair that then splits keeps the page next to where the reader came from (ADR 0328)`() {
        show(widths = listOf(40, 40, 40, 120, 40), layout = PageLayout.SPREAD)
        compose.runOnIdle { state.onAction(ViewerAction.SelectMedia(4)) }
        assertShown(selected = 4, label = "5 / 5")
        turn(forward = false)
        assertShown(selected = 3, label = "4 / 5")
        turn(forward = false)
        assertShown(selected = 2, label = "3 / 5")
    }

    @Test
    fun `right to left puts the first page of a pair on the right`() {
        show(widths = listOf(40, 40), layout = PageLayout.SPREAD, mode = GalleryReadingMode.RIGHT_TO_LEFT)
        assertShown(selected = 0, label = "1–2 / 2")
        val first = compose.onNodeWithContentDescription("spreads, page 1").fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithContentDescription("spreads, page 2").fetchSemanticsNode().boundsInRoot
        assertTrue("$first $second", first.left >= second.right - 1f)
    }

    @Test
    fun `pages stay paired under the finger until the turn ends (ADR 0328)`() {
        show(widths = listOf(40, 40, 40, 40), layout = PageLayout.SPREAD)
        assertShown(selected = 0, label = "1–2 / 4")
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.8f, centerY))
            moveTo(Offset(width * 0.4f, centerY))
        }
        settle()
        fail(page = 3)
        compose.onNodeWithContentDescription("spreads, page 4").assertExists()
        compose.onRoot().performTouchInput {
            moveTo(Offset(width * 0.2f, centerY))
            up()
        }
        settle()
        assertShown(selected = 2, label = "3 / 4")
    }

    @Test
    fun `a page that has failed stays single after a retry and a refreshed address (ADR 0328)`() {
        show(widths = listOf(40, 40), layout = PageLayout.SPREAD)
        assertShown(selected = 0, label = "1–2 / 2")
        fail(page = 1)
        assertShown(selected = 0, label = "1 / 2")
        turn(forward = true)
        compose.runOnIdle { state.onAction(ViewerAction.RetryMedia) }
        turn(forward = false)
        assertShown(selected = 0, label = "1 / 2")
        compose.runOnIdle {
            val post = state.value.currentPage!!.post
            val moved = post.media.map { it.copy(localPath = null, url = File(it.localPath!!).toURI().toString()) }
            state.onAction(ViewerAction.ResolutionCompleted(state.value.session!!, post.copy(media = moved, full = moved.first())))
        }
        settle()
        assertShown(selected = 0, label = "1 / 2")
    }

    @Test
    fun `a cover standing in for a gallery passes no facts to the real first page (ADR 0328)`() {
        val cover = ImageRef("https://example.test/cover.jpg", null, "image/jpeg")
        val standIn = Post(
            id = id, preview = cover, full = null, pageUrl = null, width = 40, height = 60,
            canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
        )
        val session = ViewerSession(listOf(standIn), ViewerLaunchContext("query", 0, ViewerStreamSource.SEARCH, 0), sessionId = "cover")
        state = ViewerTestState(reduceViewerState(ViewerUiState.Empty, session.toReplaceViewerSessionAction()).state)
        val failed = ViewerMediaError.Recoverable(ViewerMediaKey(id, 0), "Could not load this page")
        state.onAction(ViewerAction.MediaFailed(state.value.session!!, failed, state.value.currentPage!!.media[0].loadGeneration))
        assertTrue(state.value.currentPage!!.media[0].everFailed)
        val pages = listOf(cover.copy(url = "https://example.test/1.jpg"), cover.copy(url = "https://example.test/2.jpg"))
        state.onAction(ViewerAction.ResolutionCompleted(state.value.session!!, standIn.copy(full = pages.first(), media = pages)))
        assertTrue(!state.value.currentPage!!.media[0].everFailed)
    }

    @Test
    fun `a pair counts as read once both pages have painted, and never reads shorter once split (ADR 0342)`() {
        show(widths = listOf(40, 40), layout = PageLayout.SPREAD)
        assertShown(selected = 0, label = "1–2 / 2")
        compose.waitUntilSettled(5_000) { read.lastOrNull() == 2 }
        fail(page = 1)
        assertShown(selected = 0, label = "1 / 2")
        assertEquals(2, read.last())
    }

    @Test
    fun `a chapter left on a pair holding its last page restarts from the beginning (ADR 0342)`() {
        show(widths = listOf(40, 40, 40, 40), layout = PageLayout.SPREAD)
        turn(forward = true)
        compose.waitUntilSettled(5_000) { read.lastOrNull() == 4 }
        val page = state.value.currentPage!!
        assertEquals(2, page.selectedMediaIndex)
        assertEquals(0, ViewerScreenConfig().entryMediaIndex(page, ViewerSeries.Reading(GalleryReadingMode.LEFT_TO_RIGHT)))
    }

    @Test
    fun `the next spread is fetched and decoded whole (ADR 0342)`() {
        show(widths = listOf(40, 40, 40, 40, 40, 40), layout = PageLayout.SPREAD)
        val requests = viewerPrefetchAction(
            state.value.pages, state.value.currentMedia?.key, swipeTarget = null, pageLayout = { PageLayout.SPREAD },
        ).requests
        assertEquals(listOf(2, 3, 4, 5), requests.map { it.key.mediaIndex })
        assertEquals(listOf(true, true, false, false), requests.map { it.decode })
        assertEquals(listOf(true, true, true, true), requests.map { it.recordShape })
        val single = viewerPrefetchAction(state.value.pages, state.value.currentMedia?.key, swipeTarget = null).requests
        assertTrue(single.none { it.recordShape })
    }

    @Test
    fun `moving off a read pair drops its record (ADR 0342)`() {
        show(widths = listOf(40, 40, 40, 40), layout = PageLayout.SPREAD)
        compose.waitUntilSettled(5_000) { read.lastOrNull() == 2 }
        compose.runOnIdle {
            state.onAction(ViewerAction.SelectMedia(2))
            state.onAction(ViewerAction.SelectMedia(0))
            assertEquals(0, state.value.currentPage?.readThroughIndex)
        }
    }

    @Test
    fun `a series read in landscape offers the page layout in its overview (ADR 0328)`() {
        show(widths = listOf(40, 40), layout = PageLayout.SINGLE, series = ViewerSeries.Reading(GalleryReadingMode.LEFT_TO_RIGHT))
        compose.runOnIdle { state.onAction(ViewerAction.SetOverviewVisible(true)) }
        compose.waitUntilSettled(5_000) { compose.onAllNodesWithText("Two pages").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Cover alone").performClick()
        compose.runOnIdle { assertEquals(listOf(PageLayout.SPREAD_COVER_ALONE), chosen) }
    }

    @Test
    fun `a gallery outside a series offers the page layout too (ADR 0328)`() {
        show(widths = listOf(40, 40), layout = PageLayout.SINGLE)
        compose.runOnIdle { state.onAction(ViewerAction.SetOverviewVisible(true)) }
        compose.waitUntilSettled(5_000) { compose.onAllNodesWithText("Two pages").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Two pages").performClick()
        compose.runOnIdle { assertEquals(listOf(PageLayout.SPREAD), chosen) }
    }

    @Test
    fun `vertical reading offers no page layout (ADR 0328)`() {
        show(
            widths = listOf(40, 40), layout = PageLayout.SPREAD, mode = GalleryReadingMode.VERTICAL,
            series = ViewerSeries.Reading(GalleryReadingMode.VERTICAL),
        )
        compose.runOnIdle { state.onAction(ViewerAction.SetOverviewVisible(true)) }
        compose.waitUntilSettled(5_000) { compose.onAllNodesWithText("Vertical").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Two pages").assertDoesNotExist()
    }

    @Test
    fun `a chapter of one page offers no page layout (ADR 0328)`() {
        show(widths = listOf(40), layout = PageLayout.SPREAD, series = ViewerSeries.Reading(GalleryReadingMode.LEFT_TO_RIGHT))
        compose.runOnIdle { state.onAction(ViewerAction.SetOverviewVisible(true)) }
        compose.waitUntilSettled(5_000) { compose.onAllNodesWithText("Left to right").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Two pages").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    fun `portrait keeps a saved spread single and offers no layout (ADR 0328)`() {
        show(widths = listOf(40, 40), layout = PageLayout.SPREAD, series = ViewerSeries.Reading(GalleryReadingMode.LEFT_TO_RIGHT))
        assertShown(selected = 0, label = "1 / 2")
        compose.onNodeWithContentDescription("spreads, page 2").assertDoesNotExist()
        compose.runOnIdle { state.onAction(ViewerAction.SetOverviewVisible(true)) }
        compose.waitUntilSettled(5_000) { compose.onAllNodesWithText("Left to right").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Two pages").assertDoesNotExist()
    }

    @Test
    fun `a gallery with no two images side by side offers no page layout (ADR 0328)`() {
        show(widths = listOf(40, 40, 40), layout = PageLayout.SINGLE, videos = setOf(1))
        compose.runOnIdle { state.onAction(ViewerAction.SetOverviewVisible(true)) }
        compose.waitUntilSettled(5_000) { compose.onAllNodesWithText("Left to right").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Two pages").assertDoesNotExist()
    }

    private fun fail(page: Int) {
        compose.runOnIdle {
            val key = ViewerMediaKey(id, page)
            val generation = state.value.currentPage!!.media[page].loadGeneration
            val error = ViewerMediaError.Recoverable(key, "Could not load this page")
            state.onAction(ViewerAction.MediaFailed(state.value.session!!, error, generation))
        }
        settle()
    }

    private fun turn(forward: Boolean) {
        compose.onRoot().performTouchInput {
            if (forward) swipeLeft(startX = width * 0.8f, endX = width * 0.2f) else swipeRight(startX = width * 0.2f, endX = width * 0.8f)
        }
        settle()
    }

    private fun assertShown(selected: Int, label: String) {
        compose.runOnIdle { assertEquals(selected, state.value.currentPage?.selectedMediaIndex) }
        compose.waitUntilSettled(5_000) {
            compose.onAllNodesWithText(label, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun settle() {
        compose.waitForIdle()
    }

    private fun show(
        widths: List<Int>, layout: PageLayout, mode: GalleryReadingMode = GalleryReadingMode.LEFT_TO_RIGHT, series: ViewerSeries? = null,
        videos: Set<Int> = emptySet(),
    ) {
        val folder = ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
        val pages = widths.mapIndexed { index, width ->
            val file = File(folder, "spread-$index-$width.png")
            file.outputStream().use { Bitmap.createBitmap(width, 60, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
            ImageRef(null, file.path, if (index in videos) "video/mp4" else "image/png")
        }
        val post = Post(
            id = id, preview = pages.first(), full = pages.first(), pageUrl = null, width = 40, height = 60,
            canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null, media = pages,
        )
        val session = ViewerSession(listOf(post), ViewerLaunchContext("query", 0, ViewerStreamSource.SEARCH, 0), sessionId = "spreads", series = series)
        state = ViewerTestState(reduceViewerState(ViewerUiState.Empty, session.toReplaceViewerSessionAction()).state)
        state.onAction(ViewerAction.SetChromeVisible(true))
        compose.setContent {
            MaterialTheme {
                ViewerScreen(
                    uiState = state.value,
                    chrome = state.chrome,
                    host = ViewerScreenHost(
                        onAction = state::onAction, onVisibleMediaChanged = { _, viewed, _ -> read += viewed },
                        onPageLayoutSelected = { _, picked -> chosen += picked },
                    ),
                    config = ViewerScreenConfig(
                        galleryReadingModes = mapOf(id to mode), pageLayouts = mapOf(id to layout),
                    ),
                )
            }
        }
        settle()
    }
}
