package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.Codex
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

    private fun show(itemCounts: Map<String, Int>, onPlay: ((String) -> Unit)? = null, onMoreLike: ((Codex) -> Unit)?) {
        compose.setContent { MaterialTheme {
            CodexListScreen(
                codices = listOf(Codex("foxes", "Foxes", 1)), itemCounts = itemCounts, codexCoverCandidates = emptyMap(),
                observeActionOptions = { flowOf(CodexActionOptions()) }, onOpenCodex = {}, onImportCodex = {},
                onDownloadCodex = {}, onShareCodex = {}, onFilterByTag = {}, onCommitReorder = {},
                onCreateCodex = {}, onRenameCodex = { _, _ -> }, onSetAutomaticTag = { _, _, _ -> }, onDeleteCodex = {},
                likesCodexId = ProfileLibraryIds.likes("profile-main"), onCleanCodex = { _, _ -> },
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

    @Test fun `without a launcher the item is not offered`() {
        show(mapOf("foxes" to 3), onMoreLike = null)

        compose.onNodeWithText("More like this Codex").assertDoesNotExist()
    }
}
