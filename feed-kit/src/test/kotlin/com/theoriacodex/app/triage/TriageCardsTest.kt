package com.theoriacodex.app.triage

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.theoriacodex.app.media.noMediaDurationStateForPost
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.search.searchMediaTestTag
import coil.Coil
import coil.ImageLoader
import coil.decode.DataSource
import coil.request.SuccessResult
import coil.size.Size
import android.graphics.drawable.ColorDrawable
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CopyOnWriteArrayList
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.ui.components.FeedCardEnvironment
import com.theoriacodex.app.ui.components.FeedImagePreloadTest
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.app.viewer.LocalViewerReturnTransition
import com.theoriacodex.app.viewer.ViewerReturnTransition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TriageCardsTest {
    @get:Rule val compose = createComposeRule()

    private val top = testPost(sourcePostId = "top")
    private val next = testPost(sourcePostId = "next")
    private val visible = mutableSetOf<PostId>()
    private val environment = FeedCardEnvironment(
        null, mutableStateOf(emptySet()), mutableStateOf(emptyMap()), noMediaDurationStateForPost, {},
        { post, shown -> if (shown) visible += post.id else visible -= post.id }, { _, _ -> },
    )
    private val drag = TriageDrag()

    private val viewerReturn = ViewerReturnTransition()

    private fun showCards(commitPx: Float = 100f, footer: (@Composable (Post) -> Unit)? = null) = compose.setContent {
        MaterialTheme {
            CompositionLocalProvider(LocalViewerReturnTransition provides viewerReturn) {
                Box(Modifier.fillMaxSize().background(Color.Red)) {
                    TriageCards(
                        TriageDeckState(posts = listOf(top, next)), drag, TriageCardSupport(environment, null, null),
                        SwipeThresholds(commitPx = commitPx, flingPx = 100f, cuePx = 10f), ratioFloor = 0.5f, footer = footer, onOpen = {},
                    )
                }
            }
        }
    }

    private fun cardShowingAt(x: Int, y: Int): Float = compose.onRoot().captureToImage().toPixelMap()[x, y].let { maxOf(1f - it.red, it.green, it.blue) }

    @Test
    fun `the next card shows only as far as the top card has travelled`() {
        showCards(commitPx = 4_000f)
        val behindTopCardEdge = 30
        val middle = 400
        compose.runOnIdle { drag.dragBy(Offset(200f, 0f), Offset(200f, 0f)) }
        assertTrue("a short drag leaves the next card nearly unseen", cardShowingAt(behindTopCardEdge, middle) < 0.1f)

        compose.runOnIdle { drag.dragBy(Offset(3_800f, 0f), Offset(4_000f, 0f)) }
        assertTrue("a full drag shows the next card", cardShowingAt(behindTopCardEdge, middle) > 0.3f)
    }

    @Test
    @Config(application = FeedImagePreloadTest.WifiApplication::class)
    fun `the next three pictures load before a drag, at the card's width rather than a grid column's`() {
        val asked = CopyOnWriteArrayList<Pair<String, Size>>()
        Coil.setImageLoader(
            ImageLoader.Builder(ApplicationProvider.getApplicationContext<Application>()).components {
                add { chain ->
                    asked += chain.request.data.toString() to chain.size
                    SuccessResult(ColorDrawable(), chain.request, DataSource.NETWORK)
                }
            }.build(),
        )
        val posts = (0..5).map { n ->
            testPost(sourcePostId = "$n").copy(preview = ImageRef("https://cdn.test/$n.jpg", null, "image/jpeg"), full = null, width = 100, height = 100)
        }
        val deck = TriageDeckState(posts = posts, elsewhere = setOf(posts[2].id))
        compose.setContent {
            MaterialTheme {
                TriageCards(
                    deck, drag, TriageCardSupport(environment, null, null),
                    SwipeThresholds(commitPx = 100f, flingPx = 100f, cuePx = 10f), ratioFloor = 0.5f, onOpen = {},
                )
            }
        }

        compose.waitUntilSettled(5_000L) { asked.map { it.first }.toSet().size == 4 }
        assertEquals(listOf(0, 1, 3, 4).map { "https://cdn.test/$it.jpg" }.toSet(), asked.map { it.first }.toSet())
        assertEquals(setOf(Size(400, 400)), asked.map { it.second }.toSet())
        Coil.reset()
    }

    @Test
    fun `dragging redraws the cards without recomposing them`() {
        var compositions = 0
        showCards { compositions++ }
        compose.runOnIdle { drag.dragBy(Offset(5f, 0f), Offset(5f, 0f)) }
        compose.waitForIdle()
        val afterStart = compositions
        repeat(20) { step -> compose.runOnIdle { drag.dragBy(Offset(3f, 0f), Offset(8f + step * 3f, 0f)) } }
        compose.waitForIdle()
        assertEquals(afterStart, compositions)
    }

    @Test
    fun `the next card is a visible feed card while the top card is dragged and gone at rest`() {
        showCards()
        compose.runOnIdle { assertEquals(setOf(top.id), visible) }

        compose.runOnIdle { drag.dragBy(Offset(20f, 0f), Offset(20f, 0f)) }
        compose.runOnIdle { assertEquals(setOf(top.id, next.id), visible) }

        compose.runOnIdle { drag.dragBy(Offset(-20f, 0f), Offset.Zero) }
        compose.runOnIdle { assertEquals(setOf(top.id), visible) }
    }

    @Test
    fun `each shown card carries its own footer`() {
        showCards(footer = { post -> Text("footer ${post.id.sourcePostId}") })
        compose.onNodeWithText("footer top").assertExists()
        compose.onNodeWithText("footer next").assertDoesNotExist()

        compose.runOnIdle { drag.dragBy(Offset(20f, 0f), Offset(20f, 0f)) }
        compose.onNodeWithText("footer next").assertExists()
        assertEquals(2, compose.onAllNodesWithTag(TRIAGE_CARD_FOOTER_TAG).fetchSemanticsNodes().size)
    }

    @Test
    @Config(qualifiers = "w500dp-h360dp-land-mdpi")
    fun `a card beside its details fills the height and shows the whole picture at any shape (ADR 0355)`() {
        val shapes = listOf(1_920 to 800, 1_000 to 1_000, 900 to 1_600, 100 to 2_000)
        var shown by mutableStateOf(shapes.first())
        compose.setContent {
            key(shown) {
                val post = testPost(sourcePostId = "top", width = shown.first, height = shown.second)
                TriageCards(
                    TriageDeckState(posts = listOf(post)), drag, TriageCardSupport(environment, null, null),
                    SwipeThresholds(commitPx = 100f, flingPx = 100f, cuePx = 10f), ratioFloor = null, onOpen = {},
                )
            }
        }
        shapes.forEach { shape ->
            compose.runOnIdle { shown = shape }
            val card = compose.onNodeWithTag(searchCardTestTag(top.id)).fetchSemanticsNode().boundsInWindow
            val picture = compose.onNodeWithTag(searchMediaTestTag(top.id), useUnmergedTree = true).fetchSemanticsNode().boundsInWindow
            assertEquals("the card is short for $shape", 344f, card.height, 1f)
            assertTrue("$picture leaves the card $card", picture.left >= card.left && picture.right <= card.right && picture.top >= card.top && picture.bottom <= card.bottom)
            assertEquals("$shape is cropped", shape.first.toFloat() / shape.second, picture.width / picture.height, 0.02f)
            assertTrue("$shape touches neither pair of edges", picture.width > card.width - 2f || picture.height > card.height - 2f)
        }
    }

    @Test
    @Config(qualifiers = "w500dp-h360dp-land-mdpi")
    fun `a picture of unknown size gets the whole card (ADR 0355)`() {
        val unsized = testPost(sourcePostId = "top", width = null, height = null)
        compose.setContent {
            TriageCards(
                TriageDeckState(posts = listOf(unsized)), drag, TriageCardSupport(environment, null, null),
                SwipeThresholds(commitPx = 100f, flingPx = 100f, cuePx = 10f), ratioFloor = null, onOpen = {},
            )
        }
        val card = compose.onNodeWithTag(searchCardTestTag(top.id)).fetchSemanticsNode().boundsInWindow
        assertEquals(card, compose.onNodeWithTag(searchMediaTestTag(top.id), useUnmergedTree = true).fetchSemanticsNode().boundsInWindow)
    }

    @Test
    fun `turning the phone keeps the card's media, so it plays on (ADR 0355)`() {
        var ratioFloor by mutableStateOf<Float?>(0.5f)
        compose.setContent {
            TriageCards(
                TriageDeckState(posts = listOf(top)), drag, TriageCardSupport(environment, null, null),
                SwipeThresholds(commitPx = 100f, flingPx = 100f, cuePx = 10f), ratioFloor = ratioFloor, onOpen = {},
            )
        }
        fun picture() = compose.onNodeWithTag(searchMediaTestTag(top.id), useUnmergedTree = true).onChildren().onFirst().fetchSemanticsNode().id
        val upright = picture()
        compose.runOnIdle { ratioFloor = null }
        assertEquals(upright, picture())
    }

    @Test
    fun `a Viewer opened from the top card closes into that card (ADR 0220)`() {
        showCards()
        compose.onNodeWithTag(searchCardTestTag(top.id)).performClick()
        compose.runOnIdle { viewerReturn.begin(top.id) }
        compose.waitForIdle()

        val card = compose.onNodeWithTag(searchCardTestTag(top.id)).fetchSemanticsNode().boundsInWindow
        val target = checkNotNull(viewerReturn.targetBounds) { "The card never answered the return" }
        assertTrue("The return lands in $target, outside the card $card", card.contains(target.center))
    }
}
