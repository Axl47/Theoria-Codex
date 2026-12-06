package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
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

    @Test fun `the search chip opens only its own Codex's tags and asks for the field focus (ADR 0247)`() {
        val cats = listOf(testPost(sourcePostId = "1", canonicalTags = listOf("whiskers")))
        val ships = listOf(testPost(sourcePostId = "2", canonicalTags = listOf("anchors")))
        var shown by mutableStateOf(cats)
        var opened: CodexTagFilter? = null
        compose.setContent {
            MaterialTheme {
                val name = if (shown === cats) "Cats" else "Ships"
                val filter = rememberCodexTagFilter(name, shown, PictureTags.None.library, "Search $name", false) {}
                opened = filter
                Column {
                    CodexDetailChipRow(CodexDetailChips(CodexSortMode.NEWEST_SAVED, CodexPostSortOptions, {}, filter, null))
                    CodexTagSheets(filter, name, shown, emptySet(), null)
                }
            }
        }
        compose.waitUntilSettled(5_000) { compose.onAllNodesWithContentDescription("Search Cats").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Search Cats").performClick()
        compose.onNodeWithText("whiskers").assertExists()
        compose.onNodeWithText("anchors").assertDoesNotExist()
        compose.runOnIdle { assertEquals(true, opened?.focusOnOpen) }
    }

    @Test fun `the search chip waits until the tag index covers the posts (ADR 0247)`() {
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
                CodexDetailChipRow(CodexDetailChips(CodexSortMode.NEWEST_SAVED, CodexPostSortOptions, {}, filter) { opened = true })
            }
        }
        compose.onNodeWithText("Swipe").performClick()
        compose.runOnIdle { assertEquals(true, opened) }
    }
}
