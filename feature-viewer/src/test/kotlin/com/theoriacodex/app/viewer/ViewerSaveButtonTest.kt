package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import com.theoriacodex.app.codex.LocalQuickSave
import com.theoriacodex.app.codex.QuickSave
import com.theoriacodex.app.codex.QuickSaveRecord
import com.theoriacodex.app.codex.SaveSuggestion
import com.theoriacodex.app.codex.SaveSuggestions
import com.theoriacodex.app.search.state.emptySearchQuery
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerSaveButtonTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `holding Save and releasing on a fanned Codex saves there`() {
        val fan = ViewerSaveFanState()
        val quickSave = RecordsSaves()
        val context = ViewerSaveContext()
        context.rankings.live.put(POST.id, SaveSuggestions(listOf("cats" to "Cats", "dogs" to "Dogs").map { (id, name) -> SaveSuggestion(id, name, emptyList()) }))
        compose.setContent {
            CompositionLocalProvider(LocalQuickSave provides quickSave) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.align(Alignment.BottomCenter)) {
                        ViewerSaveButton(POST, context, fan, onInteraction = {}, onOpenPicker = {})
                    }
                    ViewerSaveFanOverlay(fan)
                }
            }
        }
        compose.waitUntilSettled { compose.onAllNodesWithContentDescription("Save to Cats").fetchSemanticsNodes().isNotEmpty() }
        val button = compose.onNodeWithTag("viewer-dock-save").getBoundsInRoot()
        compose.onNodeWithTag("viewer-dock-save").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            move()
        }
        val dogs = compose.onNodeWithTag("Collect target codex:dogs").getBoundsInRoot()
        compose.onNodeWithTag("viewer-dock-save").performTouchInput {
            val toDogs = with(density) { Offset((dogs.left + dogs.right - button.left * 2).toPx() / 2, (dogs.top + dogs.bottom - button.top * 2).toPx() / 2) }
            moveTo(toDogs)
        }
        compose.onNodeWithTag("viewer-dock-save").performTouchInput { up() }
        compose.waitUntilSettled { quickSave.saved == "dogs" }
    }

    @Test fun `a search replaced mid-hold closes the fan without saving to the old search's Codex (ADR 0175)`() {
        val fan = ViewerSaveFanState()
        val quickSave = RecordsSaves()
        var context by mutableStateOf(ViewerSaveContext())
        context.rankings.live.put(POST.id, SaveSuggestions(listOf("cats" to "Cats", "dogs" to "Dogs").map { (id, name) -> SaveSuggestion(id, name, emptyList()) }))
        compose.setContent {
            CompositionLocalProvider(LocalQuickSave provides quickSave) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.align(Alignment.BottomCenter)) {
                        ViewerSaveButton(POST, context, fan, onInteraction = {}, onOpenPicker = {})
                    }
                    ViewerSaveFanOverlay(fan)
                }
            }
        }
        compose.waitUntilSettled { compose.onAllNodesWithContentDescription("Save to Cats").fetchSemanticsNodes().isNotEmpty() }
        val button = compose.onNodeWithTag("viewer-dock-save").getBoundsInRoot()
        compose.onNodeWithTag("viewer-dock-save").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            move()
        }
        val dogs = compose.onNodeWithTag("Collect target codex:dogs").getBoundsInRoot()
        compose.onNodeWithTag("viewer-dock-save").performTouchInput {
            moveTo(Offset((dogs.left + dogs.right - button.left * 2).toPx() / 2, (dogs.top + dogs.bottom - button.top * 2).toPx() / 2))
        }

        compose.runOnIdle { context = ViewerSaveContext(emptySearchQuery()) }
        compose.waitForIdle()
        compose.onNodeWithTag("viewer-dock-save").performTouchInput { up() }
        compose.waitForIdle()

        assertNull(fan.pointer)
        assertNull(quickSave.saved)
    }

    private class RecordsSaves : QuickSave {
        var saved: String? = null
        override val lastQuickSave: StateFlow<QuickSaveRecord?> = MutableStateFlow(null)
        override suspend fun quickSave(post: Post, codexId: String, query: Query?, fromForYou: Boolean): QuickSaveRecord? {
            saved = codexId
            return null
        }
        override suspend fun saveToNew(post: Post, name: String, profileId: String, query: Query?, fromForYou: Boolean): QuickSaveRecord? = null
        override suspend fun undoQuickSave(record: QuickSaveRecord) = Unit
        override fun suggestions(post: Post, query: Query?, limit: Int): Flow<SaveSuggestions> = emptyFlow()
    }

    private companion object {
        val IMAGE = ImageRef(url = "https://example.test/a.jpg", localPath = null, mime = "image/jpeg")
        val POST = Post(
            id = PostId(SourceKey.IWARA, "a"), preview = IMAGE, full = IMAGE, pageUrl = null,
            width = 1000, height = 1000, canonicalTags = emptyList(), rawTags = emptyList(),
            authorName = null, createdAtEpochMs = null,
        )
    }
}
