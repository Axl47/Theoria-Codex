package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import com.theoriacodex.app.testing.SteppedDispatcher
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.components.FeedDurations
import com.theoriacodex.app.ui.components.LocalFeedComputationContext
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
class CodexReadFailureTest {
    @get:Rule val compose = createComposeRule()

    private val background = SteppedDispatcher()
    private var posts by mutableStateOf<List<Post>?>(null)
    private var failed by mutableStateOf(true)

    @Test fun `a Library that could not be read says so without counting posts, and shows them once read (ADR 0296)`() {
        compose.setContent {
            CompositionLocalProvider(LocalFeedComputationContext provides background) {
                MaterialTheme {
                    CodexDetailScreen(
                        codexId = "library", codexName = "Library", posts = posts.orEmpty(), sortMode = CodexSortMode.NEWEST_SAVED,
                        availableSources = emptySet(), durations = FeedDurations.NONE,
                        onOpenViewer = { _, _, _ -> }, onAddPostsToAnotherCodex = {}, onRemovePosts = {}, onSavePostToDevice = {},
                        onBack = {}, load = (LibraryRead.Failed.takeIf { failed }).codexLoad(pending = posts == null), feedPosts = posts,
                    )
                }
            }
        }
        settle()
        assertShown(LIBRARY_READ_FAILED, 1)
        assertShown("0 posts", 0)

        posts = listOf(testPost(sourcePostId = "1"))
        failed = false
        settle()
        assertShown(LIBRARY_READ_FAILED, 0)
        assertShown("1 post", 1)
    }

    @Test fun `a Codex still loading shows its name without counting posts`() {
        failed = false
        compose.setContent {
            CompositionLocalProvider(LocalFeedComputationContext provides background) {
                MaterialTheme {
                    CodexDetailScreen(
                        codexId = "art", codexName = "Art", posts = posts.orEmpty(), sortMode = CodexSortMode.NEWEST_SAVED,
                        availableSources = emptySet(), durations = FeedDurations.NONE,
                        onOpenViewer = { _, _, _ -> }, onAddPostsToAnotherCodex = {}, onRemovePosts = {}, onSavePostToDevice = {},
                        onBack = {}, load = null.codexLoad(pending = posts == null), feedPosts = posts,
                    )
                }
            }
        }
        settle()
        assertShown("Art", 1)
        assertShown("0 posts", 0)

        posts = listOf(testPost(sourcePostId = "1"))
        settle()
        assertShown("1 post", 1)
    }

    private fun assertShown(text: String, count: Int) =
        assertEquals(text, count, compose.onAllNodesWithText(text).fetchSemanticsNodes().size)

    private fun settle() = repeat(3) {
        compose.waitForIdle()
        background.drain()
        compose.waitForIdle()
    }
}
