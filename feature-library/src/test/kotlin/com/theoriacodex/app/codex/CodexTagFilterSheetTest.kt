package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.navigation.LocalTriageOpener
import com.theoriacodex.app.ui.navigation.TriageMode
import com.theoriacodex.app.ui.navigation.TriageOpener
import com.theoriacodex.app.ui.navigation.TriageRequest
import com.theoriacodex.app.ui.navigation.TriageSeed
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.domain.vision.PictureTags
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w411dp-h915dp")
class CodexTagFilterSheetTest {
    @get:Rule val compose = createComposeRule()
    private val index = CodexTagIndex(
        CodexSourceTags(
            listOf(
                testPost(sourcePostId = "1", canonicalTags = listOf("fog", "boats")),
                testPost(sourcePostId = "2", canonicalTags = listOf("boats", "snow")),
                testPost(sourcePostId = "3", canonicalTags = listOf("sea")),
            ),
        ),
    )
    private val tags = index.tags
    private var selected by mutableStateOf(emptyList<String>())
    private val filter get() = CodexTagFilter(index, selected, { selected = it }, sheet = null, onSheetChange = {})

    @Test fun `typing narrows the tags and choosing one filters at once`() {
        compose.setContent { MaterialTheme { CodexTagFilterSheet(filter, onSearchSites = {}, onDismiss = {}) } }
        compose.onNodeWithText("Filter tags").performTextInput("sn")
        compose.onNodeWithText("fog").assertDoesNotExist()
        compose.onNodeWithText("snow").performClick()
        compose.runOnIdle { assertEquals(listOf(tags.first { it.tag == "snow" }.key), selected) }
        compose.onNodeWithText("snow").assertIsSelected()
    }

    @Test fun `a chosen tag the index lost stays listed until it is cleared`() {
        selected = listOf("ghost")
        compose.setContent { MaterialTheme { CodexTagFilterSheet(filter, onSearchSites = {}, onDismiss = {}) } }
        compose.onNodeWithText("ghost").assertIsSelected().performClick()
        compose.runOnIdle { assertEquals(emptyList<String>(), selected) }
        compose.onNodeWithText("ghost").assertDoesNotExist()
    }

    @Test fun `the first chip shows the chosen tags and clears them`() {
        compose.setContent {
            MaterialTheme {
                CodexDetailChipRow(CodexDetailChips(CodexSortMode.NEWEST_SAVED, CodexPostSortOptions, {}, filter, null))
            }
        }
        compose.onNodeWithContentDescription("Search").assertExists()
        compose.runOnIdle { selected = listOf(tags.first { it.tag == "boats" }.key, tags.first { it.tag == "fog" }.key) }
        compose.onNodeWithText("boats, fog").assertExists()
        compose.onNodeWithContentDescription("Clear tags").performClick()
        compose.runOnIdle { assertEquals(emptyList<String>(), selected) }
        compose.onNodeWithContentDescription("Search").assertExists()
    }

