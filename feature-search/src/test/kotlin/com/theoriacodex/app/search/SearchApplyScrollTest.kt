package com.theoriacodex.app.search

import com.theoriacodex.app.related.testRelatedShelf
import com.theoriacodex.app.feed.FeedCursor
import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchContentUiState
import com.theoriacodex.app.search.state.SearchQueryUiState
import com.theoriacodex.app.search.state.SearchRequest
import com.theoriacodex.app.search.state.SearchRequestKind
import com.theoriacodex.app.search.state.SearchRestorationUiState
import com.theoriacodex.app.search.state.SearchStateChange
import com.theoriacodex.app.search.state.SearchStateReducer
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.app.search.state.allowsScrollPersistence
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.SearchScrollState
import com.theoriacodex.domain.model.FeedCards
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SortMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.theoriacodex.domain.model.MediaFilter

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SearchApplyScrollTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `running the draft resets overlapping results and repeated same-query results after acceptance`() {
        val posts = resetPosts(false)
        val state = mutableStateOf(SearchUiState(
            query = SearchQueryUiState(appliedQueryHash = "query"),
            content = SearchContentUiState(cards = FeedCards(posts), hasExecutedSearch = true),
            restoration = SearchRestorationUiState.Restored(),
        ))
        var request = 0L
        val acknowledgements = mutableListOf<Long>()
        fun reduce(change: SearchStateChange) {
            state.value = SearchStateReducer.reduce(state.value, change).state
        }
        setSearchContent(state, animatedOnly = false) { action ->
            when (action) {
                SearchAction.ApplyDraft -> reduce(SearchStateChange.BeginRequest(
                    SearchRequest(++request, SearchRequestKind.REPLACE, state.value.query.draft),
                ))
                is SearchAction.ScrollRestorationApplied -> {
                    acknowledgements += action.requestId
                    reduce(SearchStateChange.ScrollRestorationApplied(action.requestId))
                }
                else -> Unit
            }
        }
        val grid = compose.onNode(
            hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
            useUnmergedTree = true,
        )
        val replacements = posts.reversed()
        compose.runOnIdle {
            state.value = state.value.copy(query = state.value.query.copy(
                draft = state.value.query.draft.copy(sort = SortMode.POPULAR),
            ))
        }
        grid.performTouchInput { swipeUp() }
        compose.runOnIdle { assertEquals(SortMode.POPULAR, state.value.query.draft.sort) }
        compose.onNode(hasContentDescription("Expand Search")).performClick()
        compose.onNodeWithTag("Search query input").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close search editor").performClick()
        repeat(2) {
            grid.performScrollToIndex(20)
            compose.onNode(hasContentDescription("Expand Search") or hasTestTag("Search bar")).performClick()
            compose.onNodeWithTag("Search query input").performImeAction()
            compose.runOnIdle {
                val current = state.value
                reduce(SearchStateChange.RootResult(request, SearchExecutionResult.Success(
                    executionKey = checkNotNull(current.execution.request).executionKey,
                    query = current.query.applied,
                    sourceScope = current.query.appliedSourceScope,
                    posts = replacements,
                    statuses = emptyList(),
                    continuation = current.lastPage(),
                )))
                reduce(SearchStateChange.ScrollResetRequested)
            }
            compose.onNodeWithTag(searchCardTestTag(replacements.first().id)).assertIsDisplayed()
            compose.runOnIdle { assertEquals(it + 1, acknowledgements.size) }
        }
        verifyPagingAnchor(grid, replacements, state, acknowledgements, { ++request }, ::reduce)
    }

    @Test fun `animated-only scrolling updates the canonical anchor used on return`() {
        val stills = resetPosts(false)
        val posts = resetPosts(true).flatMapIndexed { index, animated ->
            listOf(animated, stills[index].copy(id = animated.id.copy(sourcePostId = "still-$index")))
        }
        val state = mutableStateOf(SearchUiState(
            query = SearchQueryUiState(appliedQueryHash = "query"),
            content = SearchContentUiState(cards = FeedCards(posts), hasExecutedSearch = true),
            restoration = SearchRestorationUiState.Restored(),
        ))
        var saved = SearchScrollState(0, 0)
        var request = 0L
        val acknowledgements = mutableListOf<Long>()
        fun reduce(change: SearchStateChange) {
            state.value = SearchStateReducer.reduce(state.value, change).state
        }
        setSearchContent(state, animatedOnly = true) { action ->
            when (action) {
                SearchAction.ApplyDraft -> reduce(SearchStateChange.BeginRequest(
                    SearchRequest(++request, SearchRequestKind.REPLACE, state.value.query.draft),
                ))
                is SearchAction.ScrollChanged -> saved = SearchScrollState(
                    action.firstVisibleItemIndex, action.firstVisibleItemOffsetPx,
                )
                is SearchAction.ScrollRestorationApplied -> {
                    acknowledgements += action.requestId
                    reduce(SearchStateChange.ScrollRestorationApplied(action.requestId))
                }
                else -> Unit
            }
        }
        val grid = compose.onNode(
            hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
            useUnmergedTree = true,
        )
        grid.performScrollToIndex(12)
        compose.runOnIdle {
            assertEquals(24, saved.firstVisibleItemIndex)
            reduce(SearchStateChange.RouteEntryScrollRestorationRequested(saved))
        }
        compose.onNodeWithTag(searchCardTestTag(posts[24].id)).assertIsDisplayed()
        compose.onNodeWithTag(searchCardTestTag(posts[0].id)).assertDoesNotExist()

        val replacements = posts.reversed()
        val ackBeforeAccept = acknowledgements.size
        compose.onNode(hasContentDescription("Expand Search") or hasTestTag("Search bar")).performClick()
        compose.onNodeWithTag("Search query input").performImeAction()
        compose.runOnIdle {
            assertEquals(1L, request)
            val current = state.value
            val active = checkNotNull(current.execution.request)
            reduce(SearchStateChange.RootResult(
                active.id,
                SearchExecutionResult.Success(
                    executionKey = active.executionKey,
                    query = current.query.applied,
                    sourceScope = current.query.appliedSourceScope,
                    posts = replacements,
                    statuses = emptyList(),
                    continuation = current.lastPage(),
                ),
            ))
            reduce(SearchStateChange.ScrollResetRequested)
        }
        compose.onNodeWithTag(searchCardTestTag(replacements.first { it.preview.mime == "image/gif" }.id)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(ackBeforeAccept + 1, acknowledgements.size) }
    }

    @Test fun `fresh results that add newer posts ahead of an unscrolled cached page show the newest first (ADR 0082)`() {
        val cached = resetPosts(false)
        val newer = (0..5).map { testPost(sourcePostId = "newer-$it") }
        val launch = launchOnCachedPage(cached)
        compose.onNodeWithTag(searchCardTestTag(cached.first().id)).assertIsDisplayed()

        compose.runOnIdle { launch.answer(newer + cached) }

        compose.onNodeWithTag(searchCardTestTag(newer.first().id)).assertIsDisplayed()
    }

    @Test fun `a refresh at the top shows the newest first, also when its first answer is partial (ADR 0082)`() {
        val shown = resetPosts(false)
        val newer = (0..5).map { testPost(sourcePostId = "newer-$it") }
        for (partialFirst in listOf(false, true)) {
            val launch = shownSearch(shown)
            launch.refresh()
            if (partialFirst) {
                compose.runOnIdle { launch.answerPartially(newer + shown.take(10)) }
                compose.onNodeWithTag(searchCardTestTag(newer.first().id)).assertIsDisplayed()
            }
            compose.runOnIdle { launch.answer(newer + shown) }

            compose.onNodeWithTag(searchCardTestTag(newer.first().id)).assertIsDisplayed()
            compose.runOnIdle { assertTrue(launch.state.value.restoration.allowsScrollPersistence) }
        }
    }

    @Test fun `a refresh never moves a user who had scrolled or scrolls while it runs (ADR 0082)`() {
        val shown = resetPosts(false)
        val newer = (0..5).map { testPost(sourcePostId = "newer-$it") }
        for (scrollsWhileRunning in listOf(false, true)) {
            val launch = shownSearch(shown)
            if (scrollsWhileRunning) launch.refresh()
            grid().performScrollToIndex(20)
            if (!scrollsWhileRunning) launch.refresh()
            val card = compose.onNodeWithTag(searchCardTestTag(shown[20].id))
            val top = card.fetchSemanticsNode().boundsInRoot.top
            compose.runOnIdle { launch.answer(newer + shown) }

            card.assertIsDisplayed()
            assertEquals(top, card.fetchSemanticsNode().boundsInRoot.top, 1f)
            compose.runOnIdle { assertTrue(launch.state.value.restoration.allowsScrollPersistence) }
        }
    }

    @Test fun `a press begun on a cached card before the swap opens that post, not the one moved under it (ADR 0082)`() {
        val cached = resetPosts(false)
        val newer = (0..1).map { testPost(sourcePostId = "newer-$it") }
        val launch = launchOnCachedPage(cached)
        val card = compose.onNodeWithTag(searchCardTestTag(cached.first().id))
        val pressed = card.fetchSemanticsNode().boundsInRoot.center

        card.performTouchInput { down(center) }
        compose.runOnIdle { launch.answer(newer + cached) }
        compose.waitForIdle()
        val underFinger = newer.filter { post ->
            compose.onNodeWithTag(searchCardTestTag(post.id)).fetchSemanticsNode().boundsInRoot.contains(pressed)
        }
        compose.onRoot().performTouchInput { up() }

        assertEquals(1, underFinger.size)
        compose.runOnIdle { assertEquals(listOf(cached.first().id), launch.opened) }
    }

    @Test fun `a cached page whose first posts are hidden still counts as unscrolled at its top (ADR 0082)`() {
        val cached = resetPosts(false).take(2) + resetPosts(true).map { it.copy(id = it.id.copy(sourcePostId = "moving-${it.id.sourcePostId}")) }
        val newer = resetPosts(true).take(6).map { it.copy(id = it.id.copy(sourcePostId = "newer-${it.id.sourcePostId}")) }
        val launch = launchOnCachedPage(cached, animatedOnly = true)
        compose.onNodeWithTag(searchCardTestTag(cached[2].id)).assertIsDisplayed()

        compose.runOnIdle { launch.answer(newer + cached) }

        compose.onNodeWithTag(searchCardTestTag(newer.first().id)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(newer.first().id, launch.state.value.content.results.first().id) }
    }

    @Test fun `a drag on the cached page keeps its posts in place when the answer lands (ADR 0082)`() {
        val cached = resetPosts(false)
        val newer = (0..5).map { testPost(sourcePostId = "newer-$it") }
        val launch = launchOnCachedPage(cached)

        compose.onNodeWithTag(searchCardTestTag(cached.first().id)).performTouchInput {
            down(center)
            repeat(3) { moveBy(Offset(0f, -30f)) }
        }
        compose.runOnIdle { launch.answer(newer + cached) }
        compose.onRoot().performTouchInput { up() }

        compose.runOnIdle { assertEquals(cached.first().id, launch.state.value.content.results.first().id) }
    }

    private inner class CachedLaunch(val state: androidx.compose.runtime.MutableState<SearchUiState>) {
        val opened = mutableListOf<PostId>()
        fun reduce(change: SearchStateChange) {
            state.value = SearchStateReducer.reduce(state.value, change).state
        }
        fun refresh() = compose.runOnIdle {
            val current = state.value
            reduce(SearchStateChange.BeginRequest(SearchRequest(
                (current.execution.lastCompletedRequestId ?: 0L) + 1L, SearchRequestKind.RETRY, current.query.applied,
            )))
        }
        fun answerPartially(posts: List<com.theoriacodex.domain.model.Post>) =
            reduce(SearchStateChange.PartialResult(checkNotNull(state.value.execution.activeRequestId), success(posts)))
        fun answer(posts: List<com.theoriacodex.domain.model.Post>) =
            reduce(SearchStateChange.RootResult(checkNotNull(state.value.execution.activeRequestId), success(posts)))
        private fun success(posts: List<com.theoriacodex.domain.model.Post>) = SearchExecutionResult.Success(
            executionKey = checkNotNull(state.value.execution.request).executionKey,
            query = state.value.query.applied,
            sourceScope = state.value.query.appliedSourceScope,
            posts = posts,
            statuses = emptyList(),
            continuation = state.value.lastPage(),
        )
    }

    private val shownLaunch by lazy {
        CachedLaunch(mutableStateOf(SearchUiState(restoration = SearchRestorationUiState.Restored()))).also { setLaunchContent(it) }
    }

    private fun shownSearch(posts: List<com.theoriacodex.domain.model.Post>): CachedLaunch = shownLaunch.also { launch ->
        compose.runOnIdle {
            val query = launch.state.value.query
            launch.state.value = SearchUiState(
                query = query.copy(appliedQueryHash = com.theoriacodex.domain.query.QueryHash.from(query.applied)),
                content = SearchContentUiState(cards = FeedCards(posts), hasExecutedSearch = true),
                restoration = SearchRestorationUiState.Restored(),
            )
        }
        grid().performScrollToIndex(0)
    }

    private fun grid() = compose.onNode(
        hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
        useUnmergedTree = true,
    )

    private fun launchOnCachedPage(cached: List<com.theoriacodex.domain.model.Post>, animatedOnly: Boolean = false): CachedLaunch {
        val launch = CachedLaunch(mutableStateOf(SearchUiState(restoration = SearchRestorationUiState.Restored())))
        val media = if (animatedOnly) MediaFilter.ANIMATED else MediaFilter.ANY
        val request = SearchRequest(1L, SearchRequestKind.RETRY, launch.state.value.query.draft.copy(media = media))
        launch.reduce(SearchStateChange.BeginRequest(request))
        launch.reduce(SearchStateChange.ShowCachedFirstPage(1L, cached))
        setLaunchContent(launch, animatedOnly)
        return launch
    }

    private fun setLaunchContent(launch: CachedLaunch, animatedOnly: Boolean = false) {
        setSearchContent(launch.state, animatedOnly) { action ->
            when (action) {
                is SearchAction.ScrollChanged ->
                    if (action.firstVisibleItemIndex > 0) launch.reduce(SearchStateChange.CachedFirstPageScrolled)
                is SearchAction.ScrollRestorationApplied -> launch.reduce(SearchStateChange.ScrollRestorationApplied(action.requestId))
                is SearchAction.OpenResult -> launch.opened += action.postId
                SearchAction.ScrollDragged -> launch.reduce(SearchStateChange.CachedFirstPageScrolled)
                else -> Unit
            }
        }
    }

    private fun setSearchContent(
        state: androidx.compose.runtime.MutableState<SearchUiState>,
        animatedOnly: Boolean,
        onAction: (SearchAction) -> Unit,
    ) {
        val media = if (animatedOnly) MediaFilter.ANIMATED else MediaFilter.ANY
        state.value = state.value.copy(query = state.value.query.copy(
            draft = state.value.query.draft.copy(media = media),
            applied = state.value.query.applied.copy(media = media),
        ))
        compose.setContent {
            MaterialTheme {
                SearchScreen(
                    state = state.value,
                    related = testRelatedShelf(),
                    fabRestoreState = FeedFabRestoreState(),
                    onAction = onAction,
                    resolvePostById = { null },
                    recoverPostMedia = { _, _ -> null },
                )
            }
        }
    }


    private fun verifyPagingAnchor(
        grid: androidx.compose.ui.test.SemanticsNodeInteraction,
        replacements: List<com.theoriacodex.domain.model.Post>,
        state: androidx.compose.runtime.State<SearchUiState>,
        acknowledgements: List<Long>,
        nextRequest: () -> Long,
        reduce: (SearchStateChange) -> Unit,
    ) {
        grid.performScrollToIndex(20)
        val card = compose.onNodeWithTag(searchCardTestTag(replacements[20].id))
        card.assertIsDisplayed()
        val top = card.fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle {
            val shown = state.value
            val request = SearchRequest(
                nextRequest(), SearchRequestKind.PAGE, shown.query.applied, executionKey = shown.query.appliedQueryHash,
            )
            reduce(SearchStateChange.BeginRequest(request))
            reduce(SearchStateChange.PageResult(request.id, SearchPageResult.Success(
                request.executionKey, listOf(testPost(sourcePostId = "next")), emptyList(), shown.lastPage(),
            )))
        }
        card.assertIsDisplayed()
        assertEquals(top, card.fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.runOnIdle { assertEquals(2, acknowledgements.size) }
    }

    private fun SearchUiState.lastPage() = SearchContinuation(
        query.appliedQueryHash, query.appliedSourceScope, emptySet(), emptyList(), FeedCursor(query.applied),
    )

    private fun resetPosts(animatedOnly: Boolean): List<com.theoriacodex.domain.model.Post> {
        return (0..39).map { index ->
            val media = ImageRef(null, "/nonexistent/apply-$index.${if (animatedOnly) "gif" else "jpg"}",
                if (animatedOnly) "image/gif" else "image/jpeg")
            testPost(sourcePostId = "apply-$index").copy(preview = media, full = media, media = listOf(media))
        }
    }

}
