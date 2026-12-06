package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.theoriacodex.app.codex.LiveCodexRefreshTest.FakeOwner
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.domain.model.Post
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LiveCodexMoreLikeTest {
    @get:Rule val compose = createComposeRule()

    private val tapped = mutableListOf<List<Post>>()

    private fun show(posts: List<Post>) = compose.setContent {
        val owner = FakeOwner()
        MaterialTheme {
            CodexDetailScreen(
                codexId = FOLLOWED_CODEX_ID, codexName = "Followed", posts = posts, sortMode = CodexSortMode.NEWEST_SAVED,
                availableSources = emptySet(), onOpenViewer = { _, _, _ -> }, onAddPostsToAnotherCodex = {}, onRemovePosts = {},
                onSavePostToDevice = {}, onBack = {}, liveOwner = owner,
                customHeader = { feed, grid -> LiveCodexHeader(
                    "Followed", FOLLOWED_CODEX_ID, owner, emptyMap(), feed, posts, grid, {}, branches = "Authors",
                    manageLabel = "Authors", onManage = {}, onMoreLike = { tapped += it },
                ) },
            )
        }
    }

    @Test fun `a live Codex header offers More like this Codex with the posts it shows (ADR 0248)`() {
        val posts = listOf(testPost(sourcePostId = "a"), testPost(sourcePostId = "b"))
        show(posts)

        compose.onNodeWithContentDescription("More like this Codex").performClick()

        compose.runOnIdle { assertEquals(posts.map(Post::id).toSet(), tapped.single().map(Post::id).toSet()) }
    }

    @Test fun `an empty live Codex cannot launch it`() {
        show(emptyList())

        compose.onNodeWithContentDescription("More like this Codex").assertIsNotEnabled()
    }
}
