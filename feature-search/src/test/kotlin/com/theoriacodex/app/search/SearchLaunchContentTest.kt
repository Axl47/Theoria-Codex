package com.theoriacodex.app.search

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.related.testRelatedShelf
import com.theoriacodex.app.search.state.SearchContentUiState
import com.theoriacodex.app.search.state.SearchErrorUiState
import com.theoriacodex.app.search.state.SearchExecutionUiState
import com.theoriacodex.app.search.state.SearchRequest
import com.theoriacodex.app.search.state.SearchRequestKind
import com.theoriacodex.app.search.state.SearchRestorationUiState
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.LaunchContent
import com.theoriacodex.app.ui.LocalLaunchContent
import com.theoriacodex.app.ui.TopLevelDestination
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SearchLaunchContentTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `Search counts as drawn once restored and past its loader, whatever it then shows (ADR 0213)`() {
        val post = testPost(SourceKey.PIXIV, "drawn").copy(
            preview = ImageRef(null, "/nonexistent/preview.jpg", "image/jpeg"), full = null, media = emptyList(),
        )
        val restored = SearchUiState(restoration = SearchRestorationUiState.Restored(restoredQuery = false))
        val loading = restored.copy(execution = SearchExecutionUiState(SearchRequest(1, SearchRequestKind.REPLACE, restored.query.draft)))
        val results = SearchContentUiState(results = listOf(post), hasExecutedSearch = true)
        val cases = listOf(
            "not started" to SearchUiState() to false,
            "restoring" to SearchUiState(restoration = SearchRestorationUiState.Restoring) to false,
            "loading" to loading to false,
            "start screen" to restored to true,
            "nothing found" to restored.copy(content = SearchContentUiState(hasExecutedSearch = true)) to true,
            "failed request" to restored.copy(
                content = SearchContentUiState(error = SearchErrorUiState("Down", SearchRequestKind.INITIAL, retryable = true)),
            ) to true,
            "results" to restored.copy(content = results) to true,
            "results while refreshing" to loading.copy(content = results) to true,
            "restoration failed" to SearchUiState(restoration = SearchRestorationUiState.Failed("Broken")) to true,
        )
        var shown by mutableStateOf(SearchUiState() to LaunchContent())
        compose.setContent {
            val (state, launch) = shown
            key(launch) {
                CompositionLocalProvider(LocalLaunchContent provides launch) {
                    MaterialTheme {
                        Box(Modifier.size(400.dp, 700.dp)) {
                            SearchScreen(state, testRelatedShelf(), {}, resolvePostById = { null }, recoverPostMedia = { _, _ -> null }, onRequestSaveToCodex = {})
                        }
                    }
                }
            }
        }

        for ((case, drawn) in cases) {
            val (name, state) = case
            val launch = LaunchContent()
            compose.runOnIdle { shown = state to launch }
            compose.runOnIdle { assertEquals(name, if (drawn) setOf(TopLevelDestination.Search) else emptySet(), launch.drawn) }
        }
    }
}
