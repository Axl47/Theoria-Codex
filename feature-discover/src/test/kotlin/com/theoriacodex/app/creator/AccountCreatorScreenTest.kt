package com.theoriacodex.app.creator

import com.theoriacodex.app.ui.components.FeedMarks
import com.theoriacodex.app.related.testRelatedShelf
import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.runtime.CompositionLocalProvider
import com.theoriacodex.app.ui.navigation.LocalTrailOpener
import com.theoriacodex.app.ui.navigation.TrailOpener
import com.theoriacodex.app.ui.navigation.TrailOutcome
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.theoriacodex.app.creator.state.CreatorAction
import com.theoriacodex.app.creator.state.CreatorRequestKind
import com.theoriacodex.app.creator.state.CreatorUiState
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.model.AccountDetails
import com.theoriacodex.domain.model.AccountFeed
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.FeedCards
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AccountCreatorScreenTest {
    @get:Rule val compose = createComposeRule()

    private val creator = CreatorProfile(SourceKey.GELBOORU, "Account", "42", uploadsQuery = "user:Account")
    private val feeds = listOf(AccountFeed.UPLOADS, AccountFeed.FAVORITES)

    private fun show(
        state: CreatorUiState,
        actions: MutableList<CreatorAction> = mutableListOf(),
        marks: FeedMarks = FeedMarks.NONE,
        filters: FeedFabRestoreState = FeedFabRestoreState(),
    ) {
        compose.setContent {
            MaterialTheme {
                CreatorProfileScreen(
                    state = state,
                    related = testRelatedShelf(),
                    marks = marks,
                    onAction = { actions += it },
                    onOpenUrl = {},
                    fabRestoreState = filters,
                )
            }
        }
    }

    private fun accountState(details: AccountDetails?) = CreatorUiState(
        creator = creator,
        feeds = feeds,
        details = details,
    ).updatingFeed { it.copy(cards = FeedCards(listOf(testPost(source = SourceKey.GELBOORU, sourcePostId = "1")))) }

    @Test
    fun `an account shows its facts, one Follow button and tabs that select a feed`() {
        val actions = mutableListOf<CreatorAction>()
        val details = AccountDetails(uploadCount = 312, favoriteCount = 1_400, bio = "Hello there")
        show(accountState(details), actions)

        compose.onNodeWithText(accountHeaderText(SourceKey.GELBOORU, details).stats).assertIsDisplayed()
        compose.onNodeWithText("Hello there").assertIsDisplayed()
        compose.onNodeWithText("Uploads").assertIsDisplayed()
        compose.onNodeWithText("Follow").assertIsDisplayed()
        compose.onNodeWithText("Favorites").performClick()

        compose.runOnIdle { assertEquals(listOf<CreatorAction>(CreatorAction.SelectFeed(AccountFeed.FAVORITES)), actions) }
    }

    @Test
    fun `an account whose favorites are none shows no tabs`() {
        val details = AccountDetails(uploadCount = 3, favoriteCount = 0)
        show(accountState(details))

        compose.onNodeWithText(accountHeaderText(SourceKey.GELBOORU, details).stats).assertIsDisplayed()
        compose.onNodeWithText("Uploads").assertDoesNotExist()
        compose.onNodeWithText("Favorites").assertDoesNotExist()
    }

    @Test
    fun `a creator that is not an account keeps the plain page`() {
        show(accountState(null).copy(feeds = emptyList()))

        compose.onNodeWithText(accountHeaderText(SourceKey.GELBOORU, null).stats).assertIsDisplayed()
        compose.onNodeWithText("Uploads").assertDoesNotExist()
        compose.onNodeWithText("Follow").assertIsDisplayed()
    }

    @Test
    fun `the account header, bio and tabs scroll away with the grid (ADR 0323)`() {
        val details = AccountDetails(uploadCount = 40, favoriteCount = 2, bio = "Hello there")
        val posts = (1..40).map { testPost(source = SourceKey.GELBOORU, sourcePostId = "$it") }
        show(accountState(details).updatingFeed { it.copy(cards = FeedCards(posts)) })
        compose.onNodeWithText("Hello there").assertIsDisplayed()

        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(30)

        compose.onNodeWithText("Hello there").assertIsNotDisplayed()
        compose.onNodeWithText("Favorites").assertIsNotDisplayed()
    }

    @Test
    fun `the bar hides on scroll down and returns when the feed turns empty (ADR 0323)`() {
        val details = AccountDetails(uploadCount = 40, bio = "Hello there")
        val posts = (1..40).map { testPost(source = SourceKey.GELBOORU, sourcePostId = "$it") }
        var state by mutableStateOf(accountState(details).updatingFeed { it.copy(cards = FeedCards(posts)) })
        compose.setContent {
            MaterialTheme {
                CreatorProfileScreen(state = state, related = testRelatedShelf(), marks = FeedMarks.NONE, onAction = {}, onOpenUrl = {})
            }
        }

        repeat(3) { compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp() } }
        compose.onNodeWithContentDescription("Back").assertDoesNotExist()

        state = state.updatingFeed { it.copy(cards = FeedCards(emptyList())) }

        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
    }

    @Test
    fun `a tag chip that found no posts stays marked after the header scrolls away and back (ADR 0323)`() {
        val posts = (1..40).map { testPost(source = SourceKey.GELBOORU, sourcePostId = "$it") }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalTrailOpener provides TrailOpener { TrailOutcome.Empty }) {
                    CreatorProfileScreen(
                        state = accountState(AccountDetails(uploadCount = 40)).updatingFeed { it.copy(cards = FeedCards(posts)) },
                        related = testRelatedShelf(), marks = FeedMarks.NONE, onAction = {}, onOpenUrl = {},
                    )
                }
            }
        }
        compose.onNodeWithText("landscape").performClick()
        compose.onNodeWithText("landscape").assertIsNotEnabled()
        val grid = compose.onNode(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))

        grid.performScrollToIndex(30)
        compose.onNodeWithText("landscape").assertDoesNotExist()
        grid.performScrollToIndex(0)

        compose.onNodeWithText("landscape").assertIsNotEnabled()
    }

    @Test
    fun `a page that failed to load more says so at the end of the grid, not above the profile`() {
        val posts = (1..40).map { testPost(source = SourceKey.GELBOORU, sourcePostId = "$it") }
        show(accountState(AccountDetails(uploadCount = 80, bio = "Hello there")).updatingFeed {
            it.copy(cards = FeedCards(posts), errorMessage = "Page failed", nextPageToken = "2")
        })
        compose.onNodeWithText("Hello there").assertIsDisplayed()
        compose.onNodeWithText("Page failed", substring = true).assertDoesNotExist()

        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(posts.size + 1)

        compose.onNodeWithText("Page failed", substring = true).assertIsDisplayed()
    }

    @Test
    fun `a failed refresh says so above the posts it kept, with Retry`() {
        val posts = (1..40).map { testPost(source = SourceKey.GELBOORU, sourcePostId = "$it") }
        val actions = mutableListOf<CreatorAction>()
        val state = accountState(AccountDetails(uploadCount = 40))
        show(state.updatingFeed {
            it.copy(cards = FeedCards(posts), errorMessage = "Refresh failed", failedRequest = CreatorRequestKind.REFRESH)
        }, actions)

        compose.onNodeWithText("Refresh failed", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Retry").performClick()

        compose.runOnIdle { assertEquals(listOf<CreatorAction>(CreatorAction.RetryPage), actions) }
    }

    @Test
    fun `an empty page under a long expanded bio scrolls to its message`() {
        val bio = (1..80).joinToString("\n") { "Bio line $it" }
        show(accountState(AccountDetails(uploadCount = 1, bio = bio)), marks = FeedMarks(watched = setOf(accountState(null).results.single().id)), filters = FeedFabRestoreState(hideWatched = true))
        compose.onNodeWithText("More").performClick()

        compose.onNodeWithText("No uploads match the current filters.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `Hide watched hides the posts the user has watched`() {
        val state = accountState(AccountDetails(uploadCount = 1))
        show(state, marks = FeedMarks(watched = setOf(state.results.single().id)), filters = FeedFabRestoreState(hideWatched = true))

        compose.onNodeWithText("No uploads match the current filters.").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land")
    fun `a landscape account folds its facts and feeds into the bar and shows the bio above the grid`() {
        val actions = mutableListOf<CreatorAction>()
        val details = AccountDetails(uploadCount = 312, followerCount = 2, bio = "Hello there")
        show(accountState(details), actions)

        compose.onNodeWithText(accountHeaderText(SourceKey.GELBOORU, details).line).assertIsDisplayed()
        compose.onNodeWithText("Hello there").assertIsDisplayed()
        compose.onNodeWithText("Favorites").performClick()

        compose.runOnIdle { assertEquals(listOf<CreatorAction>(CreatorAction.SelectFeed(AccountFeed.FAVORITES)), actions) }
    }
}
