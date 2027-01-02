package com.theoriacodex.app.search

import android.app.Application
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.related.buildRelatedFeedProjection
import com.theoriacodex.app.search.state.SearchContentUiState
import com.theoriacodex.app.search.state.SearchExecutionUiState
import com.theoriacodex.app.search.state.SearchRequest
import com.theoriacodex.app.search.state.SearchRequestKind
import com.theoriacodex.app.search.state.SearchRestorationUiState
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.app.ui.components.AdaptivePostGrid
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructure
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructureOwner
import com.theoriacodex.data.repository.InMemoryReadingPositionRepository
import com.theoriacodex.data.repository.InMemoryRecentsRepository
import com.theoriacodex.data.repository.RecentsRepository
import com.theoriacodex.data.repository.SearchScrollState
import com.theoriacodex.domain.model.FeedCards
import com.theoriacodex.domain.model.ImageRef
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = SearchAutoplayTest.PlayerApplication::class)
class SearchAutoplayTest {
    @get:Rule val compose = createComposeRule()

    class PlayerApplication : Application(), VideoPlaybackInfrastructureOwner {
        override val videoPlaybackInfrastructure by lazy { VideoPlaybackInfrastructure(this) }
    }

    @Test fun `visible videos play together through paging, a stalled or failed restore and absent watch history (ADR 0269)`() {
        val posts = List(2) { index ->
            val clip = ImageRef(null, "/missing/$index.mp4", "video/mp4")
            testPost(sourcePostId = "$index", preview = ImageRef(null, null, "image/jpeg"), full = clip, media = listOf(clip))
        }
        val positions = InMemoryReadingPositionRepository()
        val recents = object : RecentsRepository by InMemoryRecentsRepository() {
            override fun observeWatchedPosts() = flow<Nothing> { awaitCancellation() }
        }
        val pending = SearchUiState(
            content = SearchContentUiState(cards = FeedCards(posts), hasExecutedSearch = true, continuation = searchContinuation(more = true)),
            restoration = SearchRestorationUiState.Restored(SearchScrollState(120, 0), 1L),
        )
        val page = SearchRequest(1L, SearchRequestKind.PAGE, pending.query.applied)
        var state by mutableStateOf(pending.copy(execution = SearchExecutionUiState(request = page)))
        val pool = ApplicationProvider.getApplicationContext<PlayerApplication>().videoPlaybackInfrastructure.feedPreviewPlayerPool
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val grid = rememberLazyStaggeredGridState()
            val watch = rememberPostWatchPresentation(positions, recents)
            val projection = buildRelatedFeedProjection(posts, posts, state.relatedPosts)
            SearchScrollRestorationEffect(state, projection, grid, {}, visibilityReady = false)
            CompositionLocalProvider(LocalPostWatchPresentation provides watch) {
                AdaptivePostGrid(posts, grid, Modifier.size(320.dp)) {
                    items(posts) { SearchResultCard(it, pixivUgoiraClient = null, onClick = null) }
                }
            }
        }
        fun checkPlayers() {
            compose.mainClock.advanceTimeBy(250L)
            assertEquals(2, pool.activePlayerCount())
        }
        checkPlayers()
        compose.runOnUiThread { state = pending }
        checkPlayers()
        compose.runOnUiThread { state = pending.copy(restoration = SearchRestorationUiState.Failed) }
        checkPlayers()
        compose.runOnUiThread { state = pending.copy(restoration = SearchRestorationUiState.Restored()) }
        checkPlayers()
    }
}
