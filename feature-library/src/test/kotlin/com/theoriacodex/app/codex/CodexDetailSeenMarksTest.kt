package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.theoriacodex.app.ui.components.SeenPosts
import com.theoriacodex.app.ui.components.SeenPostsReport
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CodexDetailSeenMarksTest {
    @get:Rule val compose = createComposeRule()

    private val post: Post = ImageRef(null, "/missing/post.jpg", "image/jpeg").let { media ->
        testPost(sourcePostId = "unread").copy(preview = media, full = media, media = listOf(media))
    }
    private val unread = mutableStateOf(emptySet<PostId>())
    private val seen = mutableListOf<PostId>()

    @Test fun `a post that turns unread under the filter sheet stays unread (ADR 0019)`() {
        show(covered = mutableStateOf(false))
        compose.onNodeWithContentDescription("Filter and sort").performClick()
        compose.onNodeWithTag("codex-filter-scroll").assertExists()
        unread.value = setOf(post.id)
        compose.runOnIdle { assertEquals(emptyList<PostId>(), seen) }
    }

    @Test fun `a sheet the route opens over the grid holds marks until it closes (ADR 0019)`() {
        val covered = mutableStateOf(true)
        show(covered)
        unread.value = setOf(post.id)
        compose.runOnIdle { assertEquals(emptyList<PostId>(), seen) }
        covered.value = false
        compose.runOnIdle { assertEquals(listOf(post.id), seen) }
    }

    private fun show(covered: MutableState<Boolean>) = compose.setContent {
        MaterialTheme {
            CodexDetailScreen(
                codexId = FOLLOWED_CODEX_ID, codexName = "Followed", posts = listOf(post), sortMode = CodexSortMode.NEWEST_SAVED,
                availableSources = emptySet(), onOpenViewer = { _, _, _ -> }, onAddPostsToAnotherCodex = {}, onRemovePosts = {},
                onSavePostToDevice = {}, onBack = {},
                unreadPostIds = unread.value, onNewPostsSeen = SeenPostsReport(SeenPosts()) { seen += it }, covered = { covered.value },
            )
        }
    }
}
