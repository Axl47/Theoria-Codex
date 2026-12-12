package com.theoriacodex.app.search

import android.app.Application
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.feed.FeedCursor
import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.related.buildRelatedFeedProjection
import com.theoriacodex.app.search.state.CachedFirstPage
import com.theoriacodex.app.search.state.SearchRequest
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchContentUiState
import com.theoriacodex.app.search.state.SearchErrorUiState
import com.theoriacodex.app.search.state.SearchRequestKind
import com.theoriacodex.app.search.state.SearchRestorationUiState
import com.theoriacodex.app.search.state.SearchStateChange
import com.theoriacodex.app.search.state.SearchStateReducer
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.SearchScrollState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SearchScrollRestorationTest {
    @get:Rule val compose = createComposeRule()
    private val posts = (0..59).map { testPost(sourcePostId = "restore-$it") }
    private val state = mutableStateOf(SearchUiState(
        content = SearchContentUiState(results = posts.take(20), hasExecutedSearch = true, canLoadMore = true),
        restoration = SearchRestorationUiState.Restored(false, SearchScrollState(22, 17), 1L),
    ))
    private val acknowledgements = mutableListOf<Long>()
    private val writes = mutableListOf<SearchAction.ScrollChanged>()
    private lateinit var grid: LazyStaggeredGridState
    private var hideAnchor = false
    private val hiddenIndices = mutableStateOf(emptySet<Int>())
    private val visibilityReady = mutableStateOf(true)
    private val gridShown = mutableStateOf(true)

    @Test fun `a successful retry can play cards even if the saved scroll failed to load`() {
        val failed = SearchStateReducer.reduce(state.value, SearchStateChange.RestorationFailed("Scroll unavailable")).state
        val retry = SearchRequest(2, SearchRequestKind.RETRY, failed.query.applied)
        val loading = SearchStateReducer.reduce(failed, SearchStateChange.BeginRequest(retry)).state
        val continuation = SearchContinuation(
            retry.executionKey, retry.sourceScope, emptySet(), emptyList(), FeedCursor(retry.query),
        )
        val response = SearchExecutionResult.Success(retry.executionKey, retry.query, retry.sourceScope, posts, emptyList(), continuation)
        val shown = SearchStateReducer.reduce(loading, SearchStateChange.RootResult(retry.id, response)).state
        assertEquals(posts, shown.content.results)
        assertTrue(shown.feedScrollReady)
    }

    @Test fun `the cached page restores the saved card without waiting for a slow refresh (ADR 0269)`() {
        val current = state.value
        val request = SearchRequest(1, SearchRequestKind.INITIAL, current.query.applied, cachedFirstPage = CachedFirstPage.SHOWN)
        state.value = current.copy(execution = current.execution.copy(request = request))
        render()
        compose.runOnIdle {
            assertTrue(acknowledgements.isEmpty())
            state.value = state.value.copy(content = current.content.copy(results = posts))
        }
        compose.runOnIdle {
            assertEquals(22, grid.firstVisibleItemIndex)
            assertEquals(17, grid.firstVisibleItemScrollOffset)
            assertEquals(listOf(1L), acknowledgements)
        }
    }

    @Test fun `filter changes save the new post even when grid coordinates stay unchanged`() {
        state.value = state.value.copy(restoration = SearchRestorationUiState.Restored(false))
        render()
        compose.runOnIdle {
            assertEquals(SearchAction.ScrollChanged(0, 0), writes.last())
            hiddenIndices.value = setOf(0)
        }
        compose.runOnIdle {
            assertEquals(0, grid.firstVisibleItemIndex)
            assertEquals(0, grid.firstVisibleItemScrollOffset)
            assertEquals(SearchAction.ScrollChanged(1, 0), writes.last())
            hiddenIndices.value = posts.indices.toSet()
        }
        compose.runOnIdle { hiddenIndices.value = (0..4).toSet() }
        compose.runOnIdle {
            assertEquals(0, grid.firstVisibleItemIndex)
            assertEquals(SearchAction.ScrollChanged(5, 0), writes.last())
        }
    }

    @Test fun `duration lookup keeps an empty projection pending then restores the revealed anchor once`() {
        state.value = state.value.copy(content = state.value.content.copy(results = posts.take(40)))
        hiddenIndices.value = posts.indices.toSet()
        visibilityReady.value = false
        render()
        compose.runOnIdle {
            assertTrue(acknowledgements.isEmpty())
            assertTrue(writes.isEmpty())
            hiddenIndices.value = emptySet()
            visibilityReady.value = true
        }
        compose.runOnIdle {
            assertEquals(listOf(1L), acknowledgements)
            assertEquals(22, grid.firstVisibleItemIndex)
            assertEquals(17, grid.firstVisibleItemScrollOffset)
            assertEquals(SearchAction.ScrollChanged(22, 17), writes.first())
        }
        compose.onNodeWithTag("restore-grid").performScrollToIndex(25)
        compose.runOnIdle { visibilityReady.value = false }
        compose.runOnIdle { visibilityReady.value = true }
        compose.runOnIdle {
            assertEquals(25, grid.firstVisibleItemIndex)
            assertEquals(listOf(1L), acknowledgements)
        }
    }

    @Test fun `a locally hidden anchor falls back to its visible predecessor once its duration decision lands, without waiting for exhaustion`() {
        state.value = state.value.copy(content = state.value.content.copy(results = posts.take(40)))
        visibilityReady.value = false
        hideAnchor = true
        render()
        compose.runOnIdle {
            assertTrue(acknowledgements.isEmpty())
            assertTrue(writes.isEmpty())
            visibilityReady.value = true
        }
        compose.runOnIdle {
            assertEquals(listOf(1L), acknowledgements)
            assertEquals(21, grid.firstVisibleItemIndex)
            assertEquals(17, grid.firstVisibleItemScrollOffset)
        }
    }

    @Test fun `delayed second page restores exact anchor and offset once without layout writes`() {
        render()
        compose.runOnIdle {
            assertTrue(acknowledgements.isEmpty())
            assertTrue(writes.isEmpty())
            state.value = state.value.copy(content = state.value.content.copy(results = posts.take(40)))
        }
        compose.runOnIdle {
            assertEquals(listOf(1L), acknowledgements)
            assertEquals(22, grid.firstVisibleItemIndex)
            assertEquals(17, grid.firstVisibleItemScrollOffset)
            assertEquals(SearchAction.ScrollChanged(22, 17), writes.first())
        }
        compose.onNodeWithTag("restore-grid").performScrollToIndex(25)
        compose.runOnIdle { state.value = state.value.copy(content = state.value.content.copy(results = posts)) }
        compose.runOnIdle {
            assertEquals(25, grid.firstVisibleItemIndex)
            assertEquals(0, grid.firstVisibleItemScrollOffset)
            assertEquals(listOf(1L), acknowledgements)
        }
    }

    @Test fun `loaded anchor too near the list end waits for the next page instead of settling above it`() {
        state.value = state.value.copy(restoration = SearchRestorationUiState.Restored(false, SearchScrollState(18, 17), 1L))
        render()
        compose.runOnIdle {
            assertTrue(acknowledgements.isEmpty())
            assertTrue(writes.isEmpty())
            state.value = state.value.copy(content = state.value.content.copy(results = posts.take(40)))
        }
        compose.runOnIdle {
            assertEquals(listOf(1L), acknowledgements)
            assertEquals(18, grid.firstVisibleItemIndex)
            assertEquals(17, grid.firstVisibleItemScrollOffset)
        }
    }

    @Test fun `failed page retains request and exhausted results permit fallback`() {
        state.value = state.value.copy(content = state.value.content.copy(
            error = SearchErrorUiState("Failed page", SearchRequestKind.PAGE, true), canLoadMore = false,
        ))
        render()
        compose.runOnIdle {
            assertTrue(acknowledgements.isEmpty())
            assertTrue(writes.isEmpty())
            state.value = state.value.copy(content = state.value.content.copy(error = null))
        }
        compose.runOnIdle {
            assertEquals(listOf(1L), acknowledgements)
            assertTrue(grid.firstVisibleItemIndex in 1..19)
        }
    }

    @Test fun `deliberate drag supersedes pending restore so later pages do not jump`() {
        visibilityReady.value = false
        render()
        compose.runOnIdle { assertTrue(acknowledgements.isEmpty()) }
        compose.onNodeWithTag("restore-grid").performTouchInput { swipeUp() }
        val userPosition = compose.runOnIdle {
            assertEquals(listOf(1L), acknowledgements)
            grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset
        }
        compose.runOnIdle {
            state.value = state.value.copy(content = state.value.content.copy(results = posts.take(40)))
            visibilityReady.value = true
        }
        compose.runOnIdle {
            assertEquals(userPosition, grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset)
        }
    }

    @Test fun `resuming a route leaves a live grid where the user left it`() {
        state.value = state.value.copy(
            content = state.value.content.copy(results = posts.take(40)),
            restoration = SearchRestorationUiState.Restored(false),
        )
        render()
        compose.onNodeWithTag("restore-grid").performScrollToIndex(25)
        compose.runOnIdle {
            state.value = state.value.copy(restoration = SearchRestorationUiState.Restored(
                false, SearchScrollState(3, 0), 2L, keepLiveGrid = true,
            ))
        }
        compose.runOnIdle {
            assertEquals(listOf(2L), acknowledgements)
            assertEquals(25, grid.firstVisibleItemIndex)
        }
    }

    @Test fun `keep-live request opened while a retained grid is out of composition leaves it in place`() {
        state.value = state.value.copy(
            content = state.value.content.copy(results = posts.take(40)),
            restoration = SearchRestorationUiState.Restored(false),
        )
        render()
        compose.onNodeWithTag("restore-grid").performScrollToIndex(25)
        val before = compose.runOnIdle {
            gridShown.value = false
            grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset
        }
        compose.runOnIdle {
            state.value = state.value.copy(restoration = SearchRestorationUiState.Restored(
                false, SearchScrollState(3, 0), 2L, keepLiveGrid = true,
            ))
        }
        compose.runOnIdle { gridShown.value = true }
        compose.runOnIdle {
            assertEquals(listOf(2L), acknowledgements)
            assertEquals(before, grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset)
        }
    }

    @Test fun `keep-live request on a cold grid restores the anchor once`() {
        state.value = state.value.copy(
            content = state.value.content.copy(results = posts.take(40)),
            restoration = SearchRestorationUiState.Restored(false, SearchScrollState(22, 17), 1L, keepLiveGrid = true),
        )
        gridShown.value = false
        render()
        compose.runOnIdle { gridShown.value = true }
        compose.runOnIdle {
            assertEquals(listOf(1L), acknowledgements)
            assertEquals(22, grid.firstVisibleItemIndex)
            assertEquals(17, grid.firstVisibleItemScrollOffset)
        }
    }

    @Test fun `keep-live request that stopped short on a cold grid retries when the next page arrives`() {
        state.value = state.value.copy(
            restoration = SearchRestorationUiState.Restored(false, SearchScrollState(18, 17), 1L, keepLiveGrid = true),
        )
        gridShown.value = false
        render()
        compose.runOnIdle { gridShown.value = true }
        compose.runOnIdle {
            assertTrue(acknowledgements.isEmpty())
            state.value = state.value.copy(content = state.value.content.copy(results = posts.take(40)))
        }
        compose.runOnIdle {
            assertEquals(listOf(1L), acknowledgements)
            assertEquals(18, grid.firstVisibleItemIndex)
            assertEquals(17, grid.firstVisibleItemScrollOffset)
        }
    }

    @Test fun `keep-live request opened before any posts restores the anchor when they arrive`() {
        state.value = state.value.copy(
            content = state.value.content.copy(results = emptyList()),
            restoration = SearchRestorationUiState.Restored(false, SearchScrollState(22, 17), 1L, keepLiveGrid = true),
        )
        render()
        compose.runOnIdle {
            assertTrue(acknowledgements.isEmpty())
            state.value = state.value.copy(content = state.value.content.copy(results = posts.take(40)))
        }
        compose.runOnIdle {
            assertEquals(listOf(1L), acknowledgements)
            assertEquals(22, grid.firstVisibleItemIndex)
            assertEquals(17, grid.firstVisibleItemScrollOffset)
        }
    }

    @Test fun `explicit reset to top does not wait for duration lookups`() {
        state.value = state.value.copy(restoration = SearchRestorationUiState.Restored(
            false, SearchScrollState(0, 0), 1L, resetToTop = true,
        ))
        visibilityReady.value = false
        render()
        compose.runOnIdle {
            assertEquals(listOf(1L), acknowledgements)
            assertEquals(0, grid.firstVisibleItemIndex)
        }
    }

    private fun render() {
        compose.setContent {
            val current = state.value
            val visible = current.content.results.filterIndexed { index, post ->
                index !in hiddenIndices.value && !(hideAnchor && post.id == posts[22].id)
            }
            val projection = buildRelatedFeedProjection(current.content.results, visible, RelatedPostsUiState.Idle)
            grid = rememberLazyStaggeredGridState()
            if (gridShown.value) {
                LazyVerticalStaggeredGrid(columns = StaggeredGridCells.Fixed(1), state = grid,
                    modifier = Modifier.height(300.dp).testTag("restore-grid")) {
                    items(visible.size, key = { visible[it].id.sourcePostId }) {
                        BasicText("Post $it", Modifier.height(100.dp))
                    }
                }
            }
            val dispatch: (SearchAction) -> Unit = { action ->
                when (action) {
                    is SearchAction.ScrollRestorationApplied -> {
                        acknowledgements += action.requestId
                        state.value = SearchStateReducer.reduce(state.value,
                            SearchStateChange.ScrollRestorationApplied(action.requestId)).state
                    }
                    is SearchAction.ScrollChanged -> writes += action
                    else -> Unit
                }
            }
            SearchScrollRestorationEffect(current, projection, grid, dispatch, visibilityReady.value)
            SearchScrollPersistenceEffect("query", current.restoration, projection, grid, dispatch)
        }
    }
}
