package com.theoriacodex.app.search

import com.theoriacodex.app.related.testRelatedShelf
import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.search.state.SearchContentUiState
import com.theoriacodex.app.search.state.SearchErrorUiState
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchExecutionUiState
import com.theoriacodex.app.search.state.SearchRequest
import com.theoriacodex.app.search.state.SearchRequestKind
import com.theoriacodex.app.search.state.SearchStateChange
import com.theoriacodex.app.search.state.SearchStateReducer
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.FeedCards
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.SourceRunState
import com.theoriacodex.domain.orchestration.SourceRunStatus
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SearchRefreshPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `a page failure keeps its card node visible and offers Retry alongside the grid`() {
        val post = testPost(SourceKey.PIXIV, "page-failure").copy(
            preview = ImageRef(null, "/nonexistent/preview.jpg", "image/jpeg"), full = null, media = emptyList(),
        )
        val state = mutableStateOf(SearchUiState(content = SearchContentUiState(cards = FeedCards(listOf(post)), hasExecutedSearch = true)))
        val actions = mutableListOf<SearchAction>()
        compose.setContent {
            MaterialTheme { Box(Modifier.size(400.dp, 700.dp)) {
                SearchScreen(state.value, testRelatedShelf(), actions::add,
                    resolvePostById = { null }, recoverPostMedia = { _, _ -> null })
            } }
        }
        val card = compose.onNodeWithTag(searchCardTestTag(post.id))
        val originalNode = card.fetchSemanticsNode().id
        compose.runOnIdle { state.value = state.value.copy(content = state.value.content.copy(
            error = SearchErrorUiState("Page failed", SearchRequestKind.PAGE))) }
        card.assertIsDisplayed()
        assertEquals(originalNode, card.fetchSemanticsNode().id)
        compose.onNodeWithText("Page failed").assertIsDisplayed()
        compose.onNodeWithText("Retry").performClick()
        assertEquals(SearchAction.Retry, actions.last())
    }

    @Test
    fun `a failed refresh keeps the loaded posts on screen under one message with Retry (ADR 0082)`() {
        val post = testPost(SourceKey.PIXIV, "refresh-failure").copy(
            preview = ImageRef(null, "/nonexistent/preview.jpg", "image/jpeg"), full = null, media = emptyList(),
        )
        val shown = SearchUiState(content = SearchContentUiState(cards = FeedCards(listOf(post)), hasExecutedSearch = true))
        val request = SearchRequest(1, SearchRequestKind.RETRY, shown.query.applied, executionKey = shown.query.appliedQueryHash)
        val state = mutableStateOf(shown)
        val actions = mutableListOf<SearchAction>()
        compose.setContent {
            MaterialTheme { Box(Modifier.size(400.dp, 700.dp)) {
                SearchScreen(state.value, testRelatedShelf(), actions::add,
                    resolvePostById = { null }, recoverPostMedia = { _, _ -> null })
            } }
        }
        compose.runOnIdle {
            state.value = SearchStateReducer.reduce(state.value, SearchStateChange.BeginRequest(request)).state
            state.value = SearchStateReducer.reduce(state.value, SearchStateChange.RootResult(1, SearchExecutionResult.Failure(
                request.executionKey, request.query, request.sourceScope,
                listOf(SourceRunStatus(SourceKey.PIXIV, SourceRunState.FAILED, failureReason = SourceFailureReason.AUTH_REQUIRED, errorMessage = "Offline")), "Offline",
            ))).state
        }

        compose.onNodeWithTag(searchCardTestTag(post.id)).assertIsDisplayed()
        compose.onNodeWithText("Offline").assertIsDisplayed()
        compose.onNodeWithText("Source account required").assertDoesNotExist()
        compose.onNodeWithText("Retry").performClick()
        assertEquals(SearchAction.Retry, actions.last())
    }

    @Test
    fun `a built-in site that needs an account offers Source accounts, with and without posts beside it`() {
        val needsAccount = SourceRunStatus(SourceKey.PIXIV, SourceRunState.FAILED, failureReason = SourceFailureReason.AUTH_REQUIRED)
        val post = testPost(SourceKey.HITOMI, "beside").copy(
            preview = ImageRef(null, "/nonexistent/preview.jpg", "image/jpeg"), full = null, media = emptyList(),
        )
        val content = SearchContentUiState(hasExecutedSearch = true, statuses = listOf(needsAccount))
        val state = mutableStateOf(SearchUiState(content = content))
        var opened = 0
        compose.setContent {
            MaterialTheme { Box(Modifier.size(400.dp, 700.dp)) {
                SearchScreen(state.value, testRelatedShelf(), {},
                    resolvePostById = { null }, recoverPostMedia = { _, _ -> null }, onOpenSourceAccounts = { opened++ })
            } }
        }
        compose.onNodeWithText("Source accounts").performClick()
        compose.runOnIdle { assertEquals(1, opened) }

        compose.runOnIdle { state.value = SearchUiState(content = content.copy(cards = FeedCards(listOf(post)))) }
        compose.onNodeWithTag(searchCardTestTag(post.id)).assertIsDisplayed()
        compose.onNodeWithText("Source accounts").performClick()
        compose.runOnIdle { assertEquals(2, opened) }
    }

    @Test
    fun `refresh keeps the existing card node attached until replacement results arrive`() {
        val post = testPost(SourceKey.PIXIV, "refresh").copy(
            preview = ImageRef(null, "/nonexistent/preview.jpg", "image/jpeg"), full = null, media = emptyList(),
        )
        val state = mutableStateOf(SearchUiState(content = SearchContentUiState(cards = FeedCards(listOf(post)), hasExecutedSearch = true)))
        compose.setContent {
            MaterialTheme { Box(Modifier.size(400.dp, 700.dp)) {
                SearchScreen(
                    state = state.value, related = testRelatedShelf(), onAction = {},
                    resolvePostById = { null }, recoverPostMedia = { _, _ -> null },
                )
            } }
        }
        val node = compose.onNodeWithTag(searchCardTestTag(post.id))
        node.assertIsDisplayed()
        val id = node.fetchSemanticsNode().id
        compose.runOnIdle { state.value = state.value.copy(execution = SearchExecutionUiState(
            SearchRequest(1, SearchRequestKind.REPLACE, state.value.query.applied),
        )) }
        node.assertIsDisplayed()
        assertEquals(id, node.fetchSemanticsNode().id)
        compose.runOnIdle { state.value = state.value.copy(execution = SearchExecutionUiState()) }
        assertEquals(id, node.fetchSemanticsNode().id)
    }
}
