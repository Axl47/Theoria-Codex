package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.Codex
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SmartCodexLibraryUiTest {
    @get:Rule val compose = createComposeRule()

    private val smartId = ProfileLibraryIds.smartCodex(DEFAULT_MAIN_PROFILE_ID, "rule")

    @Test fun `a Smart tile is marked and its sheet offers no Share, Download, offline or Clean (ADR 0257)`() {
        compose.setContent { MaterialTheme {
            CodexListScreen(
                codices = listOf(Codex(smartId, "Foxes", 1)), itemCounts = mapOf(smartId to 4), codexCoverCandidates = emptyMap(),
                observeActionOptions = { flowOf(CodexActionOptions()) }, onOpenCodex = {}, onImportCodex = {},
                onDownloadCodex = {}, onShareCodex = {}, onFilterByTag = {}, onCommitReorder = {},
                onCreateCodex = {}, onRenameCodex = { _, _ -> }, onSetAutomaticTag = { _, _, _ -> }, onDeleteCodex = {},
                likesCodexId = ProfileLibraryIds.likes(DEFAULT_MAIN_PROFILE_ID), onCleanCodex = { _, _ -> },
                onMakeAvailableOffline = {},
            )
        } }
        compose.onNodeWithContentDescription("Smart Codex").assertExists()

        compose.onNodeWithText("Foxes").performScrollTo().performTouchInput { longClick() }
        compose.onNodeWithText("Rename").assertExists()
        listOf("Share", "Download", "Make available offline", "Clean").forEach { compose.onNodeWithText(it).assertDoesNotExist() }
    }

    @Test fun `only item-holding Codices of the profile take saves (ADR 0257)`() {
        assertFalse(codexTakesSaves(smartId, DEFAULT_MAIN_PROFILE_ID))
        assertTrue(codexTakesSaves("hand", DEFAULT_MAIN_PROFILE_ID))
    }
}
