package com.theoriacodex.app.viewer

import android.app.Application
import android.app.PictureInPictureParams
import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.app.viewer.state.reduceViewerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, qualifiers = "w400dp-h800dp-port")
class ViewerPictureInPictureChromeTest {
    @get:Rule val compose = createComposeRule()
    private val host by lazy { Robolectric.buildActivity(PictureInPictureHostActivity::class.java).setup().get() }

    @Test fun `the rotate button fades in where it rests after a landscape picture-in-picture window, like the rest of the controls (ADR 0166)`() {
        val viewer = ViewerTestState(reduceViewerState(ViewerUiState.Empty, session("pip", listOf(post("a"), post("b"))).toReplaceViewerSessionAction()).state)
        compose.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                orientation = if (host.inPictureInPicture) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
            }
            CompositionLocalProvider(LocalContext provides host, LocalConfiguration provides configuration) {
                MaterialTheme { ViewerScreen(viewer.value, viewer.chrome, ViewerScreenHost(onAction = viewer::onAction)) }
            }
        }
        compose.waitForIdle()
        val settled = rotateBrightness()

        compose.runOnIdle { host.inPictureInPicture = true }
        compose.waitForIdle()
        assertEquals("picture-in-picture shows no controls", 0, rotateButtons())

        compose.mainClock.autoAdvance = false
        compose.runOnIdle { host.inPictureInPicture = false }
        var frames = 0
        while (rotateButtons() == 0 && frames++ < MAX_FRAMES) compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        val returning = rotateBrightness()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        assertTrue("the button returned at $returning of its settled $settled at once instead of fading in", returning < settled / 2)
        assertEquals(settled, rotateBrightness(), 0.01f)
    }

    private fun rotateButtons() = compose.onAllNodesWithTag(VIEWER_ROTATE_TAG).fetchSemanticsNodes().size

    private fun rotateBrightness(): Float {
        val pixels = compose.onNodeWithTag(VIEWER_ROTATE_TAG).captureToImage().toPixelMap()
        return (0 until pixels.width).maxOf { x -> (0 until pixels.height).maxOf { y -> pixels[x, y].red } }
    }

    class PictureInPictureHostActivity : ViewerHostActivity() {
        var inPictureInPicture by mutableStateOf(false)
        override val viewerPictureInPictureActive get() = inPictureInPicture
        override val viewerAutoPictureInPicture by lazy { ViewerAutoPictureInPicture(this) }
        override val viewerRotation = ViewerRotationState()
        override val keepViewerPlayingOnPause = false
        override fun requestViewerPictureInPicture(params: PictureInPictureParams) = false
    }

    private companion object {
        const val MAX_FRAMES = 30
    }
}
