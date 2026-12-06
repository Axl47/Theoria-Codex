package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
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
    private val filter get() = CodexTagFilter(index, selected, { selected = it }, sheet = null, onSheetChange = {}, searchable = true)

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

    @Test fun `the search chip follows a reordered or reloaded list, and a refresh keeps a typed draft (ADR 0247)`() {
        val whiskers = testPost(sourcePostId = "1", canonicalTags = listOf("whiskers"))
        val anchors = testPost(sourcePostId = "2", canonicalTags = listOf("anchors"))
        var shown by mutableStateOf(listOf(whiskers, anchors), referentialEqualityPolicy())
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
        compose.runOnIdle { shown = listOf(anchors, whiskers) }
        compose.waitUntilSettled(5_000) { opened?.searchable == true }
        compose.runOnIdle { shown = shown.map { it.copy() } }
        compose.waitUntilSettled(5_000) { opened?.searchable == true }
        compose.onNodeWithContentDescription("Search screen").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(true, opened?.focusOnOpen) }
        compose.onNodeWithText("Filter tags").performTextInput("wh")
        compose.runOnIdle { shown = shown + testPost(sourcePostId = "3", canonicalTags = listOf("whales")) }
        compose.waitUntilSettled(5_000) { compose.onAllNodesWithText("whales").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("wh").assertExists()
    }

    @Test fun `tags and suggestions from a stale index are not offered (ADR 0247)`() {
        val stale = CodexTagFilter(index, emptyList(), {}, sheet = null, onSheetChange = {}, searchable = false)
        assertEquals(emptyList<CodexTag>(), stale.tags)
        assertEquals(emptyList<CodexTag>(), stale.chipTags)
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
        val unready = CodexTagFilter(null, emptyList(), {}, sheet = null, onSheetChange = {}, searchable = false)
        compose.setContent {
            MaterialTheme { CodexDetailChipRow(CodexDetailChips(CodexSortMode.NEWEST_SAVED, CodexPostSortOptions, {}, unready, null)) }
        }
        compose.onNodeWithContentDescription("Search").assertIsNotEnabled()
    }

    @Test fun `the deck chip opens the swipe deck under its own name`() {
        var opened = false
        compose.setContent {
            MaterialTheme {
                CodexDetailChipRow(CodexDetailChips(CodexSortMode.NEWEST_SAVED, CodexPostSortOptions, {}, filter) { opened = true })
            }
        }
        compose.onNodeWithText("Swipe").performClick()
        compose.runOnIdle { assertEquals(true, opened) }
    }
}
