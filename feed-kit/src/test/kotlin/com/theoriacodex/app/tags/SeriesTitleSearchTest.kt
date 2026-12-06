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
        val actions = seriesTitleActions(series) { found += it }
        assertEquals(listOf("Find chainsaw man in Series"), actions.map(TagChipAction::label))
        actions.single().run()
        assertEquals(listOf("chainsaw man"), found)
    }

    @Test fun `other facets, the original placeholder and a missing finder offer nothing`() {
        val find: (String) -> Unit = {}
        assertTrue(seriesTitleActions(SearchTerm("chainsaw_man"), find).isEmpty())
        assertTrue(seriesTitleActions(SearchTerm("chainsaw_man", SearchFacet.ARTIST, "artist"), find).isEmpty())
        assertTrue(seriesTitleActions(SearchTerm("chainsaw_man", SearchFacet.CHARACTER, "character"), find).isEmpty())
        assertTrue(seriesTitleActions(SearchTerm("Original", SearchFacet.SERIES, "series"), find).isEmpty())
        assertTrue(seriesTitleActions(series, null).isEmpty())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SeriesTitleSearchMenuTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `long-pressing a series tag offers Find in Series, which hands its title to the finder`() {
        val found = mutableListOf<String>()
        val post = testPost().copy(taxonomy = listOf(PostTaxonomyTerm("chainsaw man", SearchFacet.SERIES, "series")))
        compose.setContent {
            MaterialTheme {
                PostTagContextProvider(null) {
                    CompositionLocalProvider(LocalSeriesTitleSearch provides { found += it }) {
                        PostTagActionSection(
                            post = post,
                            draftQuery = emptySearchQuery(),
                            onAddIncludeTerm = { true },
                            onAddExcludeTerm = { true },
                            onRemoveIncludeTerm = {},
                            onRemoveExcludeTerm = {},
                        )
                    }
                }
            }
        }
        compose.waitUntilSettled(conditionDescription = "series chip shows", timeoutMillis = 10_000) {
            runCatching { compose.onNode(hasText("chainsaw man")).assertExists() }.isSuccess
        }
        compose.onNode(hasText("chainsaw man")).performTouchInput { longClick() }
        compose.onNodeWithText("Find chainsaw man in Series").performClick()
        assertEquals(listOf("chainsaw man"), found)
    }
}
