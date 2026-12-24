package com.theoriacodex.app.ui.components

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.post.PostMutationViewModel
import com.theoriacodex.app.post.StoredLikes
import com.theoriacodex.app.post.rememberShownLikes
import com.theoriacodex.app.related.LikeToggleOutcome
import com.theoriacodex.app.testing.ScreenPostActions
import com.theoriacodex.app.testing.cardHeart
import com.theoriacodex.app.testing.cardHeartReads
import com.theoriacodex.app.testing.menuLikeReads
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PostActionContextTest {
    @get:Rule val compose = createComposeRule()

    private val post = testPost(sourcePostId = "shared")
    private var menuOpen by mutableStateOf(false)

    private fun rememberCardAndMenu(): @Composable () -> Unit = {
        val cards = rememberFeedCardEnvironment(null, emptyMap(), FeedDurations.NONE)
        Column {
            FeedPostCard(post, cards, onClick = {}, onLongPress = { menuOpen = true }, modifier = Modifier.size(160.dp))
            if (menuOpen) PostActionSheet(post, onDismiss = { menuOpen = false }, tagContent = {})
        }
    }

    private fun assertBothRead(liked: Boolean) {
        compose.onNode(cardHeartReads(liked), useUnmergedTree = true).assertExists()
        menuOpen = true
        compose.onNode(menuLikeReads(liked)).assertExists()
        menuOpen = false
        compose.waitForIdle()
    }

    @Test fun `the heart and the hold menu like through the screen's action and read one liked set (ADR 0341)`() {
        val screen = ScreenPostActions()
        compose.setContent { MaterialTheme { screen.Provide(rememberCardAndMenu()) } }

        compose.onNode(cardHeart, useUnmergedTree = true).performClick()
        assertBothRead(liked = true)

        menuOpen = true
        compose.onNode(menuLikeReads(liked = true)).performClick()
        compose.runOnIdle { assertEquals(false, menuOpen) }
        assertBothRead(liked = false)

        menuOpen = true
        compose.onNodeWithText(SAVE_TO_CODEX_LABEL).performClick()
        compose.runOnIdle {
            assertEquals(listOf(post.id, post.id), screen.screenLikes)
            assertEquals(listOf(post.id), screen.screenSaves)
            assertEquals(emptyList<PostId>() to emptyList<PostId>(), screen.appLikes to screen.appSaves)
        }
    }

    @Test fun `a screen keeps the app's save when it gives only a like, and its context survives new lambdas (ADR 0341)`() {
        val appSaves = mutableListOf<PostId>()
        val likes = mutableListOf<String>()
        var screenLabel by mutableStateOf("first")
        val provided = mutableSetOf<PostMenuActions>()
        compose.setContent {
            CompositionLocalProvider(LocalPostMenuActions provides remember { PostMenuActions(saveToCodex = { appSaves += it.id }) }) {
                val label = screenLabel
                ProvidePostActions(toggleLike = { likes += label }) {
                    val actions = LocalPostMenuActions.current
                    SideEffect { provided += actions }
                }
            }
        }
        screenLabel = "second"
        compose.waitForIdle()
        val actions = provided.single()
        actions.toggleLike(post)
        actions.saveToCodex(post)
        assertEquals(listOf("second"), likes)
        assertEquals(listOf(post.id), appSaves)
    }

    @Test fun `a pending like fills the heart and the menu at the tap, and a failed write empties both and says so (ADR 0341)`() {
        val write = CompletableDeferred<LikeToggleOutcome>()
        val mutations = mutationsWith { write.await() }
        showWithMutations(mutations, stored = emptySet())

        compose.onNode(cardHeartReads(liked = false), useUnmergedTree = true).performClick()
        assertBothRead(liked = true)

        compose.runOnIdle { write.completeExceptionally(IllegalStateException("Room unavailable")) }
        assertBothRead(liked = false)
        compose.runOnIdle { assertEquals(listOf("Could not update Likes. Please try again."), mutations.feedback.notices.value.map { it.message }) }
    }

    @Test fun `a committed like or unlike keeps the heart and the menu on it until the stored likes catch up (ADR 0341)`() {
        val outcomes = ArrayDeque(listOf(LikeToggleOutcome.LIKED, LikeToggleOutcome.UNLIKED))
        val mutations = mutationsWith { outcomes.removeFirst() }
        val stored = showWithMutations(mutations, stored = emptySet())

        compose.onNode(cardHeartReads(liked = false), useUnmergedTree = true).performClick()
        assertBothRead(liked = true)
        compose.runOnIdle { stored.value = setOf(post.id) }
        assertBothRead(liked = true)
        compose.runOnIdle { assertEquals(emptyMap<String, Map<PostId, Boolean>>(), mutations.likeTargets.value) }

        compose.onNode(cardHeartReads(liked = true), useUnmergedTree = true).performClick()
        assertBothRead(liked = false)
        compose.runOnIdle { stored.value = emptySet() }
        assertBothRead(liked = false)
        compose.runOnIdle { assertEquals(emptyMap<String, Map<PostId, Boolean>>(), mutations.likeTargets.value) }
    }

    @Test fun `a pending unlike reads as not liked on the heart and the menu at once (ADR 0341)`() {
        val write = CompletableDeferred<LikeToggleOutcome>()
        showWithMutations(mutationsWith { write.await() }, stored = setOf(post.id))

        assertBothRead(liked = true)
        menuOpen = true
        compose.onNode(menuLikeReads(liked = true)).performClick()
        assertBothRead(liked = false)
    }

    private fun mutationsWith(toggle: suspend () -> LikeToggleOutcome) = PostMutationViewModel(
        InMemorySettingsRepository(), { _, _, _ -> toggle() }, TestScope(UnconfinedTestDispatcher(TestCoroutineScheduler())), Dispatchers.Unconfined,
    )

    private fun showWithMutations(mutations: PostMutationViewModel, stored: Set<PostId>): MutableState<Set<PostId>> {
        val settings = InMemorySettingsRepository()
        val profile = runBlocking { settings.observeSettings().first().recommendationProfiles.first() }
        val likes = mutableStateOf(stored)
        compose.setContent {
            val shown = rememberShownLikes(remember { derivedStateOf { StoredLikes(profile.profileId, likes.value) } }, mutations)
            val app = remember { PostMenuActions(likedPostIds = shown, toggleLike = { liked: Post -> mutations.like(profile, liked) }) }
            MaterialTheme { CompositionLocalProvider(LocalPostMenuActions provides app, content = rememberCardAndMenu()) }
        }
        return likes
    }
}
