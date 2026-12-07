package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.domain.vision.PhraseRank
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w411dp-h915dp")
class PhraseSearchTest {
    @get:Rule val compose = createComposeRule()

    private val posts = listOf(
        testPost(sourcePostId = "1", canonicalTags = listOf("sea")),
        testPost(sourcePostId = "2", canonicalTags = listOf("boats")),
        testPost(sourcePostId = "3", canonicalTags = listOf("boats")),
        testPost(sourcePostId = "4", canonicalTags = listOf("boats")),
        testPost(sourcePostId = "5", canonicalTags = listOf("boats")),
    )
    private val index = CodexTagIndex(CodexSourceTags(posts))
    private val filter = CodexTagFilter(index, emptyList(), {}, sheet = null, onSheetChange = {})
    private val applied = mutableListOf<String>()

    private fun search(ready: Boolean = true, phrase: String? = null, result: PhraseRank? = null) =
        PhraseSearch(ready, phrase, result, applied::add, onClear = { applied += "cleared" })

    @Test fun `a typed phrase is offered first and Search applies it and closes the sheet`() {
        var dismissed = 0
        compose.setContent { MaterialTheme { CodexTagFilterSheet(filter, onSearchSites = null, phraseSearch = search(), onDismiss = { dismissed++ }) } }
        compose.onNodeWithText("Filter tags").performTextInput("  umbrella in the rain ")
        compose.onNodeWithContentDescription("Search by description: umbrella in the rain").assertExists()
        compose.onNodeWithText("No matching tags").assertDoesNotExist()

        compose.onNodeWithText("Filter tags").performImeAction()

        compose.runOnIdle { assertEquals(listOf("umbrella in the rain") to 1, applied to dismissed) }
    }

    @Test fun `without the model the field and list are today's (ADR 0261)`() {
        compose.setContent { MaterialTheme { CodexTagFilterSheet(filter, onSearchSites = null, onDismiss = {}) } }
        compose.onNodeWithText("Filter tags").performTextInput("umbrella")
        compose.onNodeWithText("No matching tags").assertExists()
        compose.onNodeWithContentDescription("Search by description: umbrella").assertDoesNotExist()
    }

    @Test fun `an applied phrase replaces the sort chip until it is removed`() {
        compose.setContent {
            MaterialTheme {
                CodexDetailChipRow(CodexDetailChips(CodexSortMode.NEWEST_SAVED, CodexPostSortOptions, {}, filter, null, phraseSearch = search(phrase = "red dress")))
            }
        }
        compose.onNodeWithContentDescription("Sort").assertDoesNotExist()
        compose.onNodeWithContentDescription("Remove description search: red dress").performClick()
        compose.runOnIdle { assertEquals(listOf("cleared"), applied) }
    }

    @Test fun `filters apply to every match in match order before the cap, ties keeping Library order (ADR 0261)`() {
        val scores = mapOf(posts[0].id to 3f, posts[2].id to 1f, posts[3].id to 1f, posts[4].id to 2f)
        val boats = index.tags.first { it.tag == "boats" }.key
        val shown = CodexPostFilter(CodexCollectionFilters(), index, listOf(boats), PhraseOrder(scores, shown = 2)).filter(posts, emptyMap())

        assertEquals(listOf("5", "3"), shown.map { it.id.sourcePostId })
        assertEquals(listOf("1", "5", "3", "4"), PhraseOrder(scores, 10).rank(posts).map { it.id.sourcePostId })
    }
}
