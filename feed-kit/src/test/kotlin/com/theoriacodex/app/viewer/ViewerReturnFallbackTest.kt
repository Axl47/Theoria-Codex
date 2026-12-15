package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.components.AdaptivePostGrid
import com.theoriacodex.domain.model.PostId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerReturnFallbackTest {
    @get:Rule val compose = createComposeRule()

    private val posts = (0 until 60).map { testPost(sourcePostId = "$it") }
    private val transition = ViewerReturnTransition()
    private val feed = ViewerReturnTestFeed()
    private val cardBounds = mutableMapOf<PostId, Rect>()
    private lateinit var grid: LazyStaggeredGridState

    @Test fun `Back from a post the grid does not hold scrolls to the post it followed and keeps the slide-down exit (ADR 0131)`() {
        closeOnto(testPost(sourcePostId = "queued").id, fallback = posts[40].id)
        compose.runOnIdle {
            val visible = grid.layoutInfo.visibleItemsInfo.map { it.index }
            assertTrue("The grid should show post 40, not $visible", 40 in visible)
            assertNull(transition.targetBounds)
        }
    }

    @Test fun `a grid that holds the returning post targets its card, not the fallback (ADR 0131)`() {
        closeOnto(posts[50].id, fallback = posts[10].id)
        compose.runOnIdle {
            assertNotNull(transition.targetBounds)
            assertEquals(cardBounds[posts[50].id], transition.targetBounds)
        }
    }

    private fun closeOnto(returnTo: PostId, fallback: PostId) {
        var origin: String? = null
        compose.setContent {
            CompositionLocalProvider(LocalViewerReturnTransition provides transition) {
                feed.Content {
                    grid = rememberLazyStaggeredGridState()
                    AdaptivePostGrid(posts, grid, Modifier.width(360.dp).height(500.dp)) {
                        items(posts) { post ->
                            val gridId = LocalViewerReturnGrid.current
                            origin = gridId
                            Box(Modifier.height(150.dp).onGloballyPositioned {
                                val bounds = it.boundsInWindow(clipBounds = false)
                                cardBounds[post.id] = bounds
                                transition.recordBounds(gridId, post.id, bounds)
                            })
                        }
                    }
                }
            }
        }
        compose.runOnIdle { transition.openedFrom(origin, post = posts[0].id) }
        feed.closeViewerOnto(compose, transition, returnTo, fallback)
    }
}
