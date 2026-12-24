package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.toPixelMap
import org.robolectric.annotation.GraphicsMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertFalse
import androidx.compose.ui.test.click
import androidx.compose.ui.test.pinch
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerPanel
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.app.viewer.state.createViewerUiState
import com.theoriacodex.app.viewer.state.reduceViewerState
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import coil.Coil
import androidx.test.core.app.ApplicationProvider
import android.graphics.drawable.BitmapDrawable
import android.graphics.Bitmap
import androidx.compose.ui.graphics.toArgb
import android.graphics.Color
import android.graphics.BitmapFactory
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import com.theoriacodex.app.testing.waitUntilSettled
import kotlinx.coroutines.CompletableDeferred
import org.junit.rules.TemporaryFolder
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerVerticalGalleryTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    private val page = ImageRef(url = null, localPath = "/missing/page.jpg", mime = "image/jpeg")
    private val gallery = Post(
        id = PostId(SourceKey.NHENTAI, "gallery"), preview = page, full = page,
        media = (1..6).map { page.copy(localPath = "/missing/page-$it.jpg") },
        pageUrl = null, width = 800, height = 1000, canonicalTags = emptyList(), rawTags = emptyList(),
        authorName = null, createdAtEpochMs = null,
    )
    private val next = gallery.copy(id = PostId(SourceKey.NHENTAI, "next"), media = listOf(page))
    private val actions = mutableListOf<ViewerAction>()
    private val state = ViewerTestState(createViewerUiState(ViewerSessionIdentity("vertical"), listOf(gallery, next)))

    @Before fun failImageLoads() { installFailingLoader() }
    @After fun resetCoil() = Coil.reset()

    private fun show(
        modes: Map<PostId, GalleryReadingMode> = mapOf(gallery.id to GalleryReadingMode.VERTICAL),
        returning: ViewerReturnTransition? = null,
    ) {
        compose.setContent {
            CompositionLocalProvider(LocalViewerReturnTransition provides returning) {
                MaterialTheme {
                    ViewerScreen(
                        uiState = state.value,
                        chrome = state.chrome,
                        host = ViewerScreenHost(onAction = { action ->
                            actions += action
                            state.onAction(action)
                        }),
                        config = ViewerScreenConfig(galleryReadingModes = modes),
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a vertical gallery closing into its card is gone once the backdrop is (ADR 0220)`() {
        val returning = ViewerReturnTransition()
        returning.openedFrom("grid", post = gallery.id)
        returning.begin(gallery.id)
        returning.recordBounds("grid", gallery.id, Rect(0f, 0f, 40f, 50f))
        returning.positioned("grid", gallery.id)
        show(returning = returning)
        val page = compose.onNodeWithContentDescription("Page 1").fetchSemanticsNode().boundsInRoot
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        val left = page.left.toInt().coerceAtLeast(0)
        val top = page.top.toInt().coerceAtLeast(0)
        val right = page.right.toInt().coerceAtMost(pixels.width) - 1
        val bottom = page.bottom.toInt().coerceAtMost(pixels.height) - 1
        val drawn = (left..right step 4).flatMap { x -> (top..bottom step 4).map { y -> pixels[x, y] } }.distinct()
        assertEquals("The pages are still drawn after the return landed: $drawn", 1, drawn.size)
    }

    @Test fun `scrolling a vertical gallery selects the page in view`() {
        show()
        compose.onNodeWithContentDescription("Page 1").assertIsDisplayed()
        repeat(3) { compose.onRoot().performTouchInput { swipeUp(startY = centerY, endY = top) } }
        compose.waitForIdle()
        assertEquals(0, state.value.currentPageIndex)
        assertTrue("selected page ${state.value.currentPage?.selectedMediaIndex}", (state.value.currentPage?.selectedMediaIndex ?: 0) > 0)
    }

    @Test fun `starting a slideshow in a zoomed vertical gallery lets the next touch stop it`() {
        show()
        compose.onRoot().performTouchInput {
            pinch(Offset(centerX - width * 0.1f, centerY), Offset(centerX + width * 0.1f, centerY),
                Offset(centerX - width * 0.4f, centerY), Offset(centerX + width * 0.4f, centerY))
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        state.onAction(ViewerAction.SetSlideshow(true))
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(FRAME_MS * 3)
        compose.waitForIdle()
        assertTrue(state.value.controls.slideshow)
        compose.onRoot().performTouchInput { click(Offset(centerX, centerY - height / 8f)) }
        compose.mainClock.advanceTimeBy(TAP_SETTLE_MS)
        assertFalse(state.value.controls.slideshow)
    }

    @Test fun `a sideways swipe in a vertical gallery moves to the next post (ADR 0168)`() {
        show()
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals(1, state.value.currentPageIndex)
    }

    @Test fun `pulling down at the top of a vertical gallery closes the Viewer (ADR 0168)`() {
        show()
        compose.onRoot().performTouchInput { swipeDown(startY = centerY - height / 4f, endY = centerY + height / 4f) }
        compose.waitForIdle()
        assertTrue(actions.any { it is ViewerAction.PrepareDismiss })
    }

    @Test fun `a pull that closes the Viewer leaves the media where it was let go (ADR 0288)`() {
        show()
        val page = compose.onNodeWithContentDescription("Page 1")
        val top = page.fetchSemanticsNode().positionInRoot.y
        compose.onRoot().performTouchInput { swipeDown(startY = centerY - height / 4f, endY = centerY + height / 4f) }
        compose.waitForIdle()
        assertTrue(actions.any { it is ViewerAction.Dismiss })
        assertTrue(page.fetchSemanticsNode().positionInRoot.y > top)
    }

    @Test fun `a vertical gallery page that only shows the post's preview tells the Viewer so (ADR 0178)`() {
        val remote = gallery.copy(
            preview = ImageRef(url = "https://e.test/thumb.jpg", localPath = null, mime = "image/jpeg"),
            full = null,
            media = (1..2).map { ImageRef(url = "https://e.test/page-$it.jpg", localPath = null, mime = "image/jpeg") },
        )
        val image = BitmapDrawable(
            ApplicationProvider.getApplicationContext<Application>().resources,
            Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888),
        )
        installDrawableLoader { url -> if (url.endsWith("thumb.jpg")) image else error("No page in tests: $url") }
        val remoteState = ViewerTestState(createViewerUiState(ViewerSessionIdentity("vertical"), listOf(remote)))
        val seen = mutableListOf<ViewerAction>()
        compose.setContent {
            MaterialTheme {
                ViewerScreen(
                    uiState = remoteState.value,
                    chrome = remoteState.chrome,
                    host = ViewerScreenHost(onAction = { action -> seen += action; remoteState.onAction(action) }),
                    config = ViewerScreenConfig(galleryReadingModes = mapOf(remote.id to GalleryReadingMode.VERTICAL)),
                )
            }
        }

        compose.runOnIdle {
            val ready = seen.filterIsInstance<ViewerAction.MediaReady>()
                .filter { it.key == ViewerMediaKey(remote.id, 0) && it.ready }
            assertTrue(ready.isNotEmpty())
            assertTrue(ready.all { it.previewFallback })
        }
        val first = compose.onNodeWithContentDescription("Page 1").fetchSemanticsNode().size
        assertEquals("the preview does not reshape the page (ADR 0345)", first.width * 1000 / 800f, first.height.toFloat(), 1f)
    }

    @Test fun `a page that fails to load in a vertical gallery is reported to the Viewer`() {
        show()
        compose.runOnIdle { assertEquals(ViewerMediaKey(gallery.id, 0), state.value.mediaError?.mediaKey) }
    }

    @Test fun `a vertical gallery resumes its saved page once its pages resolve`() {
        val session = ViewerSessionIdentity("resume")
        val sparse = gallery.copy(media = listOf(page), mediaCount = gallery.media.size)
        val recorded = mutableListOf<Int>()
        state.value = createViewerUiState(
            session, listOf(sparse, next), requiresResolution = { it.id == gallery.id }, initialMediaIndices = mapOf(gallery.id to 4),
        )
        compose.setContent {
            MaterialTheme {
                ViewerScreen(
                    uiState = state.value,
                    chrome = state.chrome,
                    host = ViewerScreenHost(
                        onAction = state::onAction,
                        onVisibleMediaChanged = { post, number, _ -> if (post.id == gallery.id) recorded += number },
                    ),
                    config = ViewerScreenConfig(galleryReadingModes = mapOf(gallery.id to GalleryReadingMode.VERTICAL)),
                )
            }
        }
        compose.runOnIdle { state.onAction(ViewerAction.ResolutionCompleted(session, gallery)) }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(4, state.value.currentPage?.selectedMediaIndex)
            assertTrue("recorded $recorded", recorded.isNotEmpty() && recorded.all { it == 5 })
        }
    }

    @Test fun `a vertical gallery opened at its first page reports it again once its pages resolve`() {
        val session = ViewerSessionIdentity("first")
        val sparse = gallery.copy(media = listOf(page), mediaCount = gallery.media.size)
        val reported = mutableListOf<Int>()
        state.value = createViewerUiState(session, listOf(sparse, next), requiresResolution = { it.id == gallery.id })
        compose.setContent {
            MaterialTheme {
                ViewerScreen(
                    uiState = state.value,
                    chrome = state.chrome,
                    host = ViewerScreenHost(
                        onAction = state::onAction,
                        onVisibleMediaChanged = { post, _, _ -> if (post.id == gallery.id) reported += post.media.size },
                    ),
                    config = ViewerScreenConfig(galleryReadingModes = mapOf(gallery.id to GalleryReadingMode.VERTICAL)),
                )
            }
        }
        compose.runOnIdle { state.onAction(ViewerAction.ResolutionCompleted(session, gallery)) }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals("reported page counts $reported", gallery.media.size, reported.lastOrNull()) }
    }

    @Config(qualifiers = "w411dp-h891dp")
    @Test fun `a chapter reopens where the reader left it inside its page (ADR 0192)`() {
        val land = installGatedLoader(width = 100, height = 400)
        state.value = createViewerUiState(
            ViewerSessionIdentity("offset"), listOf(gallery, next), initialMediaIndices = mapOf(gallery.id to 2),
            series = ViewerSeries.Reading(GalleryReadingMode.VERTICAL, pageFractions = mapOf(gallery.id to ViewerPageFraction(2, 0.5f))),
        )
        show()
        compose.runOnIdle { land() }
        compose.waitForIdle()

        val page = compose.onNodeWithContentDescription("Page 3").fetchSemanticsNode()
        val line = compose.onRoot().fetchSemanticsNode().size.height / 3f
        assertEquals(0.5f, (line - page.positionInRoot.y) / page.size.height, 0.02f)
        assertEquals(2, state.value.currentPage?.selectedMediaIndex)
    }

    @Config(qualifiers = "w411dp-h891dp")
    @Test fun `a chapter whose pages arrive after it opens still reopens inside its page (ADR 0192)`() {
        val land = installGatedLoader(width = 100, height = 400)
        val session = ViewerSessionIdentity("arriving")
        state.value = createViewerUiState(
            session, listOf(gallery.copy(media = listOf(page)), next), requiresResolution = { it.id == gallery.id },
            initialMediaIndices = mapOf(gallery.id to 2),
            series = ViewerSeries.Reading(GalleryReadingMode.VERTICAL, pageFractions = mapOf(gallery.id to ViewerPageFraction(2, 0.5f))),
        )
        show()
        compose.runOnIdle { state.onAction(ViewerAction.ResolutionCompleted(session, gallery)) }
        compose.waitForIdle()
        compose.runOnIdle { land() }
        compose.waitForIdle()

        val shown = compose.onNodeWithContentDescription("Page 3").fetchSemanticsNode()
        val line = compose.onRoot().fetchSemanticsNode().size.height / 3f
        assertEquals(0.5f, (line - shown.positionInRoot.y) / shown.size.height, 0.02f)
    }

    @Config(qualifiers = "w411dp-h891dp")
    @Test fun `a chapter left on its first page restores onto that page, not onto the cover shown while it loads (ADR 0192)`() {
        val land = installGatedLoader(width = 100, height = 400)
        val session = ViewerSessionIdentity("first-page")
        state.value = createViewerUiState(
            session, listOf(gallery.copy(media = emptyList(), full = null, galleryLengthUnknown = true), next),
            requiresResolution = { it.id == gallery.id },
            series = ViewerSeries.Reading(GalleryReadingMode.VERTICAL, pageFractions = mapOf(gallery.id to ViewerPageFraction(0, 0.5f))),
        )
        show()
        compose.runOnIdle { land() }
        compose.mainClock.advanceTimeBy(FRAME_MS * 10)
        compose.waitForIdle()
        compose.runOnIdle { state.onAction(ViewerAction.ResolutionCompleted(session, gallery)) }
        compose.mainClock.advanceTimeBy(FRAME_MS * 10)
        compose.waitForIdle()

        val shown = compose.onNodeWithContentDescription("Page 1").fetchSemanticsNode()
        val line = compose.onRoot().fetchSemanticsNode().size.height / 3f
        assertEquals(0.5f, (line - shown.positionInRoot.y) / shown.size.height, 0.02f)
    }

    @Config(qualifiers = "w411dp-h891dp")
    @Test fun `a chapter left near the top of its page reopens with that page first on screen (ADR 0192)`() {
        val land = installGatedLoader(width = 100, height = 400)
        state.value = createViewerUiState(
            ViewerSessionIdentity("near-top"), listOf(gallery, next), initialMediaIndices = mapOf(gallery.id to 2),
            series = ViewerSeries.Reading(GalleryReadingMode.VERTICAL, pageFractions = mapOf(gallery.id to ViewerPageFraction(2, 0.05f))),
        )
        show()
        compose.runOnIdle { land() }
        compose.waitForIdle()

        assertEquals(0f, compose.onNodeWithContentDescription("Page 3").fetchSemanticsNode().positionInRoot.y, 1f)
    }

    @Config(qualifiers = "w411dp-h891dp")
    @Test fun `a saved fraction for another page is dropped and the page shown reports at once (ADR 0192)`() {
        val reported = mutableListOf<Pair<Int, Float?>>()
        state.value = createViewerUiState(
            ViewerSessionIdentity("other-page"), listOf(gallery, next), initialMediaIndices = mapOf(gallery.id to 3),
            series = ViewerSeries.Reading(GalleryReadingMode.VERTICAL, pageFractions = mapOf(gallery.id to ViewerPageFraction(2, 0.5f))),
        )
        compose.setContent {
            MaterialTheme {
                ViewerScreen(
                    uiState = state.value,
                    chrome = state.chrome,
                    host = ViewerScreenHost(
                        onAction = state::onAction,
                        onVisibleMediaChanged = { post, number, offset -> if (post.id == gallery.id) reported += number to offset },
                    ),
                    config = ViewerScreenConfig(galleryReadingModes = mapOf(gallery.id to GalleryReadingMode.VERTICAL)),
                )
            }
        }
        compose.waitForIdle()
        compose.onRoot().performTouchInput {
            down(Offset(centerX, centerY))
            repeat(12) { moveBy(Offset(0f, -height / 10f)) }
        }
        compose.waitForIdle()

        assertTrue("reported $reported", reported.first() == (4 to null) && reported.any { it.first == 5 })
        compose.onRoot().performTouchInput { up() }
    }

    @Config(qualifiers = "w411dp-h891dp")
    @Test fun `scrolling inside a chapter's page reports how far into the page the reader is (ADR 0192)`() {
        val land = installGatedLoader(width = 100, height = 400)
        val reported = mutableListOf<Pair<Int, Float?>>()
        state.value = createViewerUiState(
            ViewerSessionIdentity("report"), listOf(gallery, next), series = ViewerSeries.Reading(GalleryReadingMode.VERTICAL),
        )
        compose.setContent {
            MaterialTheme {
                ViewerScreen(
                    uiState = state.value,
                    chrome = state.chrome,
                    host = ViewerScreenHost(
                        onAction = state::onAction,
                        onVisibleMediaChanged = { post, number, offset -> if (post.id == gallery.id) reported += number to offset },
                    ),
                    config = ViewerScreenConfig(galleryReadingModes = mapOf(gallery.id to GalleryReadingMode.VERTICAL)),
                )
            }
        }
        compose.runOnIdle { land() }
        compose.waitForIdle()
        compose.onRoot().performTouchInput { swipeUp(startY = centerY + height / 8f, endY = centerY - height / 8f) }
        compose.waitForIdle()

        val (number, offset) = reported.last()
        assertEquals(1, number)
        assertEquals("measured before the page painted", null, reported.first().second)
        assertTrue("reported $reported", offset != null && offset > TOP_OF_PAGE && offset < 1f)
    }

    @Config(qualifiers = "w411dp-h891dp")
    @Test fun `a push up on a chapter still loading its pages stays on the chapter and shows it loading (ADR 0168)`() {
        val session = ViewerSessionIdentity("loading")
        val cover = gallery.copy(media = emptyList(), full = null, galleryLengthUnknown = true)
        state.value = createViewerUiState(
            session, listOf(cover, next), requiresResolution = { it.id == gallery.id }, series = ViewerSeries.Reading(GalleryReadingMode.VERTICAL),
        )
        show(mapOf(gallery.id to GalleryReadingMode.VERTICAL, next.id to GalleryReadingMode.VERTICAL))
        compose.onNodeWithContentDescription("Loading pages").assertIsDisplayed()
        compose.onNodeWithText("Next").assertDoesNotExist()

        compose.onRoot().performTouchInput { swipeUp(startY = centerY + height / 4f, endY = centerY - height / 4f) }
        compose.waitForIdle()

        assertEquals(0, state.value.currentPageIndex)
        assertEquals(null, state.value.controls.panel)
        compose.runOnIdle { state.onAction(ViewerAction.ResolutionCompleted(session, gallery)) }
        compose.onNodeWithContentDescription("Loading pages").assertDoesNotExist()
    }

    @Config(qualifiers = "w411dp-h891dp")
    @Test fun `a chapter whose pages failed offers Next again, and a loading one still closes on a pull down (ADR 0168)`() {
        val session = ViewerSessionIdentity("failing")
        state.value = createViewerUiState(
            session, listOf(gallery.copy(media = emptyList(), full = null, galleryLengthUnknown = true), next),
            requiresResolution = { it.id == gallery.id }, series = ViewerSeries.Reading(GalleryReadingMode.VERTICAL),
        )
        show(mapOf(gallery.id to GalleryReadingMode.VERTICAL, next.id to GalleryReadingMode.VERTICAL))

        compose.onRoot().performTouchInput { swipeDown(startY = centerY - height / 4f, endY = centerY + height / 4f) }
        compose.waitForIdle()
        assertTrue(actions.any { it is ViewerAction.PrepareDismiss })

        compose.runOnIdle {
            state.onAction(ViewerAction.ResolutionFailed(session, gallery.id, "offline", recoverable = true))
        }
        compose.onNodeWithText("Next").assertExists()
        compose.onNodeWithContentDescription("Loading pages").assertDoesNotExist()
    }

    @Config(qualifiers = "w411dp-h891dp")
    @Test fun `a push up that began on a loading chapter stays on it when its pages arrive mid-swipe (ADR 0168)`() {
        val session = ViewerSessionIdentity("arriving")
        state.value = createViewerUiState(
            session, listOf(gallery.copy(media = emptyList(), full = null, galleryLengthUnknown = true), next), requiresResolution = { it.id == gallery.id },
            series = ViewerSeries.Reading(GalleryReadingMode.VERTICAL),
        )
        show(mapOf(gallery.id to GalleryReadingMode.VERTICAL, next.id to GalleryReadingMode.VERTICAL))

        compose.onRoot().performTouchInput {
            down(Offset(centerX, centerY + height / 4f))
            repeat(10) { moveBy(Offset(0f, -height / 20f)) }
        }
        compose.runOnIdle { state.onAction(ViewerAction.ResolutionCompleted(session, gallery)) }
        compose.waitForIdle()
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle()

        assertEquals(0, state.value.currentPageIndex)
    }

    @Test fun `opening and closing the overview keeps a vertical gallery's scroll position`() {
        show()
        repeat(2) { compose.onRoot().performTouchInput { swipeUp(startY = centerY, endY = top) } }
        compose.waitForIdle()
        val before = pagePosition()
        assertTrue("scrolled past page 1: $before", before.first > 1)
        compose.runOnIdle { state.onAction(ViewerAction.SetOverviewVisible(true)) }
        compose.onNodeWithText("Vertical").assertIsDisplayed()
        compose.runOnIdle { state.onAction(ViewerAction.SetOverviewVisible(false)) }
        compose.waitForIdle()
        assertEquals(before, pagePosition())
    }

    private fun pagePosition(): Pair<Int, Float> {
        val page = (1..gallery.media.size).first { runCatching { compose.onNodeWithContentDescription("Page $it").assertIsDisplayed() }.isSuccess }
        return page to compose.onNodeWithContentDescription("Page $page").fetchSemanticsNode().positionInRoot.y
    }

    @Test fun `a failed page's Retry goes through the Viewer's shared retry`() {
        show()
        compose.onNode(hasText("Retry") and hasAnyAncestor(hasContentDescription("Page 1"))).performClick()
        assertTrue(actions.any { it is ViewerAction.RetryMedia })
    }

    @Test fun `a failed page taller than the screen shows its Retry on screen`() {
        val strips = gallery.copy(width = 690, height = 16_000)
        state.value = createViewerUiState(ViewerSessionIdentity("tall"), listOf(strips, next))
        show()
        val screen = compose.onRoot().getUnclippedBoundsInRoot()
        val retry = compose.onNode(hasText("Retry") and hasAnyAncestor(hasContentDescription("Page 1"))).getUnclippedBoundsInRoot()
        assertTrue("Retry at ${retry.top}..${retry.bottom} on a screen to ${screen.bottom}", retry.top >= screen.top && retry.bottom <= screen.bottom)
    }

    @Test fun `picking a page shorter than a third of the screen keeps it selected`() {
        val strips = gallery.copy(width = 3000, height = 400, media = (1..30).map { page.copy(localPath = "/missing/strip-$it.jpg") })
        state.value = createViewerUiState(ViewerSessionIdentity("short"), listOf(strips, next))
        show()
        compose.runOnIdle { state.onAction(ViewerAction.SelectMedia(10)) }
        compose.waitForIdle()
        assertEquals(10, state.value.currentPage?.selectedMediaIndex)
    }

    @Test fun `pages resizing as they load leave the selected page alone`() {
        val land = installGatedLoader(width = 300, height = 100)
        show()
        compose.runOnIdle { state.onAction(ViewerAction.SelectMedia(3)) }
        compose.waitForIdle()
        actions.clear()
        compose.runOnIdle { land() }
        compose.waitForIdle()
        assertEquals(emptyList<ViewerAction>(), actions.filterIsInstance<ViewerAction.SelectMedia>())
        assertEquals(3, state.value.currentPage?.selectedMediaIndex)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `pages lay out at their files' sizes before painting, so painting moves nothing (ADR 0345)`() {
        val sizes = listOf(300 to 900, 600 to 200, 400 to 400, 600 to 200, 300 to 900, 400 to 400)
        val files = sizes.mapIndexed { index, (width, height) ->
            folder.newFile("page-$index.png").apply {
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
        }
        val sized = gallery.copy(media = files.map { page.copy(localPath = it.path, mime = "image/png") })
        state.value = createViewerUiState(ViewerSessionIdentity("sized"), listOf(sized, next))
        val gate = CompletableDeferred<Unit>()
        val decoded = ConcurrentHashMap.newKeySet<String>()
        installDrawableLoader { path ->
            gate.await()
            BitmapDrawable(null, BitmapFactory.decodeFile(path) ?: error("No fixture at $path")).also { decoded += path }
        }
        show()
        fun shown() = (1..sizes.size).mapNotNull { number ->
            compose.onAllNodes(hasContentDescription("Page $number")).fetchSemanticsNodes().firstOrNull()?.let { Triple(number, it.positionInRoot.y, it.size) }
        }
        fun fits() = shown().all { (number, _, size) ->
            val (width, height) = sizes[number - 1]
            abs(size.height - size.width * height / width) <= 1
        }
        compose.waitUntilSettled(5_000) { fits() }
        compose.runOnIdle { state.onAction(ViewerAction.SelectMedia(3)) }
        compose.waitUntilSettled(5_000) { shown().any { it.first == 4 } && fits() }
        val before = shown()
        assertTrue("pages above the selected one are on screen: $before", before.any { it.first < 4 })
        compose.runOnIdle { gate.complete(Unit) }
        compose.waitUntilSettled(5_000) { before.all { (number) -> files[number - 1].path in decoded } }
        compose.waitForIdle()
        assertEquals(before, shown())
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a page whose file lands while the reader stays put is sized before it paints (ADR 0345)`() {
        val late = File(folder.root, "late.png")
        val pages = gallery.copy(media = listOf(page.copy(localPath = late.path, mime = "image/png")) + gallery.media.drop(1))
        state.value = createViewerUiState(ViewerSessionIdentity("late"), listOf(pages, next))
        installGatedLoader(width = 10, height = 10)
        show()
        val bitmap = Bitmap.createBitmap(600, 200, Bitmap.Config.ARGB_8888)
        late.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        compose.waitUntilSettled(5_000) {
            val size = compose.onNodeWithContentDescription("Page 1").fetchSemanticsNode().size
            abs(size.height - size.width / 3) <= 1
        }
        assertEquals(0, state.value.currentPage?.selectedMediaIndex)
    }

    @Test fun `a page whose media declares its size lays out at it from the first frame, with no file to read (ADR 0345)`() {
        val declared = gallery.copy(media = gallery.media.mapIndexed { index, ref -> ref.copy(width = 600, height = 200 * (index + 1)) })
        state.value = createViewerUiState(ViewerSessionIdentity("declared"), listOf(declared, next))
        installGatedLoader(width = 10, height = 10)
        show()
        val sizes = (1..2).map { compose.onNodeWithContentDescription("Page $it").fetchSemanticsNode().size }
        assertEquals(listOf(true, true), sizes.mapIndexed { index, size -> abs(size.height - size.width * (index + 1) / 3) <= 1 })
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a strip scaled to fit one bitmap paints edge to edge without changing its height (ADR 0345)`() {
        val file = folder.newFile("tall.png").apply { outputStream().use { filled(72, 4000, Color.RED).compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val gate = CompletableDeferred<Unit>()
        installDrawableLoader { gate.await(); BitmapDrawable(null, filled(28, 1553, Color.RED)) }
        val ref = page.copy(localPath = file.path, mime = "image/png")
        state.value = createViewerUiState(ViewerSessionIdentity("tall"), listOf(gallery.copy(media = listOf(ref, ref)), next))
        show()
        fun height() = compose.onNodeWithContentDescription("Page 1").fetchSemanticsNode().size.let { it.height to it.width * 4000 / 72 }
        fun top() = compose.onRoot().captureToImage().toPixelMap().let { Color.red(it[it.width / 2, 2].toArgb()) }
        compose.waitUntilSettled(5_000) { height().let { (height, file) -> abs(height - file) <= 1 } }
        val laidOut = height()
        assertEquals(0, top())
        compose.runOnIdle { gate.complete(Unit) }
        compose.waitUntilSettled(5_000) { state.value.currentMedia?.ready == true }
        assertEquals(laidOut, height())
        assertTrue("the strip reaches the page's top edge", top() > 0)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a strip stays sharp when a refresh changes only its page's details (ADR 0313)`() {
        val file = folder.newFile("strip.png").apply { outputStream().use { filled(800, 1200, Color.BLUE).compress(Bitmap.CompressFormat.PNG, 100, it) } }
        installDrawableLoader(sampled = true) { BitmapDrawable(null, filled(200, 300, Color.RED)) }
        val ref = page.copy(localPath = file.path, mime = "image/png")
        val strip = gallery.copy(media = listOf(ref, ref))
        val session = ViewerSessionIdentity("strip")
        state.value = createViewerUiState(session, listOf(strip, next))
        show()
        fun sharp() = compose.onRoot().captureToImage().toPixelMap().let { it[it.width / 2, it.height / 2].toArgb() } == Color.BLUE
        compose.waitUntilSettled(5_000) { sharp() }

        val detailed = ref.copy(width = 800, height = 1200)
        compose.runOnIdle { state.onAction(ViewerAction.ResolutionCompleted(session, strip.copy(media = listOf(detailed, detailed)))) }
        compose.waitForIdle()
        assertEquals(800, state.value.currentMedia?.ref?.width)
        assertTrue("the strip is sharp after the refresh", sharp())
    }

    @Test fun `a page that has painted keeps its shape when the rest of its gallery resolves (ADR 0345)`() {
        installDrawableLoader { BitmapDrawable(null, Bitmap.createBitmap(100, 300, Bitmap.Config.ARGB_8888)) }
        val session = ViewerSessionIdentity("growing")
        val sparse = gallery.copy(media = gallery.media.take(1), mediaCount = gallery.media.size)
        state.value = createViewerUiState(session, listOf(sparse, next), requiresResolution = { it.id == gallery.id })
        show()
        fun shape() = compose.onNodeWithContentDescription("Page 1").fetchSemanticsNode().size.let { it.height.toFloat() / it.width }
        compose.waitUntilSettled(5_000) { shape() > 2.9f }
        compose.runOnIdle { state.onAction(ViewerAction.ResolutionCompleted(session, gallery)) }
        compose.waitForIdle()
        assertEquals(gallery.media.size, state.value.currentPage?.media?.size)
        assertEquals(3f, shape(), 0.02f)
    }

    private fun filled(width: Int, height: Int, color: Int) = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    @Test fun `the selected page offers TalkBack the gallery's zoom and information`() {
        show()
        fun zoomLabels() = compose.onNodeWithContentDescription("Page 1").fetchSemanticsNode()
            .config[SemanticsActions.CustomActions].map { it.label }.filter { "zoom" in it.lowercase() }
        assertEquals(listOf("Zoom in"), zoomLabels())
        compose.onNodeWithContentDescription("Page 1").fetchSemanticsNode().config[SemanticsActions.CustomActions]
            .single { it.label == "Zoom in" }.action()
        compose.waitForIdle()
        assertEquals(listOf("Reset zoom"), zoomLabels())
        compose.onNodeWithContentDescription("Page 1").performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(ViewerAction.ShowPanel(ViewerPanel.INFO) in actions)
    }

    @Test fun `a narrower screen pulls a zoomed pan back inside the pages`() {
        val zoomed = ViewerVerticalGalleryState(LazyListState()).apply {
            resize(2400)
            transform(zoomBy = 2f, focusX = 0f, focusY = 0f, panBy = -2400f)
        }
        assertEquals(2400f, zoomed.panX)
        zoomed.resize(1080)
        assertEquals(1080f, zoomed.panX)
    }

    @Test fun `the overview switches a gallery's reading mode`() {
        val chosen = mutableListOf<Pair<PostId, GalleryReadingMode>>()
        state.onAction(ViewerAction.SetOverviewVisible(true))
        compose.setContent {
            MaterialTheme {
                ViewerScreen(
                    uiState = state.value,
                    chrome = state.chrome,
                    host = ViewerScreenHost(
                        onAction = state::onAction,
                        onGalleryReadingModeSelected = { id, mode -> chosen += id to mode },
                    ),
                )
            }
        }
        compose.onNodeWithText("Left to right").assertIsDisplayed()
        compose.onNodeWithText("Right to left").assertIsDisplayed()
        compose.onNodeWithText("Vertical").performClick()
        assertEquals(listOf(gallery.id to GalleryReadingMode.VERTICAL), chosen)
    }

    @Test fun `a gallery with animated pages offers no vertical mode`() {
        val animated = gallery.copy(media = listOf(page, page.copy(localPath = "/missing/clip.mp4", mime = "video/mp4")))
        state.value = reduceViewerState(
            createViewerUiState(ViewerSessionIdentity("animated"), listOf(animated)), ViewerAction.SetOverviewVisible(true),
        ).state
        compose.setContent {
            MaterialTheme { ViewerScreen(uiState = state.value, chrome = state.chrome, host = ViewerScreenHost(onAction = {})) }
        }
        compose.onNodeWithText("Right to left").assertIsDisplayed()
        assertEquals(0, compose.onAllNodes(hasText("Vertical")).fetchSemanticsNodes().size)
    }

    private companion object {
        const val FRAME_MS = 16L
        const val TAP_SETTLE_MS = 500L
    }
}

private const val TOP_OF_PAGE = 0.19f
