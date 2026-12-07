package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CodexMoreLikeUiTest {
    @get:Rule val compose = createComposeRule()

    private fun show(
        itemCounts: Map<String, Int>,
        onPlay: ((String) -> Unit)? = null,
        actionPosts: List<Post>? = null,
        onMoreLike: ((Codex) -> Unit)?,
    ) {
        compose.setContent { MaterialTheme {
            CodexListScreen(
                codices = listOf(Codex("foxes", "Foxes", 1)), itemCounts = itemCounts, codexCoverCandidates = emptyMap(),
                observeActionOptions = { flowOf(CodexActionOptions()) }, onOpenCodex = {}, onImportCodex = {},
                onDownloadCodex = {}, onShareCodex = {}, onFilterByTag = {}, onCommitReorder = {},
                onCreateCodex = {}, onRenameCodex = { _, _ -> }, onSetAutomaticTag = { _, _, _ -> }, onDeleteCodex = {},
                likesCodexId = ProfileLibraryIds.likes("profile-main"), onCleanCodex = { _, _ -> },
                actionPosts = actionPosts,
                onMoreLikeCodex = onMoreLike,
                onPlayCodex = onPlay,
            )
        } }
        compose.onNodeWithText("Foxes").performScrollTo().performTouchInput { longClick() }
    }

    @Test fun `the overflow offers More like this Codex and hands over the Codex id`() {
        val tapped = mutableListOf<String>()
        show(mapOf("foxes" to 3)) { tapped += it.codexId }

        compose.onNodeWithText("More like this Codex").performClick()

        compose.runOnIdle { assertEquals(listOf("foxes"), tapped) }
    }

    @Test fun `Play hands over the Codex id`() {
        val played = mutableListOf<String>()
        show(mapOf("foxes" to 3), onPlay = { played += it }, onMoreLike = null)
        compose.onNodeWithText("Play").performClick()
        compose.runOnIdle { assertEquals(listOf("foxes"), played) }
    }

    @Test fun `an empty Codex cannot play`() {
        show(mapOf("foxes" to 0), onPlay = {}, onMoreLike = null)

        compose.onNodeWithText("Play").assertIsNotEnabled()
    }

    @Test fun `an empty Codex cannot launch it`() {
        show(mapOf("foxes" to 0)) { }

        compose.onNodeWithText("More like this Codex").assertIsNotEnabled()
    }

    @Test fun `a detail screen whose filters show nothing cannot play or launch, even though the Codex holds posts`() {
        show(mapOf("foxes" to 3), onPlay = {}, actionPosts = emptyList()) { }

        compose.onNodeWithText("Play").assertIsNotEnabled()
        compose.onNodeWithText("More like this Codex").assertIsNotEnabled()
    }

    @Test fun `a detail screen showing posts can play before the Codex count arrives`() {
        show(emptyMap(), onPlay = {}, actionPosts = listOf(testPost(sourcePostId = "fox"))) { }

        compose.onNodeWithText("Play").assertIsEnabled()
    }

    @Test fun `without a launcher the item is not offered`() {
        show(mapOf("foxes" to 3), onMoreLike = null)

        compose.onNodeWithText("More like this Codex").assertDoesNotExist()
    }
}
