package com.theoriacodex.app.tags

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import com.theoriacodex.app.search.state.emptySearchQuery
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PostTagActionTypedCountsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `supplied general and missing typed counts display distinctly for the same name`() {
        val artist = SearchTerm("shared", SearchFacet.ARTIST, "artist")
        val character = SearchTerm("shared", SearchFacet.CHARACTER, "character")
        val post = testPost().copy(taxonomy = listOf(
            PostTaxonomyTerm("plain", sourceNamespace = "tag", count = 0),
            PostTaxonomyTerm("shared"),
            PostTaxonomyTerm("shared", SearchFacet.ARTIST, "artist", count = 12),
            PostTaxonomyTerm("shared", SearchFacet.CHARACTER, "character"),
        ))
        compose.setContent {
            MaterialTheme {
                PostTagContextProvider(null, fetchSearchTermCounts = { _, requested ->
                    assertEquals(listOf(character), requested)
                    mapOf(character to 34)
                }) {
                    PostTagActionSection(
                        post = post,
                        draftQuery = emptySearchQuery(),
                        tagVideoCountProvider = { _, tag -> if (tag == "shared") 7 else 999 },
                        fetchTagVideoCounts = { _, _ -> error("Known general counts must avoid lookup") },
                        onAddIncludeTerm = { true },
                        onAddExcludeTerm = { true },
                        onRemoveIncludeTerm = {},
                        onRemoveExcludeTerm = {},
                    )
                }
            }
        }
        assertCountsDisplayed("0", "7", "12", "34")
        assertEquals(mapOf(SearchTerm("plain", sourceNamespace = "tag") to 0, artist to 12), postActionSuppliedCounts(post))
    }

    private fun assertCountsDisplayed(vararg counts: String) {
        counts.forEach { count ->
            compose.waitUntilSettled(conditionDescription = "count $count loads", timeoutMillis = 10_000) {
                runCatching { compose.tagList().performScrollToNode(hasText(count)) }.isSuccess
            }
            compose.onNodeWithText(count).assertIsDisplayed()
        }
    }
}
