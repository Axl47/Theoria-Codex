package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAncestors
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.theoriacodex.data.repository.CodexLibrarySort
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.RecommendationProfile
import com.theoriacodex.domain.model.Codex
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
class SaveToCodexSheetTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `already saved indicators follow profile and membership changes`() {
        val likes = ProfileLibraryIds.likes("main")
        val containing = mutableStateOf(setOf("a", likes))
        compose.setContent {
            MaterialTheme {
                SaveToCodexSheet(
                    profiles = listOf(RecommendationProfile("main", "Main"), RecommendationProfile("alt", "Alt")),
                    initialProfileId = "main",
                    codicesByProfile = mapOf(
                        "main" to listOf(Codex("a", "Art", 0), Codex(likes, "Likes", 0)),
                        "alt" to listOf(Codex("b", "Other", 0)),
                    ),
                    codexItemCounts = emptyMap(), codexCoverCandidates = emptyMap(),
                    containingCodexIds = containing.value,
                    onCreateCodex = { _, _ -> }, onSelectCodex = {}, onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Art").assertIsDisplayed()
        compose.onNodeWithContentDescription("Already in Codex").assertIsDisplayed()
        compose.runOnIdle { containing.value = setOf(likes) }
        compose.onNodeWithContentDescription("Already in Codex").assertDoesNotExist()
        compose.runOnIdle { containing.value = setOf("a") }
        compose.onNodeWithText("Main", substring = false).performClick()
        compose.onNodeWithText("Other").assertIsDisplayed()
        compose.onNodeWithContentDescription("Already in Codex").assertDoesNotExist()
    }

    @Config(qualifiers = "w891dp-h411dp-land-mdpi")
    @Test fun `sideways the sheet keeps clear of a navigation bar on either side`() {
        compose.setContent {
            MaterialTheme {
                SaveToCodexSheet(
                    profiles = listOf(RecommendationProfile("main", "Main")), initialProfileId = "main",
                    codicesByProfile = mapOf("main" to listOf(Codex("a", "Art", 0), Codex("b", "Birds", 0))),
                    codexItemCounts = emptyMap(), codexCoverCandidates = emptyMap(),
                    onCreateCodex = { _, _ -> }, onSelectCodex = {}, onDismiss = {},
                )
            }
        }
        fun turn(left: Int, right: Int) = compose.runOnIdle {
            val bar = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(left, 0, right, 0)).build()
            ViewCompat.dispatchApplyWindowInsets(ShadowDialog.getLatestDialog().window!!.decorView, bar)
        }
        turn(left = 48, right = 0)
        assertTrue(compose.onNodeWithContentDescription("Close save menu").getUnclippedBoundsInRoot().left >= 48.dp)
        turn(left = 0, right = 48)
        assertTrue(compose.onNodeWithText("Birds").getUnclippedBoundsInRoot().right <= 843.dp)
    }

    @Config(qualifiers = "w411dp-h1000dp")
    @Test fun `tag relevance is default and toggle restores library order while search stays active`() {
        compose.setContent {
            MaterialTheme {
                SaveToCodexSheet(
                    profiles = listOf(RecommendationProfile("main", "Main")), initialProfileId = "main",
                    codicesByProfile = mapOf("main" to listOf(
                        Codex("a", "Art first", 0),
                        Codex("b", "Art relevant", 0),
                        Codex("c", "Art tied", 0),
                        Codex("d", "Art saved", 0),
                    )),
                    codexItemCounts = mapOf("a" to 10, "b" to 2, "c" to 5, "d" to 0),
                    codexCoverCandidates = emptyMap(),
                    librarySort = CodexLibrarySort.MOST_ITEMS,
                    containingCodexIds = setOf("d"),
                    relevanceScores = mapOf("b" to 0.5, "c" to 0.5),
                    onCreateCodex = { _, _ -> }, onSelectCodex = {}, onDismiss = {},
                )
            }
        }
        fun assertBefore(first: String, second: String) {
            val firstY = compose.onNodeWithText(first).fetchSemanticsNode().boundsInRoot.top
            val secondY = compose.onNodeWithText(second).fetchSemanticsNode().boundsInRoot.top
            org.junit.Assert.assertTrue("$first should precede $second", firstY < secondY)
        }
        assertBefore("Art saved", "Art tied")
        assertBefore("Art tied", "Art relevant")
        assertBefore("Art relevant", "Art first")
        compose.onNodeWithText("Search Codices").performTextReplacement("Art")
        compose.onNodeWithContentDescription("Sort: tag relevance. Switch to library order").performClick()
        assertBefore("Art saved", "Art first")
        assertBefore("Art first", "Art tied")
        assertBefore("Art tied", "Art relevant")
        compose.onNodeWithContentDescription("Sort: library order. Switch to tag relevance").performClick()
        assertBefore("Art saved", "Art tied")
        assertBefore("Art tied", "Art relevant")
        assertBefore("Art relevant", "Art first")
    }

    @Test fun `Likes is never a save target, in any profile`() {
        val main = "profile-main"
        val other = "alt"
        var selected: String? = null
        compose.setContent {
            MaterialTheme {
                SaveToCodexSheet(
                    profiles = listOf(RecommendationProfile(main, "Main"), RecommendationProfile(other, "Alt")),
                    initialProfileId = main,
                    codicesByProfile = mapOf(
                        main to listOf(Codex(ProfileLibraryIds.likes(main), "Likes", 0), Codex("a", "Landscapes", 0)),
                        other to listOf(Codex(ProfileLibraryIds.likes(other), "Likes (Alt)", 0)),
                    ),
                    codexItemCounts = emptyMap(), codexCoverCandidates = emptyMap(), onCreateCodex = { _, _ -> },
                    onSelectCodex = { selected = it }, onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Saved").assertDoesNotExist()
        compose.onNodeWithText("Likes").assertDoesNotExist()
        compose.onNodeWithText("Landscapes").performClick()
        compose.runOnIdle { assertEquals("a", selected) }
        compose.onNodeWithText("Main", substring = false).performClick()
        compose.onNodeWithText("Likes (Alt)").assertDoesNotExist()
        compose.onNodeWithText("No Codices in this profile yet.").assertIsDisplayed()
    }

    @Config(qualifiers = "w800dp-h400dp-land")
    @Test fun `landscape puts the controls beside a two-column list`() {
        compose.setContent {
            MaterialTheme {
                SaveToCodexSheet(
                    profiles = listOf(RecommendationProfile("main", "Main")), initialProfileId = "main",
                    codicesByProfile = mapOf("main" to listOf(Codex("a", "Art", 0), Codex("b", "Moss", 0))),
                    codexItemCounts = emptyMap(), codexCoverCandidates = emptyMap(), relevanceScores = emptyMap(),
                    onCreateCodex = { _, _ -> }, onSelectCodex = {}, onDismiss = {},
                )
            }
        }
        fun bounds(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot
        assertEquals(bounds("Art").top, bounds("Moss").top)
        org.junit.Assert.assertTrue(bounds("Create Codex").right < bounds("Art").left)
    }

    @Test fun `with one profile there is no profile row`() {
        compose.setContent {
            MaterialTheme {
                SaveToCodexSheet(
                    profiles = listOf(RecommendationProfile("main", "Main")), initialProfileId = "main",
                    codicesByProfile = mapOf("main" to listOf(Codex("a", "Art", 0))),
                    codexItemCounts = emptyMap(), codexCoverCandidates = emptyMap(),
                    onCreateCodex = { _, _ -> }, onSelectCodex = {}, onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Art").assertIsDisplayed()
        compose.onNodeWithText("Main").assertDoesNotExist()
    }

    @Test fun `search filters eligible names and keeps profile switching and selection working`() {
        var selectedId: String? = null
        compose.setContent {
            MaterialTheme {
                SaveToCodexSheet(
                    profiles = listOf(RecommendationProfile("main", "Main"), RecommendationProfile("alt", "Alt")),
                    initialProfileId = "main",
                    codicesByProfile = mapOf(
                        "main" to listOf(Codex("a", "Landscapes", 0), Codex("b", "Portraits", 0),
                            Codex("excluded", "Landscape source", 0)),
                        "alt" to listOf(Codex("c", "Landscape sketches", 0)),
                    ),
                    codexItemCounts = emptyMap(),
                    codexCoverCandidates = emptyMap(),
                    excludedCodexIds = setOf("excluded"),
                    onCreateCodex = { _, _ -> },
                    onSelectCodex = { selectedId = it },
                    onDismiss = {},
                )
            }
        }
        val search = compose.onNodeWithText("Search Codices")
        search.performTextReplacement("  LANDscape  ")
        compose.onNodeWithText("Landscapes").assertIsDisplayed()
        compose.onNodeWithText("Portraits").assertDoesNotExist()
        compose.onNodeWithText("Landscape source").assertDoesNotExist()
        search.performTextReplacement("missing")
        compose.onNodeWithText("No matching Codices.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear Codex search").performClick()
        compose.onNodeWithText("Portraits").performScrollTo().assertIsDisplayed()
        search.performTextReplacement("landscape")
        compose.onNodeWithText("Main", substring = false).performClick()
        compose.onNodeWithText("Landscape sketches").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals("c", selectedId) }
    }
}