    @Test fun `the search chip opens its screen's current tags, stays enabled for an equal reload and asks for the field focus (ADR 0247)`() {
        val cats = listOf(testPost(sourcePostId = "1", canonicalTags = listOf("whiskers")))
        val ships = listOf(testPost(sourcePostId = "2", canonicalTags = listOf("anchors")))
        var shown by mutableStateOf(cats)
        var opened: CodexTagFilter? = null
        compose.setContent {
            MaterialTheme {
                val filter = rememberCodexTagFilter("screen", shown, PictureTags.None.library, "Search screen", false, false) {}
                opened = filter
                Column {
                    CodexDetailChipRow(CodexDetailChips(CodexSortMode.NEWEST_SAVED, CodexPostSortOptions, {}, filter, null))
                    CodexTagSheets(filter, "screen", shown, emptySet(), null)
                }
            }
        }
        compose.waitUntilSettled(5_000) { opened?.searchable == true }
        compose.runOnIdle { shown = cats.map { it.copy() } }
        compose.onNodeWithContentDescription("Search screen").assertIsEnabled().performClick()
        compose.onNodeWithText("whiskers").assertExists()
        compose.runOnIdle { assertEquals(true, opened?.focusOnOpen) }
        compose.runOnIdle { shown = ships }
        compose.waitUntilSettled(5_000) { compose.onAllNodesWithText("anchors").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("whiskers").assertDoesNotExist()
    }

    @Test fun `a search request that arrives during selection is consumed without opening the sheet (ADR 0247)`() {
        var handled = false
        var opened: CodexTagFilter? = null
        compose.setContent {
            MaterialTheme {
                opened = rememberCodexTagFilter(
                    "screen", listOf(testPost(sourcePostId = "1", canonicalTags = listOf("fog"))), PictureTags.None.library,
                    "Search screen", selecting = true, sheetRequested = true,
                ) { handled = true }
            }
        }
        compose.waitUntilSettled(5_000) { handled }
        compose.runOnIdle { assertEquals(null, opened?.sheet) }
    }

    @Test fun `the search chip is disabled while the tag index is missing (ADR 0247)`() {
        val unready = CodexTagFilter(null, emptyList(), {}, sheet = null, onSheetChange = {})
        compose.setContent {
            MaterialTheme { CodexDetailChipRow(CodexDetailChips(CodexSortMode.NEWEST_SAVED, CodexPostSortOptions, {}, unready, null)) }
        }
        compose.onNodeWithContentDescription("Search").assertIsNotEnabled()
    }

    @Test fun `the deck chip opens the swipe deck under its own name`() {
        var opened = false
        compose.setContent {
            MaterialTheme {
                CodexDetailChipRow(CodexDetailChips(CodexSortMode.NEWEST_SAVED, CodexPostSortOptions, {}, filter, onTriage = { opened = true }))
            }
        }
        compose.onNodeWithText("Swipe").performClick()
        compose.runOnIdle { assertEquals(true, opened) }
    }

    @Test fun `sort unfiled shows only when there is something to sort and hands the unfiled likes to the deck (ADR 0247)`() {
        val likes = listOf(testPost(sourcePostId = "a"), testPost(sourcePostId = "b"), testPost(sourcePostId = "c"))
        var request: TriageRequest? = null
        var seed: TriageSeed? = null
        val opener = TriageOpener { asked, handed -> request = asked; seed = handed }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalTriageOpener provides opener,
                    LocalCodexPostIds provides mutableStateOf(setOf(likes[1].id)),
                ) {
                    CodexDetailChipRow(
                        CodexDetailChips(CodexSortMode.NEWEST_SAVED, CodexPostSortOptions, {}, filter, null, rememberSortUnfiledAction(LIKES_CODEX_ID_PREFIX + "_p", likes)),
                    )
                }
            }
        }
        compose.onNodeWithText("Sort unfiled").performClick()
        compose.runOnIdle {
            assertEquals(TriageRequest.codex(LIKES_CODEX_ID_PREFIX + "_p", TriageMode.Browse), request)
            assertEquals(listOf(likes[0].id, likes[2].id), seed?.posts?.map { it.id })
        }
    }

    @Test fun `sort unfiled is absent when every like is filed`() {
        val likes = listOf(testPost(sourcePostId = "a"))
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalTriageOpener provides TriageOpener { _, _ -> },
                    LocalCodexPostIds provides mutableStateOf(setOf(likes[0].id)),
                ) {
                    CodexDetailChipRow(
                        CodexDetailChips(CodexSortMode.NEWEST_SAVED, CodexPostSortOptions, {}, filter, null, rememberSortUnfiledAction(LIKES_CODEX_ID_PREFIX + "_p", likes)),
                    )
                }
            }
        }
        compose.onNodeWithText("Sort unfiled").assertDoesNotExist()
    }
}
