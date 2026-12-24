package com.theoriacodex.app.creator

import com.theoriacodex.app.testing.ScreenPostActions
import com.theoriacodex.app.testing.assertHeartAndMenuAgree
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.ui.components.FeedMarks
import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.theoriacodex.app.creator.state.CreatorUiState
import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.related.begin
import com.theoriacodex.app.related.complete
import com.theoriacodex.app.related.testRelatedController
import com.theoriacodex.app.related.testRelatedShelf
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.FeedFabRestoreState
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
class CreatorRelatedPostsScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `hide liked retains the seed until the related shelf is dismissed`() {
        val seed = testPost(sourcePostId = "seed")
        val state = mutableStateOf(CreatorUiState(
            creator = CreatorProfile(SourceKey.PIXIV, "Artist", profileId = "artist"),
            queryHash = "creator:PIXIV:artist",
            cards = FeedCards(listOf(seed)),
        ))
        val pending = mutableStateOf(false)
        val screen = ScreenPostActions { pending.value = true }
        val related = mutableStateOf<RelatedPostsUiState>(RelatedPostsUiState.Idle)
        val controller = testRelatedController(state = { related.value }, updateState = { related.value = it })
        compose.setContent {
            MaterialTheme {
                screen.Provide {
                    CreatorProfileScreen(
                        state = state.value,
                        related = testRelatedShelf(related.value, controller),
                        marks = FeedMarks(
                            liked = screen.liked.value,
                            saved = screen.liked.value,
                            pendingLikes = if (pending.value) setOf(seed.id) else emptySet(),
                        ),
                        fabRestoreState = FeedFabRestoreState(hideLiked = true, hideSaved = true),
                        onAction = {},
                        onOpenUrl = {},
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Like post").assertIsOff().performClick()
        compose.onNodeWithContentDescription("Like post").assertIsOn()
        compose.runOnIdle {
            val loading = RelatedPostsUiState.Idle.begin(seed, 0, 1)
            related.value = loading.complete(loading.request, emptyList(), setOf(seed.id))
            pending.value = false
        }
        compose.onNodeWithText("No new related posts").assertIsDisplayed()
        compose.onNodeWithContentDescription("Like post").assertIsOn()
        compose.runOnIdle { assertEquals(listOf(seed.id), screen.screenLikes) }
        compose.onNodeWithText("Dismiss").performClick()
        val emptyMessage = "No uploads match the current filters."
        compose.waitUntilSettled(5_000) { compose.onAllNodesWithText(emptyMessage).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(emptyMessage).assertIsDisplayed()
    }

    @Test
    fun `the creator page's heart and its hold menu like through one context and agree (ADR 0341)`() {
        val post = testPost(sourcePostId = "upload")
        val screen = ScreenPostActions()
        compose.setContent {
            MaterialTheme {
                screen.Provide {
                    CreatorProfileScreen(
                        state = CreatorUiState(
                            creator = CreatorProfile(SourceKey.PIXIV, "Artist", profileId = "artist"),
                            queryHash = "creator:PIXIV:artist",
                            cards = FeedCards(listOf(post)),
                        ),
                        related = testRelatedShelf(),
                        marks = FeedMarks.NONE,
                        onAction = {},
                        onOpenUrl = {},
                    )
                }
            }
        }

        compose.assertHeartAndMenuAgree(post.id, screen)
    }
}
