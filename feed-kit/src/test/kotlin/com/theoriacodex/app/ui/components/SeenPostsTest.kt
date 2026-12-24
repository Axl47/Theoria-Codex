package com.theoriacodex.app.ui.components

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import kotlinx.coroutines.runBlocking
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SeenPostsTest {
    @get:Rule val compose = createComposeRule()
    private val posts = (0..5).map { testPost(sourcePostId = "p$it") }
    private val written = CopyOnWriteArrayList<PostId>()

    @Test fun `a card counts as seen only with at least half of it inside the viewport, at either edge (ADR 0152)`() {
        compose.setContent { Grid(eligible = posts.map { it.id }.toSet()) { written += it } }

        compose.runOnIdle { assertEquals(listOf("p1", "p2"), written.map { it.sourcePostId }.sorted()) }
    }

    @Test fun `only posts that are new while the visit shows their card are written (ADR 0152)`() {
        compose.setContent { Grid(eligible = setOf(posts[2].id)) { written += it } }

        compose.runOnIdle { assertEquals(listOf(posts[2].id), written.toList()) }
    }

    @Test fun `a post marked unread again during the visit is written again (ADR 0152)`() {
        var eligible by mutableStateOf(setOf(posts[2].id))
        compose.setContent { Grid(eligible) { written += it } }
        compose.waitForIdle()

        compose.runOnIdle { eligible = emptySet() }
        compose.waitForIdle()
        compose.runOnIdle { eligible = setOf(posts[2].id) }

        compose.runOnIdle { assertEquals(listOf(posts[2].id, posts[2].id), written.toList()) }
    }

    @Test fun `a post marked unread again after the visit showed it is written again without scrolling back (ADR 0152)`() {
        var eligible by mutableStateOf(setOf(posts[0].id))
        lateinit var grid: LazyStaggeredGridState
        compose.setContent { grid = Grid(eligible, offset = 0.dp) { written += it } }
        compose.waitForIdle()

        compose.runOnIdle { runBlocking { grid.scrollToItem(4) } }
        compose.runOnIdle { eligible = setOf(posts[5].id) }
        compose.waitForIdle()
        compose.runOnIdle { eligible = setOf(posts[0].id, posts[5].id) }

        compose.runOnIdle { assertEquals(listOf(posts[0].id, posts[5].id, posts[0].id), written.toList()) }
    }

    @Test fun `a card the visit showed before it was new is written once it turns new, wherever the grid is (ADR 0152)`() {
        var eligible by mutableStateOf(setOf(posts[2].id))
        lateinit var grid: LazyStaggeredGridState
        compose.setContent { grid = Grid(eligible) { written += it } }
        compose.waitForIdle()

        compose.runOnIdle { runBlocking { grid.scrollToItem(4) } }
        compose.waitForIdle()
        compose.runOnIdle { eligible = setOf(posts[1].id, posts[2].id) }

        compose.runOnIdle { assertEquals(listOf(posts[2].id, posts[1].id), written.toList()) }
    }

    @Test fun `a card shown while nothing was new is written once it turns new (ADR 0152)`() {
        var eligible by mutableStateOf(emptySet<PostId>())
        lateinit var grid: LazyStaggeredGridState
        compose.setContent { grid = Grid(eligible) { written += it } }
        compose.waitForIdle()

        compose.runOnIdle { runBlocking { grid.scrollToItem(4) } }
        compose.waitForIdle()
        compose.runOnIdle { eligible = setOf(posts[1].id) }

        compose.runOnIdle { assertEquals(listOf(posts[1].id), written.toList()) }
    }

    @Test fun `a card the visit showed stays shown while the grid is away, as on a trip to the Viewer (ADR 0152)`() {
        var eligible by mutableStateOf(setOf(posts[2].id))
        var visiting by mutableStateOf(true)
        lateinit var grid: LazyStaggeredGridState
        compose.setContent {
            grid = rememberLazyStaggeredGridState(initialFirstVisibleItemScrollOffset = with(LocalDensity.current) { 70.dp.roundToPx() })
            if (visiting) {
                SeenPostsEffect(grid, eligible, { written += it }, visit = null)
                LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(1), Modifier.height(260.dp), state = grid) {
                    items(posts, key = { feedPostItemKey(it.id) }) { Box(Modifier.height(100.dp)) }
                }
            }
        }
        compose.waitForIdle()

        compose.runOnIdle { runBlocking { grid.scrollToItem(4) } }
        compose.runOnIdle { visiting = false }
        compose.waitForIdle()
        compose.runOnIdle {
            eligible = setOf(posts[1].id)
            visiting = true
        }

        compose.runOnIdle { assertEquals(listOf(posts[2].id, posts[1].id), written.toList()) }
    }

    @Test fun `a visit remembers its cards even when the visit before it showed none (ADR 0152)`() {
        var eligible by mutableStateOf(emptySet<PostId>())
        var visiting by mutableStateOf(true)
        var visit by mutableStateOf("first")
        var listed by mutableStateOf(emptyList<Post>())
        lateinit var grid: LazyStaggeredGridState
        compose.setContent {
            grid = rememberLazyStaggeredGridState()
            if (visiting) {
                SeenPostsEffect(grid, eligible, { written += it }, visit = visit)
                LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(1), Modifier.height(260.dp), state = grid) {
                    items(listed, key = { feedPostItemKey(it.id) }) { Box(Modifier.height(100.dp)) }
                }
            }
        }
        compose.waitForIdle()

        compose.runOnIdle { visit = "second" }
        compose.waitForIdle()
        compose.runOnIdle { listed = posts }
        compose.waitForIdle()
        compose.runOnIdle { runBlocking { grid.scrollToItem(4) } }
        compose.runOnIdle { visiting = false }
        compose.waitForIdle()
        compose.runOnIdle {
            eligible = setOf(posts[1].id)
            visiting = true
        }

        compose.runOnIdle { assertEquals(listOf(posts[1].id), written.toList()) }
    }

    @Test fun `a card that stays tracked is written again when a later page folds another copy into it (ADR 0248)`() {
        val copy = PostId(posts[2].id.source, "copy")
        var copies by mutableStateOf(emptyMap<PostId, Set<PostId>>())
        compose.setContent { Grid(eligible = setOf(posts[2].id), copies = copies) { written += it } }
        compose.waitForIdle()

        compose.runOnIdle { copies = mapOf(posts[2].id to setOf(copy)) }
        compose.waitForIdle()
        compose.runOnIdle { copies = mapOf(posts[2].id to setOf(copy), posts[0].id to setOf(PostId(posts[0].id.source, "other"))) }

        compose.runOnIdle { assertEquals(listOf(posts[2].id, posts[2].id), written.toList()) }
    }

    @Test fun `a card taller than the viewport counts once it fills at least half of it (ADR 0152)`() {
        compose.setContent { Grid(eligible = posts.map { it.id }.toSet(), cardHeight = 600.dp) { written += it } }

        compose.runOnIdle { assertEquals(listOf("p0"), written.map { it.sourcePostId }) }
    }

    @Test fun `a write still running when the visit ends completes (ADR 0152)`() {
        val gate = CompletableDeferred<Unit>()
        var visiting by mutableStateOf(true)
        compose.setContent { if (visiting) Grid(eligible = posts.map { it.id }.toSet()) { gate.await(); written += it } }
        compose.waitForIdle()

        compose.runOnIdle { visiting = false }
        compose.waitForIdle()
        gate.complete(Unit)
        compose.waitUntilSettled(5_000) { written.size == 2 }
    }

    @Composable
    private fun Grid(
        eligible: Set<PostId>,
        cardHeight: Dp = 100.dp,
        offset: Dp = 70.dp,
        copies: Map<PostId, Set<PostId>> = emptyMap(),
        onSeen: suspend (Set<PostId>) -> Unit,
    ): LazyStaggeredGridState {
        val grid = rememberLazyStaggeredGridState(
            initialFirstVisibleItemScrollOffset = with(LocalDensity.current) { offset.roundToPx() },
        )
        SeenPostsEffect(grid, eligible, onSeen, visit = null, copies = copies)
        LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(1), Modifier.height(260.dp), state = grid) {
            items(posts, key = { feedPostItemKey(it.id) }) { Box(Modifier.height(cardHeight)) }
        }
        return grid
    }
}
