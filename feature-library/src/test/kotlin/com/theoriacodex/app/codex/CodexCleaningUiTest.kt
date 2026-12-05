package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CodexCleaningUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `collection action selects multiple comparisons while excluding target and removed choices`() {
        val likesId = ProfileLibraryIds.likes("profile-main")
        val codices = mutableStateOf(listOf(Codex("target", "Collection", 1), Codex("a", "Source A", 2), Codex("b", "Source B", 3)))
        var submitted: Pair<String, Set<String>>? = null
        compose.setContent { MaterialTheme {
            CodexListScreen(
                codices = codices.value, itemCounts = emptyMap(), codexCoverCandidates = emptyMap(),
                observeActionOptions = { flowOf(CodexActionOptions()) }, onOpenCodex = {}, onImportCodex = {},
                onDownloadCodex = {}, onShareCodex = {}, onFilterByTag = {}, onCommitReorder = {},
                onCreateCodex = {}, onRenameCodex = { _, _ -> }, onSetAutomaticTag = { _, _, _ -> }, onDeleteCodex = {},
                likesCodexId = likesId, onCleanCodex = { id, sources -> submitted = id to sources },
            )
        } }
        compose.onNodeWithText("Collection").performScrollTo().performTouchInput { longClick() }
        compose.onNodeWithText("Clean").performClick()
        compose.onNodeWithText("Clean Collection").assertIsDisplayed()
        compose.onNode(hasText("Collection") and isToggleable()).assertDoesNotExist()
        compose.onNodeWithText("Matching posts will also be unliked.").assertDoesNotExist()
        compose.onNodeWithText("Clean Codex").assertIsNotEnabled()
        compose.onNode(hasText("Source A") and isToggleable()).performClick()
        compose.onNode(hasText("Source B") and isToggleable()).performClick()
        compose.onNodeWithText("Clean Codex").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals("target" to setOf("a", "b"), submitted) }

        compose.onNodeWithText("Collection").performScrollTo().performTouchInput { longClick() }
        compose.onNodeWithText("Clean").performClick()
        compose.onNodeWithText("Clean Codex").assertIsNotEnabled()
        compose.onNode(hasText("Source A") and isToggleable()).performClick()
        compose.runOnIdle { codices.value = codices.value.filterNot { it.codexId == "a" }; submitted = null }
        compose.onNodeWithText("Clean Codex").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertNull(submitted) }
    }

    @Test fun `cleaning Likes warns about unliking and excludes itself from comparisons`() {
        val likes = Codex(ProfileLibraryIds.likes("profile-main"), "Likes", 1)
        var submitted: Set<String>? = null
        compose.setContent { MaterialTheme {
            CodexCleaningSheet(
                target = likes,
                codices = listOf(likes, Codex("a", "Source A", 2)),
                isLikesCodex = true,
                matches = mapOf("a" to setOf(PostId(SourceKey.PIXIV, "1"), PostId(SourceKey.PIXIV, "2"))),
                onDismiss = {},
                onClean = { submitted = it },
            )
        } }
        compose.onNodeWithText("Clean Likes").assertIsDisplayed()
        compose.onNodeWithText("Matching posts will also be unliked.").assertIsDisplayed()
        compose.onNode(hasText("Likes") and isToggleable()).assertDoesNotExist()
        compose.onNodeWithText("Clean Codex").assertIsNotEnabled()
        compose.onNode(hasText("Source A") and isToggleable()).performClick()
        compose.onNodeWithText("Remove 2 posts").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(setOf("a"), submitted) }
    }

    @Test fun `Review hands the chosen comparisons to the deck instead of removing`() {
        val target = Codex("target", "Collection", 1)
        var reviewed: Set<String>? = null
        var cleaned = false
        compose.setContent { MaterialTheme {
            CodexCleaningSheet(
                target = target,
                codices = listOf(target, Codex("a", "Source A", 2), Codex("b", "Source B", 3)),
                isLikesCodex = false,
                matches = mapOf("a" to setOf(PostId(SourceKey.PIXIV, "1")), "b" to emptySet()),
                onDismiss = {},
                onClean = { cleaned = true },
                onReview = { reviewed = it },
            )
        } }
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        compose.onNodeWithText("Review").assertIsNotEnabled()
        compose.onNode(hasText("Source B") and isToggleable()).performClick()
        compose.onNodeWithText("Review").assertIsNotEnabled()
        compose.onNode(hasText("Source A") and isToggleable()).performClick()
        compose.onNodeWithText("Review").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(setOf("a", "b") to false, reviewed to cleaned) }
    }

    @Test fun `a look-alike in a comparison enables Review while Remove still counts only the exact same posts (ADR 0243)`() {
        val target = Codex("target", "Collection", 1)
        var reviewed: Set<String>? = null
        compose.setContent { MaterialTheme {
            CodexCleaningSheet(
                target = target,
                codices = listOf(target, Codex("a", "Source A", 2)),
                isLikesCodex = false,
                matches = mapOf("a" to emptySet()),
                copies = mapOf("a" to setOf(PostId(SourceKey.PIXIV, "1"))),
                onDismiss = {},
                onClean = {},
                onReview = { reviewed = it },
            )
        } }
        compose.onNode(hasText("Source A") and isToggleable()).performClick()
        compose.onNodeWithText("Remove 0 posts").assertIsNotEnabled()
        compose.onNodeWithText("Review").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(setOf("a"), reviewed) }
    }
}
