package com.theoriacodex.app.ui.components

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class UpNextSheetTest {
    @get:Rule val compose = createComposeRule()

    private val first = testPost().copy(id = PostId(SourceKey.PIXIV, "first"))
    private val second = testPost().copy(id = PostId(SourceKey.PIXIV, "second"))
    private val state = mutableStateOf(emptyList<Post>())
    private val queue = PostQueueActions(
        posts = state,
        playNext = { post -> state.value = listOf(post) + state.value.filterNot { it.id == post.id } },
        add = { post -> state.value = state.value.filterNot { it.id == post.id } + post },
        remove = { id ->
            val before = state.value
            state.value = before.filterNot { it.id == id }
            val undo = { state.value = before }
            undo
        },
    )

    private fun show(post: Post) = compose.setContent {
        MaterialTheme {
            CompositionLocalProvider(LocalPostMenuActions provides PostMenuActions(queue = queue)) {
                PostActionSheet(post = post, onDismiss = {}, tagContent = {})
            }
        }
    }

    @Test fun `a queued post shows its place and opens the queue to reorder, remove and undo`() {
        state.value = listOf(first, second)
        show(second)

        compose.onNodeWithText("2 of 2").assertExists()
        compose.onNodeWithContentDescription("Remove from queue").assertExists()
        compose.onNodeWithText("Play next").assertExists()
        compose.onNodeWithText("Add to queue").assertDoesNotExist()
        compose.onNodeWithText("Up next").performClick()

        compose.onNodeWithContentDescription("Move 1 of 2 to front").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Move 2 of 2 to front").performClick()
        compose.runOnIdle { assertEquals(listOf(second, first), state.value) }
        compose.onNodeWithContentDescription("Remove 1 of 2").performClick()
        compose.runOnIdle { assertEquals(listOf(first), state.value) }
        compose.onNodeWithText("Undo").performClick()
        compose.runOnIdle { assertEquals(listOf(second, first), state.value) }
        compose.onNodeWithText("Undo").assertDoesNotExist()
    }

    @Test fun `an unqueued post reaches a nonempty queue from its queue rows`() {
        state.value = listOf(first)
        show(second)

        compose.onNodeWithText("Add to queue").assertExists()
        compose.onNodeWithText("Up next · 1").performClick()
        compose.onNodeWithContentDescription("Remove 1 of 1").performClick()
        compose.onNodeWithText("Nothing queued").assertExists()
        compose.onNodeWithText("Undo").assertExists()
    }

    @Test fun `an empty queue adds nothing to the menu`() {
        show(second)

        compose.onNodeWithText("Play next").assertExists()
        compose.onNodeWithText("Up next", substring = true).assertDoesNotExist()
    }
}
