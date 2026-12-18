package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.app.viewer.state.reduceViewerState
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.ImageRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerLandscapeControlsTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var viewer: ViewerTestState
    private val image = ImageRef(null, "/missing/landscape-controls.jpg", "image/jpeg")
    private val posts = (1..12).map { testPost(sourcePostId = "p$it").copy(preview = image, full = image, media = listOf(image)) }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land")
    fun `in landscape the slideshow button sits in the strip's row, beside the strip instead of over the media (ADR 0166)`() {
        val (button, strip) = showViewer()
        assertTrue("$button should share the strip's row $strip", button.center.y in strip.top..strip.bottom)
        assertTrue("$button should sit right of the strip $strip", button.left >= strip.right)
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-port")
    fun `in portrait the slideshow button stays above the strip (ADR 0166)`() {
        val (button, strip) = showViewer()
        assertTrue("$button should sit above the strip $strip", button.bottom <= strip.top)
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-port")
    fun `a reshown slideshow button fades in where it rests instead of sliding up (ADR 0166)`() {
        showViewer()
        compose.runOnIdle { viewer.onAction(ViewerAction.SetChromeVisible(false)) }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { viewer.onAction(ViewerAction.SetChromeVisible(true)) }
        var frames = 0
        while (compose.onAllNodesWithTag("viewer-slideshow").fetchSemanticsNodes().isEmpty() && frames++ < 10) compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        val fading = slideshowBounds()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(slideshowBounds(), fading)
    }

    private fun slideshowBounds() = compose.onNodeWithTag("viewer-slideshow").fetchSemanticsNode().boundsInRoot

    private fun showViewer(): Pair<Rect, Rect> {
        val session = ViewerSession(posts, ViewerLaunchContext("query", 0, ViewerStreamSource.SEARCH, 0), sessionId = "landscape-controls")
        viewer = ViewerTestState(reduceViewerState(ViewerUiState.Empty, session.toReplaceViewerSessionAction()).state)
        compose.setContent {
            MaterialTheme {
                ViewerScreen(uiState = viewer.value, chrome = viewer.chrome, host = ViewerScreenHost(onAction = viewer::onAction))
            }
        }
        compose.waitForIdle()
        val button = slideshowBounds()
        val strip = compose.onNodeWithTag("viewer-post-navigation-strip").fetchSemanticsNode().boundsInRoot
        return button to strip
    }
}
