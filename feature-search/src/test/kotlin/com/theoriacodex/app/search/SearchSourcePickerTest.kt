package com.theoriacodex.app.search

import android.app.Application
import com.theoriacodex.app.source.displayName
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.SemanticsNodeInteraction
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SearchSourcePickerTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun sourceMenuPreservesSelectionAndLongPressMultiSearch() {
        var scope by mutableStateOf(
            SearchSourceScope.fromSources(listOf(SourceKey.PIXIV, SourceKey.GELBOORU)),
        )
        val clicked = mutableListOf<QueryMode>()
        val toggled = mutableListOf<SourceKey>()

        composeRule.setContent {
            MaterialTheme {
                SearchSourcePicker(
                    draftSourceScope = scope,
                    sources = listOf(SourceKey.PIXIV, SourceKey.GELBOORU),
                    unifiedSources = emptySet(),
                    onModeSelected = { clicked += it },
                    onSourcesSelected = {},
                    onTemporarySourceToggled = { source ->
                        toggled += source
                        scope = SearchSourceScope.fromSources(scope.explicitSources - source)
                    },
                )
            }
        }

        composeRule.onNodeWithContentDescription("Search source: Unified, 2 sources").performClick()

        val unified = composeRule.onNodeWithContentDescription("Unified")
        val pixiv = composeRule.onNodeWithContentDescription("Pixiv")
        val gelbooru = composeRule.onNodeWithContentDescription("Gelbooru")
        pixiv.assertIsSelected()
        gelbooru.assertIsSelected()
        unified.assertIsNotSelected()
        assertHoldShortcut(pixiv)

        pixiv.performTouchInput {
            down(center)
            advanceEventTime(100)
            up()
        }
        unified.assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Search source: Unified, 2 sources").performClick()
        gelbooru.performTouchInput {
            down(center)
            advanceEventTime(1_000)
            up()
        }
        composeRule.runOnIdle {
            assertEquals(listOf(QueryMode.Source(SourceKey.PIXIV)), clicked)
            assertEquals(listOf(SourceKey.GELBOORU), toggled)
        }
        pixiv.assertIsSelected()
        gelbooru.assertIsNotSelected()
        composeRule.onNodeWithContentDescription("Search source: Pixiv").assertExists()
    }

    @Test
    fun unifiedHighlightsIncludedSourcesAndR34SubmenuReturnsToRoot() {
        val clicked = mutableListOf<QueryMode>()
        composeRule.setContent {
            MaterialTheme {
                SearchSourcePicker(
                    draftSourceScope = SearchSourceScope.GlobalUnified,
                    sources = listOf(
                        SourceKey.PIXIV, SourceKey.IWARA, SourceKey.RULE34XXX,
                        SourceKey.RULE34PAHEAL, SourceKey.RULE34VIDEO,
                    ),
                    unifiedSources = setOf(SourceKey.PIXIV, SourceKey.RULE34XXX),
                    onModeSelected = { clicked += it },
                    onSourcesSelected = {},
                    onTemporarySourceToggled = {},
                )
            }
        }
        composeRule.onNodeWithContentDescription("Search source: Unified, 2 sources").performClick()
        composeRule.onNodeWithContentDescription("Unified").assertIsSelected()
        composeRule.onNodeWithContentDescription("Pixiv").assertIsSelected()
        composeRule.onNodeWithContentDescription("Iwara").assertIsNotSelected()
        composeRule.onNodeWithContentDescription("R34").assertIsSelected().performClick()
        composeRule.onNodeWithContentDescription("Pixiv").assertDoesNotExist()
        composeRule.onNodeWithContentDescription(SourceKey.RULE34XXX.displayName()).assertIsSelected()
        composeRule.onNodeWithContentDescription(SourceKey.RULE34PAHEAL.displayName()).assertIsNotSelected()
        composeRule.onNodeWithText("Back to sources").performClick()
        composeRule.onNodeWithContentDescription("R34").performClick()
        composeRule.onNodeWithContentDescription(SourceKey.RULE34VIDEO.displayName()).performClick()
        composeRule.runOnIdle { assertEquals(listOf(QueryMode.Source(SourceKey.RULE34VIDEO)), clicked) }
    }

    @Test
    fun aUnifiedSearchOffersSourceMixAfterItsSourcesAndClosesTheMenu() {
        var opened = 0
        composeRule.setContent {
            MaterialTheme {
                SearchSourcePicker(
                    draftSourceScope = SearchSourceScope.GlobalUnified,
                    sources = listOf(SourceKey.PIXIV, SourceKey.GELBOORU),
                    unifiedSources = setOf(SourceKey.PIXIV, SourceKey.GELBOORU),
                    onModeSelected = {},
                    onSourcesSelected = {},
                    onTemporarySourceToggled = {},
                    onOpenSourceMix = { opened++ },
                )
            }
        }
        composeRule.onNodeWithContentDescription("Search source: Unified, 2 sources").performClick()
        composeRule.onNodeWithText("Source mix").performClick()
        composeRule.onNodeWithContentDescription("Pixiv").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    fun selectingSeveralSourcesAppliesOnlyWhenConfirmed() {
        var scope by mutableStateOf<SearchSourceScope>(SearchSourceScope.Single(SourceKey.PIXIV))
        val modes = mutableListOf<QueryMode>()
        val toggled = mutableListOf<SourceKey>()
        composeRule.setContent {
            MaterialTheme {
                SearchSourcePicker(
                    draftSourceScope = scope,
                    sources = listOf(SourceKey.PIXIV, SourceKey.GELBOORU, SourceKey.IWARA),
                    unifiedSources = emptySet(),
                    onModeSelected = { modes += it },
                    onSourcesSelected = { scope = SearchSourceScope.fromSources(it) },
                    onTemporarySourceToggled = { toggled += it },
                )
            }
        }
        val gelbooru = composeRule.onNodeWithContentDescription("Gelbooru")

        composeRule.onNodeWithContentDescription("Search source: Pixiv").performClick()
        composeRule.onNodeWithText("Select several").performClick()
        composeRule.onNodeWithContentDescription("Unified").assertDoesNotExist()
        gelbooru.assertIsOff().performClick().assertIsOn()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.runOnIdle { assertEquals(emptyList<SourceKey>(), toggled) }

        composeRule.onNodeWithText("Select several").performClick()
        gelbooru.assertIsOff().performClick()
        composeRule.onNodeWithContentDescription("Pixiv").performClick()
        composeRule.onNodeWithContentDescription("Iwara").performClick()
        composeRule.onNodeWithText("Use 2 sources").performClick()
        composeRule.runOnIdle {
            assertEquals(setOf(SourceKey.GELBOORU, SourceKey.IWARA), scope.explicitSources.toSet())
            assertEquals(emptyList<QueryMode>(), modes)
        }

        composeRule.onNodeWithContentDescription("Search source: Unified, 2 sources").performClick()
        composeRule.onNodeWithText("Select several").performClick()
        gelbooru.performClick()
        composeRule.onNodeWithText("Use 1 source").performClick()
        composeRule.runOnIdle {
            assertEquals(SearchSourceScope.Single(SourceKey.IWARA), scope)
            assertEquals(emptyList<QueryMode>(), modes)
        }
    }

    @Test
    fun backInsideASourceFolderReturnsToTheListAndKeepsTheTicks() {
        val applied = mutableListOf<Set<SourceKey>>()
        composeRule.setContent {
            MaterialTheme {
                SearchSourcePicker(
                    draftSourceScope = SearchSourceScope.Single(SourceKey.PIXIV),
                    sources = listOf(SourceKey.PIXIV, SourceKey.RULE34XXX, SourceKey.RULE34PAHEAL),
                    unifiedSources = emptySet(),
                    onModeSelected = {},
                    onSourcesSelected = { applied += it },
                    onTemporarySourceToggled = {},
                )
            }
        }
        composeRule.onNodeWithContentDescription("Search source: Pixiv").performClick()
        composeRule.onNodeWithText("Select several").performClick()
        composeRule.onNodeWithContentDescription("R34").performClick()
        composeRule.onNodeWithContentDescription(SourceKey.RULE34XXX.displayName()).performClick()
        pressBack()
        composeRule.onNodeWithContentDescription("Pixiv").assertIsOn()
        composeRule.onNodeWithText("Use 2 sources").performClick()
        composeRule.runOnIdle { assertEquals(listOf(setOf(SourceKey.PIXIV, SourceKey.RULE34XXX)), applied) }

        composeRule.onNodeWithContentDescription("Search source: Pixiv").performClick()
        composeRule.onNodeWithContentDescription("R34").performClick()
        pressBack()
        composeRule.onNodeWithContentDescription("Unified").assertExists()
        pressBack()
        composeRule.onNodeWithContentDescription("Unified").assertDoesNotExist()
    }

    @Suppress("DEPRECATION")
    private fun pressBack() {
        composeRule.runOnIdle { ShadowDialog.getLatestDialog().onBackPressed() }
        composeRule.waitForIdle()
    }

    private fun assertHoldShortcut(node: SemanticsNodeInteraction) {
        val config = node.fetchSemanticsNode().config
        assertEquals(Role.Button, config[SemanticsProperties.Role])
        assertTrue(config.contains(SemanticsActions.OnClick))
        assertEquals("Add or remove Pixiv from Unified search", config[SemanticsActions.OnLongClick].label)
    }
}
