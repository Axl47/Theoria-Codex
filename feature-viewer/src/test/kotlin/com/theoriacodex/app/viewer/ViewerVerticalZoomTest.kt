package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import coil.Coil
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.app.viewer.state.reduceViewerState
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w400dp-h800dp-port")
class ViewerVerticalZoomTest {
    @get:Rule val compose = createComposeRule()

    @Before fun failImageLoads() { installFailingLoader() }
    @After fun resetCoil() = Coil.reset()

    @Test fun `a pinch during a double-tap zoom keeps the scale the fingers reached`() {
        val gallery = ViewerVerticalGalleryState(LazyListState()).apply { resize(1_000) }
        lateinit var scope: CoroutineScope
        compose.setContent { scope = rememberCoroutineScope() }
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { scope.launch { gallery.animateZoomToggle(Offset(500f, 500f)) } }
        compose.mainClock.advanceTimeBy(100)
        assertTrue("scale ${gallery.scale}", gallery.scale > 1f && gallery.scale < 2f)

        compose.runOnUiThread { gallery.transform(1.3f, 500f, 500f, 0f) }
        val pinched = gallery.scale
        compose.mainClock.advanceTimeBy(1_000)

        assertEquals(pinched, gallery.scale, 0.001f)
    }

    @Test fun `a double tap left alone zooms all the way in and back out`() {
        val gallery = ViewerVerticalGalleryState(LazyListState()).apply { resize(1_000) }
        lateinit var scope: CoroutineScope
        compose.setContent { scope = rememberCoroutineScope() }
        listOf(2f, 1f).forEach { expected ->
            compose.runOnUiThread { scope.launch { gallery.animateZoomToggle(Offset(500f, 500f)) } }
            compose.waitForIdle()
            assertEquals(expected, gallery.scale, 0.001f)
        }
    }

    @Test fun `a tap that was waiting when the controls hid themselves leaves them hidden`() {
        val pages = List(3) { ImageRef(null, "/missing/$it.jpg", "image/jpeg") }
        val gallery = testPost(sourcePostId = "gallery").copy(preview = pages.first(), full = pages.first(), media = pages)
        val session = ViewerSession(listOf(gallery), ViewerLaunchContext("query", 0, ViewerStreamSource.SEARCH, 0), sessionId = "vertical")
        val state = ViewerTestState(reduceViewerState(ViewerUiState.Empty, session.toReplaceViewerSessionAction()).state)
        compose.setContent {
            MaterialTheme {
                ViewerScreen(
                    uiState = state.value, chrome = state.chrome, host = ViewerScreenHost(onAction = { state.onAction(it) }),
                    config = ViewerScreenConfig(galleryReadingModes = mapOf(gallery.id to GalleryReadingMode.VERTICAL)),
                )
            }
        }
        compose.runOnIdle { state.onAction(ViewerAction.SetChromeVisible(true)) }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false

        compose.onRoot().performTouchInput { click(Offset(centerX, centerY - height / 8f)) }
        compose.runOnUiThread { state.onAction(ViewerAction.SetChromeVisible(false)) }
        compose.mainClock.advanceTimeBy(1_000)

        assertFalse(state.chrome.value.visible)
    }
}
