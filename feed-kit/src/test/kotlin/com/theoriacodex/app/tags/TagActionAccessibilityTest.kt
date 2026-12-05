package com.theoriacodex.app.tags

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.search.state.emptySearchQuery
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.data.repository.FavoriteTagEntry
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class TagActionAccessibilityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `a tag chip states its role, its state, what a tap does, and a direct action, at touch size`() {
        val removed = mutableListOf<SearchTerm>()
        val tag = SearchTerm("portrait")
        var draft by mutableStateOf(emptySearchQuery().withIncludeTermsAsRequired(listOf(tag)))
        compose.setContent {
            MaterialTheme { Box(Modifier.width(320.dp)) {
                PostTagActionSection(testPost().copy(canonicalTags = listOf("portrait", "second", "third"), taxonomy = emptyList()),
                    draftQuery = draft,
                    onAddIncludeTerm = { true }, onAddExcludeTerm = { true },
                    onRemoveIncludeTerm = {
                        removed += it
                        draft = draft.withIncludeTermsAsRequired(draft.includeTerms - it)
                    },
                    onRemoveExcludeTerm = {})
            } }
        }
        val chip = compose.tagChip("portrait")
        chip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        chip.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Required"))
        assertEquals(
            "Exclude portrait from Search",
            chip.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )
        chip.assertTouchHeightIsEqualTo(48.dp)
        chip.performCustomAction("Remove portrait from Search")
        chip.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Not in search"))
        assertEquals(listOf(tag), removed)
    }

    @Test fun `favorite actions name the tag and expose an accessibility click`() {
        val removed = mutableListOf<String>()
        compose.setContent { MaterialTheme { Box(Modifier.width(320.dp)) {
            FavoriteTagActionGrid(SourceKey.PIXIV, listOf("portrait", "second", "third").map { FavoriteTagEntry(SourceKey.PIXIV, it) },
                onAddTag = {}, onRemoveTag = { removed += it.tags })
        } } }
        compose.onNodeWithContentDescription("Remove portrait from saved tags")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick) { it() }
        assertEquals(listOf("portrait"), removed)
    }
}
