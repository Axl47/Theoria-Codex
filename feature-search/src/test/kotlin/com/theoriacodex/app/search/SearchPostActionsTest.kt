package com.theoriacodex.app.search

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.related.testRelatedShelf
import com.theoriacodex.app.search.state.SearchContentUiState
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.app.testing.ScreenPostActions
import com.theoriacodex.app.testing.assertHeartAndMenuAgree
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.FeedCards
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SearchPostActionsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `a result's heart and its hold menu like and save through Search's one context and agree (ADR 0341)`() {
        val post = testPost(SourceKey.PIXIV, "result").copy(
            preview = ImageRef(null, "/nonexistent/result.jpg", "image/jpeg"), full = null, media = emptyList(), width = 100, height = 100,
        )
        val screen = ScreenPostActions()
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(400.dp, 700.dp)) {
                    screen.Provide {
                        SearchScreen(
                            SearchUiState(content = SearchContentUiState(cards = FeedCards(listOf(post)), hasExecutedSearch = true)),
                            testRelatedShelf(), {}, resolvePostById = { null }, recoverPostMedia = { _, _ -> null },
                        )
                    }
                }
            }
        }

        compose.assertHeartAndMenuAgree(post.id, screen)
        compose.onNodeWithTag(searchCardTestTag(post.id)).performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNodeWithText("Save to Codex").performClick()
        compose.runOnIdle { assertEquals(listOf(post.id) to emptyList<PostId>(), screen.screenSaves to screen.appSaves) }
    }
}
