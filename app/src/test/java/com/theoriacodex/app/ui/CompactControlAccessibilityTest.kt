package com.theoriacodex.app.ui

import org.junit.Assert.assertEquals
import com.theoriacodex.app.settings.SettingsHost
import com.theoriacodex.app.settings.SettingsLink
import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher.Companion.expectValue
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.search.SearchResultCard
import com.theoriacodex.app.settings.SettingsPage
import com.theoriacodex.app.settings.SettingsScreen
import com.theoriacodex.app.settings.SettingsUiState
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.components.SourceSelector
import com.theoriacodex.data.storage.CorruptionRecovery
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CompactControlAccessibilityTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `search like is a checkbox with a full touch target and toggles its state`() {
        var liked by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                SearchResultCard(
                    post = testPost(SourceKey.GELBOORU, "accessibility-card"),
                    pixivUgoiraClient = null,
                    liked = liked,
                    onToggleLike = { liked = !liked },
                    onClick = {},
                )
            }
        }

        val like = compose.onNodeWithContentDescription("Like post")
        like.assertRole(Role.Checkbox)
        like.assertIsOff().assertStateDescription("Not liked")
        like.assertTouchWidthIsEqualTo(48.dp)
        like.assertTouchHeightIsEqualTo(48.dp)
        compose.onNodeWithTag("Search like visual", useUnmergedTree = true)
            .assertWidthIsEqualTo(30.dp)
            .assertHeightIsAtLeast(30.dp)

        like.performClick()

        like.assertIsOn().assertStateDescription("Liked")
    }

    @Test
    fun `source selector exposes its selection and expanded state`() {
        var expanded by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                SourceSelector(
                    selectedSource = SourceKey.PIXIV,
                    availableSources = listOf(SourceKey.PIXIV, SourceKey.GELBOORU),
                    allSourcesLabel = "Unified",
                    accessibilityLabel = "Filter History by source",
                    enabled = true,
                    expanded = expanded,
                    onExpandedChange = { expanded = it },
                    onSourceSelected = {},
                )
            }
        }

        val selector = compose.onNodeWithContentDescription("Filter History by source")
        selector.assertRole(Role.DropdownList)
        selector.assertStateDescription("Collapsed; Pixiv selected")
        selector.assertTouchHeightIsEqualTo(48.dp)
        assertTrue(selector.fetchSemanticsNode().config.contains(SemanticsActions.Expand))

        selector.performClick()

        selector.assertStateDescription("Expanded; Pixiv selected")
        assertTrue(selector.fetchSemanticsNode().config.contains(SemanticsActions.Collapse))
    }

    @Test
    fun `settings rows expose button semantics, 48dp height, and open their page`() {
        var opened: SettingsLink? = null
        compose.setContent {
            MaterialTheme {
                SettingsScreen(state = SettingsUiState(), onAction = {}, host = SettingsHost(onOpen = { opened = it }))
            }
        }

        val row = compose.onNode(hasText("Storage & cache") and hasClickAction()).performScrollTo()
        row.assertRole(Role.Button)
        row.assertHeightIsAtLeast(48.dp)
        row.performClick()

        compose.runOnIdle {
            assertEquals(SettingsLink(SettingsPage.STORAGE), opened)
        }
    }

    @Test
    fun `a recovered store shows preserved summary and checksum without path or reset action`() {
        val fullPath = "/private/app/data/query_store.json.corrupt-7-${"a".repeat(64)}"
        compose.setContent {
            MaterialTheme {
                SettingsScreen(
                    state = SettingsUiState(
                        recoveredStores = listOf(
                            CorruptionRecovery(
                                reason = "query_store.json contains malformed JSON",
                                backupPath = fullPath,
                                logicalStore = "Saved searches",
                                logicalFile = "query_store.json",
                                sha256 = "a".repeat(64),
                                byteCount = 7L,
                            ),
                        ),
                    ),
                    onAction = {},
                    link = SettingsLink(SettingsPage.STORAGE),
                )
            }
        }

        compose.onNode(hasText("Saved searches was reset", substring = true))
            .performScrollTo()
            .assert(hasText("unreadable local data was preserved", substring = true))
            .assert(hasText("checksum aaaaaaaa", substring = true))
        compose.onAllNodesWithText("Recovered storage (1)").assertCountEquals(1)
        compose.onAllNodesWithText(fullPath, substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("Reset recovered storage").assertCountEquals(0)
    }

    private fun SemanticsNodeInteraction.assertRole(expected: Role) =
        assert(expectValue(SemanticsProperties.Role, expected))

    private fun SemanticsNodeInteraction.assertStateDescription(expected: String) =
        assert(expectValue(SemanticsProperties.StateDescription, expected))
}
