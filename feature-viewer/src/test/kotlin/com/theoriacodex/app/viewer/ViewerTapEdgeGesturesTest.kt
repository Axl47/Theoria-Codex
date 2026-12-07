package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.VideoQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerTapEdgeGesturesTest {
    @get:Rule val compose = createComposeRule()
    private val transform = mutableStateOf(ViewerTransformState())
    private val controls = mutableStateOf(ViewerRendererControls(true, true, false, true, 1f, 0L, 0L))
    private val mode = mutableStateOf(GalleryReadingMode.LEFT_TO_RIGHT)
    private val turns = mutableListOf<ViewerHorizontalSwipeDirection>()
    private val swipes = mutableListOf<ViewerHorizontalSwipeDirection>()
    private var chromeToggles = 0
    private var infoOpened = 0

    @Test fun `a tap on a side turns the page toward it, and the centre only toggles the chrome (ADR 0254)`() {
        showGallery()
        tapAt(0.9f)
        tapAt(0.1f)
        tapAt(0.5f)
        compose.runOnIdle {
            assertEquals(listOf(ViewerHorizontalSwipeDirection.Next, ViewerHorizontalSwipeDirection.Previous), turns)
            assertEquals(1, chromeToggles)
        }
        mode.value = GalleryReadingMode.RIGHT_TO_LEFT
        tapAt(0.9f)
        compose.runOnIdle { assertEquals(ViewerHorizontalSwipeDirection.Previous, turns.last()) }
    }

    @Test fun `a tap while the chrome is shown only hides it, and so does a tap on a zoomed page (ADR 0254)`() {
        showGallery()
        controls.value = controls.value.copy(chromeVisible = true)
        tapAt(0.9f)
        compose.runOnIdle {
            assertEquals(emptyList<ViewerHorizontalSwipeDirection>(), turns)
            assertEquals(1, chromeToggles)
            controls.value = controls.value.copy(chromeVisible = false)
            transform.value = ViewerTransformState(zoom = 2f)
        }
        tapAt(0.9f)
        compose.runOnIdle {
            assertEquals(emptyList<ViewerHorizontalSwipeDirection>(), turns)
            assertEquals(2, chromeToggles)
        }
    }

    @Test fun `the chrome counts as shown for a tap while the timeline stage still lags behind it (ADR 0254)`() {
        showGallery()
        controls.value = controls.value.copy(chromeVisible = true, showControls = false)
        tapAt(0.9f)
        compose.runOnIdle {
            assertEquals(emptyList<ViewerHorizontalSwipeDirection>(), turns)
            assertEquals(1, chromeToggles)
        }
        val labels = compose.onNodeWithContentDescription("Media actions").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsActions.CustomActions].map { it.label }
        assertTrue("Hide controls" in labels)
    }

    @Test fun `a double tap, a swipe, a zoomed pan, a diagonal flick and a long press never turn by tap (ADR 0254)`() {
        showGallery()
        val page = compose.onNodeWithContentDescription("Media actions")
        page.performTouchInput { doubleClick(Offset(width * 0.9f, height * 0.5f)) }
        settle()
        compose.runOnIdle {
            assertEquals(0, chromeToggles)
            assertTrue(transform.value.isZoomed)
            transform.value = ViewerTransformState()
        }
        page.performTouchInput { swipeLeft() }
        settle()
        page.performTouchInput { longClick(Offset(width * 0.9f, height * 0.5f)) }
        settle()
        compose.runOnIdle {
            assertEquals(listOf(ViewerHorizontalSwipeDirection.Next), swipes)
            assertEquals(1, infoOpened)
            transform.value = ViewerTransformState(zoom = 2f)
        }
        page.performTouchInput { swipe(Offset(width * 0.9f, height * 0.5f), Offset(width * 0.3f, height * 0.5f)) }
        settle()
        compose.runOnIdle { transform.value = ViewerTransformState() }
        page.performTouchInput { swipe(Offset(width * 0.75f, 100f), Offset(width * 0.75f + 40f, 136f), 100) }
        settle()
        compose.runOnIdle {
            assertEquals(emptyList<ViewerHorizontalSwipeDirection>(), turns)
            assertEquals(1, chromeToggles)
        }
    }

    @Test fun `a page that is not a turnable still offers no tap zones (ADR 0254)`() {
        showGallery(turnable = false)
        tapAt(0.9f)
        compose.runOnIdle {
            assertEquals(emptyList<ViewerHorizontalSwipeDirection>(), turns)
            assertEquals(1, chromeToggles)
        }
    }

    @Test fun `a page behind an extensionless address still turns by tap and by TalkBack (ADR 0254)`() {
        showGallery(url = "https://example.test/pages/1234")
        tapAt(0.9f)
        compose.runOnIdle { assertEquals(listOf(ViewerHorizontalSwipeDirection.Next), turns) }
        val labels = compose.onNodeWithContentDescription("Media actions").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsActions.CustomActions].map { it.label }
        assertTrue("Next page" in labels && "Previous page" in labels)
    }

    @Test fun `a move that first passes the touch slop on the lift does not turn (ADR 0254)`() {
        showGallery()
        compose.onNodeWithContentDescription("Media actions").performTouchInput {
            down(Offset(width * 0.9f, height * 0.5f))
            updatePointerTo(0, Offset(width * 0.9f - 40f, height * 0.5f - 36f))
            up()
        }
        settle()
        compose.runOnIdle { assertEquals(emptyList<ViewerHorizontalSwipeDirection>(), turns) }
    }

    private fun tapAt(x: Float) {
        compose.onNodeWithContentDescription("Media actions").performTouchInput { click(Offset(width * x, height * 0.5f)) }
        settle()
    }

    private fun settle() {
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
    }

    private fun showGallery(turnable: Boolean = true, url: String = "https://example.test/media.jpg") {
        val media = ImageRef(url, null, if (url.endsWith(".jpg")) "image/jpeg" else null)
        val post = testPost(full = media, media = listOf(media, media))
        val events = viewerRendererEvents(null, ViewerMediaKey(post.id, 0), 0L, {}, {}, {}, visit = { -1L })
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(360.dp, 500.dp).viewerGestures(
                    ViewerGestureConfig(enabled = !transform.value.isZoomed),
                    object : ViewerGestureHandler {
                        override fun onPress() = Unit
                        override fun onHorizontalDrag(displacement: Float) = Unit
                        override fun onHorizontalRelease(displacement: Float, velocity: Float) {
                            viewerSwipeDecision(displacement, displacement, velocity, 1000f, 400f)?.let(swipes::add)
                        }
                        override fun onDismissDrag(x: Float, y: Float, height: Float) = Unit
                        override fun onDismissRelease(velocityY: Float) = Unit
                        override fun onInfoSwipe() = Unit
                        override fun onGestureEnd() = Unit
                        override fun onLevelLimit() = Unit
                        override fun onScrubStart() = Unit
                        override fun onScrubEnd() = Unit
                    },
                )) {
                    ViewerMediaPage(
                        post, media, 0, controls.value, events, transform, { transform.value = it },
                        ViewerMediaLayout(false, false, false), ViewerVideoOptions(VideoQuality.AUTO, null, null, "Unavailable", false),
                        ViewerVideoPositions(), null, ViewerImageSession(), null, { if (it is ViewerAction.ShowPanel) infoOpened++ },
                        {}, { chromeToggles++ }, null,
                        pageTurn = ViewerPageTurn(mode.value, turnable, turns::add),
                    )
                }
            }
        }
    }
}
