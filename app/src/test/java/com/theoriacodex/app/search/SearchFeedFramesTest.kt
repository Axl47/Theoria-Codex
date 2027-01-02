package com.theoriacodex.app.search

import com.theoriacodex.app.ui.components.FeedMarks
import com.theoriacodex.app.ui.components.FeedDurations
import android.app.Application
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.media.MediaDurationKey
import com.theoriacodex.app.media.MediaDurationProvenance
import com.theoriacodex.app.media.MediaDurationState
import com.theoriacodex.app.media.mediaDurationKey
import com.theoriacodex.app.media.mediaDurationStates
import com.theoriacodex.app.related.RelatedFeedEntry
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchContentUiState
import com.theoriacodex.app.search.state.SearchRestorationUiState
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.app.testing.SteppedDispatcher
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.components.FeedTraceSections
import com.theoriacodex.app.ui.components.LocalFeedComputationContext
import com.theoriacodex.app.viewer.ViewerPostRetention
import com.theoriacodex.app.viewer.LocalViewerReturnTransition
import com.theoriacodex.app.viewer.ViewerReturnTransition
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.SearchScrollState
import com.theoriacodex.domain.model.FeedCards
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTrace

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SearchFeedFramesTest {
    @get:Rule val compose = createComposeRule()

    private val background = SteppedDispatcher()
    private val transition = ViewerReturnTransition()

    private val posts = List(12) { testPost(SourceKey.RULE34VIDEO, "v$it", isVideo = true) }
    private var state by mutableStateOf(searchState(posts.take(8)))
    private var fab by mutableStateOf(FeedFabRestoreState())
    private var durations by mutableStateOf(emptyMap<MediaDurationKey, MediaDurationState>())
    private val durationStates by derivedStateOf { mediaDurationStates(posts, durations) }
    private var liked by mutableStateOf(emptySet<PostId>())
    private var feedShown by mutableStateOf(true)
    private val actions = mutableListOf<SearchAction>()
    private lateinit var grid: LazyStaggeredGridState

    private var shown: List<String>? = null

    @Test fun `an appended page shows in the frame it arrives, filtering only the page in place`() {
        show()
        state = searchState(posts)

        assertEquals(Frame(ids(0..11), filterPasses = 1), frame())
        assertEquals(0, drain())
    }

    @Test fun `a replaced list shows in the frame it arrives, filtered in place`() {
        show()
        val replacement = List(5) { testPost(SourceKey.RULE34VIDEO, "r$it", isVideo = true) }
        state = searchState(replacement)

        assertEquals(Frame(replacement.map { it.id.sourcePostId }, filterPasses = 1), frame())
        assertEquals(0, drain())
    }

    @Test fun `a filter change keeps the old list until its background pass, and a page arriving meanwhile wins`() {
        show()
        liked = setOf(posts[1].id)
        fab = fab.copy(hideLiked = true)
        assertEquals(Frame(ids(0..7), filterPasses = 0), frame())

        state = searchState(posts)
        assertEquals(Frame(ids(0..11) - "v1", filterPasses = 1), frame())
        assertEquals(1, drain())
        assertEquals(Frame(ids(0..11) - "v1", filterPasses = 0), frame())
    }

    @Test fun `each arriving length with the length filter on filters what it reveals in place`() {
        lengthFilterOn()
        show()
        assertEquals(Frame(emptyList(), filterPasses = 0), frame())

        for (index in 0..3) {
            durations = durations + known(posts[index], SHORT_MS)
            assertEquals(Frame(ids(0 until index), filterPasses = 0), frame())
            assertEquals(0, drain())
            assertEquals(Frame(ids(0..index), filterPasses = 1), frame())
        }

        durations = durations + known(posts[4], SHORT_MS)
        durations = durations + known(posts[5], LONG_MS)
        durations = durations + known(posts[6], SHORT_MS)
        assertEquals(Frame(ids(0..3), filterPasses = 0), frame())
        assertEquals(0, drain())
        assertEquals(Frame(ids(0..4) + "v6", filterPasses = 1), frame())
    }

    @Test fun `an arriving length that reveals nothing costs no filter pass`() {
        lengthFilterOn()
        durations = known(posts[0], SHORT_MS).let(::mapOf)
        show()
        assertEquals(Frame(ids(0..0), filterPasses = 0), frame())

        durations = durations + known(posts[5], SHORT_MS)
        assertEquals(Frame(ids(0..0), filterPasses = 0), frame())
        assertEquals(0, drain())
        assertEquals(Frame(ids(0..0), filterPasses = 0), frame())
        assertEquals(0, drain())
    }

    @Test fun `returning from the Viewer with the length filter off reuses the kept result`() {
        show()
        openViewer()

        feedShown = true
        assertEquals(Frame(ids(0..7), filterPasses = 0), frame())
        assertEquals(0, drain())
        assertEquals(Frame(ids(0..7), filterPasses = 0), frame())
    }

    @Test fun `returning from the Viewer with the length filter on shows the full list on the first frame`() {
        lengthFilterOn()
        durations = posts.take(8).associate { known(it, SHORT_MS) }
        show()
        openViewer()

        feedShown = true
        assertEquals(Frame(ids(0..7), filterPasses = 0), frame())
        assertEquals(0, drain())
        assertEquals(Frame(ids(0..7), filterPasses = 0), frame())
    }

    @Test fun `a filter changed while the Viewer was open is applied in place on the first frame back`() {
        liked = setOf(posts[1].id)
        show()
        openViewer()
        fab = fab.copy(hideLiked = true)

        feedShown = true
        assertEquals(Frame(ids(0..7) - "v1", filterPasses = 1), frame())
        assertEquals(0, drain())
    }

    @Test fun `a filter changed while the Viewer was open applies on the first frame back with the length filter on`() {
        lengthFilterOn()
        durations = posts.take(8).associate { known(it, SHORT_MS) }
        liked = setOf(posts[1].id)
        show()
        openViewer()
        fab = fab.copy(hideLiked = true)

        feedShown = true
        assertEquals(Frame(ids(0..7) - "v1", filterPasses = 1), frame())
        assertEquals(0, drain())
        assertEquals(Frame(ids(0..7) - "v1", filterPasses = 0), frame())
    }

    @Test fun `a length that resolved while the Viewer was open shows after the projection answers`() {
        lengthFilterOn()
        durations = posts.take(7).associate { known(it, SHORT_MS) }
        show()
        openViewer()
        durations = durations + known(posts[7], SHORT_MS)

        feedShown = true
        assertEquals(Frame(ids(0..6), filterPasses = 0), frame())
        assertEquals(0, drain())
        assertEquals(Frame(ids(0..7), filterPasses = 1), frame())
    }

    @Test fun `a page that arrived while the Viewer was open is filtered in place on the first frame back`() {
        show()
        openViewer()
        state = searchState(posts)

        feedShown = true
        assertEquals(Frame(ids(0..11), filterPasses = 1), frame())
        assertEquals(0, drain())
    }

    @Test fun `a page that arrived while the Viewer was open with the length filter on keeps the loaded posts until it is measured`() {
        lengthFilterOn()
        durations = posts.associate { known(it, SHORT_MS) }
        show()
        openViewer()
        state = searchState(posts)

        feedShown = true
        assertEquals(Frame(ids(0..7), filterPasses = 0), frame())
        assertEquals(0, drain())
        assertEquals(Frame(ids(0..11), filterPasses = 1), frame())
    }

    @Test fun `a post snapshot replaced while the Viewer was open shows the old frame until the projection answers`() {
        lengthFilterOn()
        durations = posts.take(8).associate { known(it, SHORT_MS) }
        show()
        openViewer()
        state = searchState(posts.take(8).toMutableList().apply { this[3] = this[3].copy(durationMs = LONG_MS) })

        feedShown = true
        assertEquals(Frame(ids(0..7), filterPasses = 0), frame())
        assertEquals(Frame(ids(0..7), filterPasses = 0), frame())
        assertEquals(0, drain())
        assertEquals(Frame(ids(0..7) - "v3", filterPasses = 1), frame())
        assertEquals(0, drain())
        assertEquals(Frame(ids(0..7) - "v3", filterPasses = 0), frame())
    }

    @Test fun `a post liked in the Viewer stays until the return finishes, then leaves after a background pass`() {
        fab = fab.copy(hideLiked = true)
        show()
        feedShown = false
        transition.openedFrom("search", post = posts[2].id)
        liked = setOf(posts[2].id)
        val viewer = ViewerPostRetention()
        transition.retainPosts(viewer, setOf(posts[2].id))
        assertEquals(Frame(null, filterPasses = 0), frame())

        feedShown = true
        transition.begin(posts[2].id)
        assertEquals(Frame(ids(0..7), filterPasses = 1), frame())
        assertEquals(0, drain())

        transition.releasePosts(viewer)
        assertEquals(Frame(ids(0..7), filterPasses = 0), frame())
        assertEquals(1, drain())
        assertEquals(Frame(ids(0..7) - "v2", filterPasses = 0), frame())
    }

    @Test fun `a restore beyond the loaded range asks for a page and lands in the frame the page arrives`() {
        state = searchState(posts.take(8)).copy(
            restoration = SearchRestorationUiState.Restored(SearchScrollState(9, 0), 1L),
        )
        show(withGrid = true)
        assertEquals(listOf(SearchAction.LoadNextPage), actions.toList())
        assertEquals(0, grid.firstVisibleItemIndex)

        state = state.copy(content = state.content.copy(cards = FeedCards(posts)))
        assertEquals(Frame(ids(0..11), filterPasses = 1), frame())
        assertEquals(listOf(SearchAction.LoadNextPage, SearchAction.ScrollRestorationApplied(1L)), actions.toList())
        assertEquals(9, grid.firstVisibleItemIndex)
    }

    private fun openViewer() {
        feedShown = false
        assertEquals(Frame(null, filterPasses = 0), frame())
    }

    private fun show(withGrid: Boolean = false) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(
                LocalFeedComputationContext provides background,
                LocalViewerReturnTransition provides transition,
            ) {
                if (!feedShown) {
                    SideEffect { shown = null }
                    return@CompositionLocalProvider
                }
                val feed = rememberSearchFeed(
                    state, state.relatedPosts, fab, FeedMarks(liked = liked), durations = FeedDurations(durationStates, resolveInBackground = true),
                )
                val entries = feed.related.projection.entries
                SideEffect { shown = entries.map { (it as RelatedFeedEntry.PostEntry).post.id.sourcePostId } }
                if (withGrid) {
                    grid = rememberLazyStaggeredGridState()
                    LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(1), Modifier.height(300.dp), grid) {
                        items(entries.size) { BasicText("Post $it", Modifier.height(100.dp)) }
                    }
                    rememberSearchScrollAndPaging(state, feed, grid, resolveUnknownAnimatedDurations = true) { action ->
                        actions += action
                        if (action is SearchAction.ScrollRestorationApplied) {
                            state = state.copy(restoration = SearchRestorationUiState.Restored())
                        }
                    }
                }
            }
        }
        frame()
        background.drain()
        frame()
    }

    private data class Frame(val shown: List<String>?, val filterPasses: Int)

    private fun frame(): Frame {
        val before = filterPasses()
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
        return Frame(shown, filterPasses() - before)
    }

    private fun drain(): Int {
        val before = filterPasses()
        background.drain()
        return filterPasses() - before
    }

    private fun filterPasses() = ShadowTrace.getPreviousSections().count { it == FeedTraceSections.FILTER }

    private fun lengthFilterOn() {
        fab = fab.withSearchAnimationFilter(state.query.draft.mode) { it.copy(durationMaxBucket = 2) }
    }

    private fun known(post: Post, ms: Long) =
        mediaDurationKey(post) to MediaDurationState.Known(ms, MediaDurationProvenance.CONTAINER_PROBE)

    private fun ids(range: IntRange) = range.map { "v$it" }

    private fun searchState(results: List<Post>) = SearchUiState(
        content = SearchContentUiState(cards = FeedCards(results), hasExecutedSearch = true, continuation = searchContinuation(more = true)),
        restoration = SearchRestorationUiState.Restored(),
    )

    private companion object {
        const val SHORT_MS = 4_000L
        const val LONG_MS = 30_000L
    }
}
