package com.theoriacodex.app.tags

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.theoriacodex.app.search.state.emptySearchQuery
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.tags.seriesTitleTerms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class SeriesTitleActionsTest {
    private val series = SearchTerm("chainsaw_man", SearchFacet.SERIES, "series")

    @Test fun `a series term offers one action naming its title and finding it`() {
        val found = mutableListOf<String>()
        val actions = seriesTitleActions(series, setOf(series)) { found += it }
        assertEquals(listOf("Find chainsaw man in Series"), actions.map(TagChipAction::label))
        actions.single().run()
        assertEquals(listOf("chainsaw man"), found)
    }

    @Test fun `a term outside the post's series terms or a missing finder offers nothing`() {
        assertTrue(seriesTitleActions(SearchTerm("chainsaw_man"), setOf(series)) {}.isEmpty())
        assertTrue(seriesTitleActions(series, setOf(series), null).isEmpty())
    }

    @Test fun `series facets and flagged tags name a series, the original placeholder never does (ADR 0326)`() {
        val post = testPost().copy(
            taxonomy = listOf(
                PostTaxonomyTerm("chainsaw_man", SearchFacet.SERIES, "series"),
                PostTaxonomyTerm("blue_archive", namesSeries = true),
                PostTaxonomyTerm("1girl"),
                PostTaxonomyTerm("chainsaw_man", SearchFacet.CHARACTER, "character"),
                PostTaxonomyTerm("Original", SearchFacet.SERIES, "series"),
                PostTaxonomyTerm("original", namesSeries = true),
            ),
        )
        assertEquals(setOf(series, SearchTerm("blue_archive")), post.seriesTitleTerms())
    }

    @Test fun `the series flag never reaches search, trails or taste (ADR 0326)`() {
        assertEquals(PostTaxonomyTerm("blue_archive").toSearchTerm(), PostTaxonomyTerm("blue_archive", namesSeries = true).toSearchTerm())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SeriesTitleSearchMenuTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `long-pressing a series tag offers Find in Series, which hands its title to the finder`() {
        val found = mutableListOf<String>()
        showTags(PostTaxonomyTerm("chainsaw man", SearchFacet.SERIES, "series"), find = { found += it })
        compose.onNode(hasText("chainsaw man")).performTouchInput { longClick() }
        compose.onNodeWithText("Find chainsaw man in Series").performClick()
        assertEquals(listOf("chainsaw man"), found)
    }

    @Test fun `long-pressing an ordinary tag that names a series offers Find in Series and keeps Save (ADR 0326)`() {
        val found = mutableListOf<String>()
        val saved = mutableListOf<String>()
        showTags(PostTaxonomyTerm("chainsaw man", namesSeries = true), find = { found += it }, save = { saved += it })
        compose.onNode(hasText("chainsaw man")).performTouchInput { longClick() }
        compose.onNodeWithText("Save chainsaw man").performClick()
        compose.onNode(hasText("chainsaw man")).performTouchInput { longClick() }
        compose.onNodeWithText("Find chainsaw man in Series").performClick()
        assertEquals(listOf("chainsaw man"), saved)
        assertEquals(listOf("chainsaw man"), found)
    }

    private fun showTags(term: PostTaxonomyTerm, find: (String) -> Unit, save: (String) -> Unit = {}) {
        val post = testPost().copy(taxonomy = listOf(term))
        compose.setContent {
            MaterialTheme {
                PostTagContextProvider(null) {
                    CompositionLocalProvider(LocalSeriesTitleSearch provides find) {
                        PostTagActionSection(
                            post = post,
                            draftQuery = emptySearchQuery(),
                            onAddIncludeTerm = { true },
                            onAddExcludeTerm = { true },
                            onRemoveIncludeTerm = {},
                            onRemoveExcludeTerm = {},
                            onFavoriteTagLongPress = { _, tag -> save(tag) },
                        )
                    }
                }
            }
        }
        compose.waitUntilSettled(conditionDescription = "tag chip shows", timeoutMillis = 10_000) {
            runCatching { compose.onNode(hasText("chainsaw man")).assertExists() }.isSuccess
        }
    }
}
