package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.theoriacodex.app.viewer.ViewerOwnerTestData.gif
import com.theoriacodex.app.viewer.ViewerOwnerTestData.image
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerPanel
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.app.viewer.state.reduceViewerState
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w891dp-h411dp-land-mdpi")
class ViewerInfoPanelTest {
    @get:Rule val compose = createComposeRule()

    private var closed = 0
    private lateinit var scope: CoroutineScope

    @Test fun `on a sideways phone Info is an undimmed panel at the right, closed by its button (ADR 0356)`() {
        compose.setContent { MaterialTheme { AdaptiveViewerInfo({ closed++ }) { close -> Box(Modifier.fillMaxSize().testTag("info")) { close?.invoke() } } } }
        val info = compose.onNodeWithTag("info").fetchSemanticsNode().boundsInRoot
        assertEquals(891f, info.right, 1f)
        assertEquals(400f, info.width, 1f)
        assertEquals(0f, ShadowDialog.getLatestDialog().window!!.attributes.dimAmount)
        compose.onNodeWithContentDescription("Close info").performClick()
        compose.runOnIdle { assertEquals(1, closed) }
    }

    @Test fun `the picture moves beside an open Info on a sideways phone and back when it closes (ADR 0356)`() {
        val viewer = show(post("a", media = listOf(gif("a.gif"))))
        assertEquals(891f, viewerRight(), 1f)
        openInfo(viewer)
        assertEquals(491f, viewerRight(), 1f)
        compose.onNodeWithContentDescription("Close info").performClick()
        compose.waitForIdle()
        assertEquals(891f, viewerRight(), 1f)
    }

    @Test fun `the vertical reader keeps its width under an open Info, so its place holds (ADR 0356)`() {
        val post = post("pages", media = listOf(image("1.jpg"), image("2.jpg")))
        val viewer = show(post, ViewerScreenConfig(galleryReadingModes = mapOf(post.id to GalleryReadingMode.VERTICAL)))
        fun pageWidth() = compose.onNodeWithContentDescription("Page 1").fetchSemanticsNode().size.width
        val width = pageWidth()
        openInfo(viewer)
        assertEquals(width, pageWidth())
    }

    @Test fun `turning the phone keeps what is typed in the tag filter of an open Info (ADR 0356)`() {
        val viewer = show(post("a", media = listOf(gif("a.gif"))).copy(canonicalTags = List(40) { "tag $it" }))
        openInfo(viewer)
        compose.onNodeWithContentDescription("Filter tags").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("tag 37")
        listOf(IntSize(411, 891), IntSize(891, 411)).forEach { size ->
            compose.runOnIdle { window.containerSize = size }
            compose.waitForIdle()
            compose.onNode(hasSetTextAction() and hasText("tag 37")).assertIsDisplayed()
        }
    }

    @Test fun `typing in the tag filter on a sideways phone shows matching tags instead of the search row (ADR 0356)`() {
        openInfo(show(post("a", media = listOf(gif("a.gif"))).copy(canonicalTags = List(40) { "tag $it" })))
        compose.onNodeWithContentDescription("Filter tags").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("tag 37")
        compose.onNode(searchButton).assertIsDisplayed()
        keyboard(height = 260)
        compose.onNode(searchButton).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
        val match = compose.onNode(hasText("tag 37") and hasSetTextAction().not()).fetchSemanticsNode().boundsInRoot
        assertTrue("$match is above the keyboard", match.bottom <= 411f - 260f)
        keyboard(height = 0)
        compose.onNode(searchButton).assertIsDisplayed()
    }

    @Test fun `letters typed while the filter moves to the top on a sideways phone are all kept (ADR 0356)`() {
        openInfo(show(post("a", media = listOf(gif("a.gif"))).copy(canonicalTags = List(40) { "tag $it" })))
        compose.onNodeWithContentDescription("Filter tags").performClick()
        keyboard(height = 260)
        val type = checkNotNull(compose.onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsActions.InsertTextAtCursor].action)
        compose.runOnIdle {
            scope.launch {
                withFrameNanos {}
                type(AnnotatedString("a"))
                yield()
                type(AnnotatedString("g"))
            }
            type(AnnotatedString("t"))
        }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).assert(hasText("tag"))
    }

    private val searchButton = hasText("Search") and hasClickAction()

    private fun keyboard(height: Int) {
        compose.runOnIdle {
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, height))
                .setVisible(WindowInsetsCompat.Type.ime(), height > 0)
            ViewCompat.dispatchApplyWindowInsets(ShadowDialog.getLatestDialog().window!!.decorView, insets.build())
        }
        compose.waitForIdle()
    }

    private val window = object : WindowInfo {
        override val isWindowFocused = true
        override var containerSize by mutableStateOf(IntSize(891, 411))
    }

    private fun show(post: Post, config: ViewerScreenConfig = ViewerScreenConfig()): ViewerTestState {
        val viewer = ViewerTestState(reduceViewerState(ViewerUiState.Empty, session("info", listOf(post)).toReplaceViewerSessionAction()).state)
        compose.setContent {
            scope = rememberCoroutineScope()
            CompositionLocalProvider(LocalWindowInfo provides window) {
                MaterialTheme { ViewerScreen(viewer.value, viewer.chrome, ViewerScreenHost(onAction = viewer::onAction), config = config) }
            }
        }
        return viewer
    }

    private fun openInfo(viewer: ViewerTestState) {
        compose.runOnIdle { viewer.onAction(ViewerAction.ShowPanel(ViewerPanel.INFO)) }
        compose.waitForIdle()
    }

    private fun viewerRight() = compose.onAllNodesWithContentDescription("Media actions", useUnmergedTree = true).onFirst().fetchSemanticsNode().boundsInRoot.right
}
