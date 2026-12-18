package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CodexTagFilterStateTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `a restored Picture Tag selection matches once predictions arrive and stops when they go (ADR 0244)`() {
        val umbrella = testPost(sourcePostId = "1", canonicalTags = listOf("傘"))
        val posts = listOf(umbrella, testPost(sourcePostId = "2", canonicalTags = listOf("sea")))
        val predicted = MutableStateFlow(PredictedTagIndex.Empty)
        val restoration = StateRestorationTester(compose)
        var filter: CodexTagFilter? = null
        var loaded by mutableStateOf<List<Post>?>(null)
        restoration.setContent { filter = rememberCodexTagFilter("library:main", loaded, predicted, sheetRequested = false) {} }
        compose.runOnIdle { checkNotNull(filter).onSelectedChange(listOf("umbrella")) }
        compose.runOnIdle { assertEquals(false, filter?.ready) }
        loaded = posts
        restoration.emulateSavedInstanceStateRestore()
        fun shown(): List<Post>? = filter?.let { current -> current.index?.filter(posts, current.selected) }

        compose.waitUntilSettled(TIMEOUT_MS) { shown() != null }
        compose.runOnIdle {
            assertEquals(listOf("umbrella"), filter?.selected)
            assertEquals(emptyList<Post>(), shown())
        }
        predicted.value = PredictedTagIndex(mapOf(umbrella.id to listOf(PredictedTag("umbrella", 0.9f, PredictedTag.Kind.GENERAL))))
        compose.waitUntilSettled(TIMEOUT_MS) { shown() == listOf(umbrella) }
        predicted.value = PredictedTagIndex.Empty
        compose.waitUntilSettled(TIMEOUT_MS) { shown() == emptyList<Post>() }
    }

    @Test fun `a reload drops the old index until the new posts are keyed`() {
        var loaded by mutableStateOf<List<Post>?>(listOf(testPost(sourcePostId = "1", canonicalTags = listOf("fog"))))
        var filter: CodexTagFilter? = null
        compose.setContent { filter = rememberCodexTagFilter("codex", loaded, MutableStateFlow(PredictedTagIndex.Empty), sheetRequested = false) {} }
        compose.waitUntilSettled(TIMEOUT_MS) { filter?.index != null }
        loaded = null
        compose.waitUntilSettled(TIMEOUT_MS) { filter?.index == null }
        loaded = listOf(testPost(sourcePostId = "2", canonicalTags = listOf("sea")))
        compose.waitUntilSettled(TIMEOUT_MS) { filter?.index?.tags?.map { it.tag }?.let { "sea" in it && "fog" !in it } == true }
    }

    @Test fun `typed filter text survives a reload of the Codex's posts (ADR 0247)`() {
        var loaded by mutableStateOf<List<Post>?>(listOf(testPost(sourcePostId = "1", canonicalTags = listOf("fog"))))
        var filter: CodexTagFilter? = null
        compose.setContent {
            MaterialTheme {
                val current = rememberCodexTagFilter("codex", loaded, MutableStateFlow(PredictedTagIndex.Empty), sheetRequested = false) {}
                filter = current
                CodexTagSheets(current, "Codex", emptySet(), null)
            }
        }
        compose.waitUntilSettled(TIMEOUT_MS) { filter?.known == true }
        compose.runOnIdle { checkNotNull(filter).openFocused() }
        compose.onNodeWithText("Filter tags").performTextInput("fo")
        loaded = null
        compose.waitUntilSettled(TIMEOUT_MS) { filter?.known == false }
        loaded = listOf(testPost(sourcePostId = "2", canonicalTags = listOf("fog", "sea")))
        compose.waitUntilSettled(TIMEOUT_MS) { filter?.known == true }

        compose.onNodeWithText("Filter tags").assertTextContains("fo")
        compose.onNodeWithText("sea").assertDoesNotExist()
    }

    @Test fun `a restored source filter is kept while the Codex loads (ADR 0244)`() {
        var restore by mutableStateOf(FeedFabRestoreState(source = SourceKey.DANBOORU.id))
        var loading by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                CodexDetailScreen(
                    codexId = "codex", codexName = "Codex", load = if (loading) CodexLoadState.Loading else CodexLoadState.Ready,
                    posts = if (loading) emptyList() else listOf(testPost(source = SourceKey.DANBOORU, sourcePostId = "1")),
                    sortMode = CodexSortMode.NEWEST_SAVED, availableSources = setOf(SourceKey.DANBOORU), onOpenViewer = { _, _, _ -> },
                    onAddPostsToAnotherCodex = {}, onRemovePosts = {}, onSavePostToDevice = {}, onBack = {},
                    customHeader = { _, _ -> Text("Codex") }, fabRestoreState = restore, onFabRestoreStateChange = { restore = it },
                )
            }
        }
        compose.runOnIdle { assertEquals(SourceKey.DANBOORU.id, restore.source) }
        loading = false
        compose.runOnIdle { assertEquals(SourceKey.DANBOORU.id, restore.source) }
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
