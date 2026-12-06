package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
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
class CodexViewerFiltersTest {
    @get:Rule val compose = createComposeRule()

    private val animated = post("animated", listOf("animated"))
    private val still = post("still", emptyList())

    @Test
    fun `a Codex opens the Viewer with the Animated only it shows and nothing else, so Similar in Library follows it (ADR 0245)`() {
        assertEquals(SearchVisibilityFilters(animatedOnly = true), opened(FeedFabRestoreState(animatedOnly = true), library = false))
    }

    @Test
    fun `Library search opens the Viewer with its Animated only too (ADR 0245)`() {
        assertEquals(SearchVisibilityFilters(animatedOnly = true), opened(FeedFabRestoreState(animatedOnly = true), library = true))
    }

    @Test
    fun `a Codex without filters opens the Viewer with default filters (ADR 0245)`() {
        assertEquals(SearchVisibilityFilters(), opened(FeedFabRestoreState(), library = false))
    }

    private fun opened(restore: FeedFabRestoreState, library: Boolean): SearchVisibilityFilters? {
        var launched: SearchVisibilityFilters? = null
        compose.setContent {
            MaterialTheme {
                CodexDetailScreen(
                    codexId = if (library) "library:profile-main" else "collection",
                    codexName = if (library) "Library" else "Collection",
                    posts = listOf(still, animated),
                    sortMode = CodexSortMode.NEWEST_SAVED,
                    availableSources = setOf(SourceKey.PIXIV),
                    fabRestoreState = restore,
                    customHeader = if (library) { _, _ -> Box {} } else null,
                    onOpenViewer = { _, _, filters -> launched = filters },
                    onAddPostsToAnotherCodex = {}, onRemovePosts = {}, onSavePostToDevice = {},
                    onBack = {},
                )
            }
        }
        compose.onNodeWithTag(searchCardTestTag(animated.id)).performClick()
        compose.waitForIdle()
        return launched
    }

    private fun post(id: String, tags: List<String>) = Post(
        id = PostId(SourceKey.PIXIV, id), preview = ImageRef(null, null, "image/jpeg"), full = null,
        pageUrl = null, width = 200, height = 200, canonicalTags = tags, rawTags = tags,
        authorName = null, createdAtEpochMs = null,
    )
}
