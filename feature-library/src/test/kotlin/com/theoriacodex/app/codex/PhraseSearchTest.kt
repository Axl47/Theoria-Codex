package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.theoriacodex.app.media.AnimatedDurationRange
import com.theoriacodex.app.media.MediaDurationProvenance
import com.theoriacodex.app.media.MediaDurationState
import com.theoriacodex.app.media.mediaDurationKey
import com.theoriacodex.app.media.mediaDurationStates
import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.ui.components.FeedDurations
import com.theoriacodex.app.ui.components.rememberFeedView
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.domain.vision.PhraseRank
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    private var draft by mutableStateOf("")
    private val filter get() = CodexTagFilter(index, emptyList(), {}, sheet = null, onSheetChange = {}, draft = draft, onDraftChange = { draft = it })
    private val applied = mutableListOf<String>()

    private fun search(ready: Boolean = true, phrase: String? = null, result: PhraseRank? = null, revision: Int = 0) =
        PhraseSearch(ready, phrase, result, applied::add, onClear = { applied += "cleared" }, revision = revision)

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

    private fun ranked(shown: Int, vararg scores: Pair<Post, Float>) =
        PhraseRank.Ranked(scores.associate { (post, score) -> post.id to score }, shown, notSearched = 0)

    private fun List<Post>.ids() = map { it.id.sourcePostId }

    @Test fun `a new phrase never shows the previous phrase's cards while it ranks (ADR 0261)`() {
        var current by mutableStateOf(search(phrase = "a", result = ranked(10, posts[0] to 3f, posts[2] to 2f), revision = 1))
        val frames = mutableListOf<Pair<List<String>?, List<String>>>()
        compose.setContent {
            val feedPosts = rememberRankedPosts(posts, current, "phrase-test")
            val feed = rememberCodexDetailFeed(
                "codex", feedPosts.orEmpty(), CodexCollectionFilters(), FeedDurations.NONE, null, CodexSortMode.NEWEST_SAVED, maxVisible = current.shown,
            )
            SideEffect { frames += feedPosts?.ids() to feed.visiblePosts.ids() }
        }
        compose.waitUntilSettled { frames.lastOrNull()?.second == listOf("1", "3") }

        frames.clear()
        current = search(phrase = "b", result = null, revision = 2)
        compose.waitForIdle()
        assertEquals(listOf<Pair<List<String>?, List<String>>>(null to emptyList()), frames.distinct())

        frames.clear()
        current = search(phrase = "b", result = ranked(10, posts[3] to 2f, posts[1] to 1f), revision = 2)
        compose.waitUntilSettled { frames.lastOrNull()?.second == listOf("4", "2") }
        assertEquals(listOf(null to emptyList<String>(), listOf("4", "2") to listOf("4", "2")), frames.distinct())

        frames.clear()
        current = search(phrase = "c", result = ranked(10, posts[1] to 5f, posts[4] to 4f), revision = 3)
        compose.waitUntilSettled { frames.lastOrNull()?.second == listOf("2", "5") }
        assertTrue(frames.none { it.second == listOf("4", "2") })
    }

    @Test fun `returning from the Viewer shows the ranked grid on the first frame (ADR 0261, 0106)`() {
        val current = search(phrase = "a", result = ranked(10, posts[2] to 3f, posts[0] to 2f), revision = 1)
        var present by mutableStateOf(true)
        val frames = mutableListOf<List<String>?>()
        compose.setContent { if (present) rememberRankedPosts(posts, current, "phrase-test").also { SideEffect { frames += it?.ids() } } }
        compose.waitUntilSettled { frames.lastOrNull() == listOf("3", "1") }
        present = false
        compose.waitForIdle()
        frames.clear()
        present = true
        compose.waitForIdle()
        assertEquals(listOf("3", "1"), frames.first())
    }

    @Test fun `a restored phrase never shows no matches before the Library loads, and a removed post leaves the order at once (ADR 0261)`() {
        val current = search(phrase = "a", result = ranked(10, posts[2] to 3f, posts[0] to 2f), revision = 1)
        var library by mutableStateOf<List<Post>?>(null)
        val frames = mutableListOf<List<String>?>()
        compose.setContent { rememberRankedPosts(library, current, "phrase-test").also { SideEffect { frames += it?.ids() } } }
        compose.waitForIdle()
        library = posts
        compose.waitUntilSettled { frames.lastOrNull() == listOf("3", "1") }
        assertTrue(frames.none { it?.isEmpty() == true })
        frames.clear()
        library = posts - posts[2]
        compose.waitForIdle()
        assertEquals(listOf(listOf("1")), frames.distinct())
    }

    @Test fun `a post saved again under the same phrase shows its new data in its ranked place (ADR 0261)`() {
        val current = search(phrase = "a", result = ranked(10, posts[2] to 3f, posts[0] to 2f), revision = 1)
        var library by mutableStateOf(posts)
        var shown: List<Post>? = null
        compose.setContent { rememberRankedPosts(library, current, "phrase-test").also { SideEffect { shown = it } } }
        compose.waitUntilSettled { shown?.ids() == listOf("3", "1") }

        val refreshed = posts[2].copy(title = "saved again")
        library = posts.map { if (it.id == refreshed.id) refreshed else it }
        compose.waitForIdle()

        assertEquals(listOf(refreshed, posts[0]), shown)
    }

    @Test fun `the cap applies to every filtered match in ranked order, ties keeping Library order (ADR 0261)`() {
        val result = ranked(2, posts[0] to 3f, posts[2] to 1f, posts[3] to 1f, posts[4] to 2f)
        val boats = index.tags.first { it.tag == "boats" }.key
        var shown = emptyList<String>()
        compose.setContent {
            val feedPosts = rememberRankedPosts(posts, search(phrase = "boats", result = result, revision = 1), "phrase-test")
            val feed = rememberCodexDetailFeed(
                "codex", feedPosts.orEmpty(), CodexCollectionFilters(), FeedDurations.NONE, null, CodexSortMode.NEWEST_SAVED, index, listOf(boats), maxVisible = result.shown,
            )
            SideEffect { shown = feed.visiblePosts.ids() }
        }
        compose.waitUntilSettled { shown == listOf("5", "3") }
    }

    @Test fun `the header shows the Library total, never 0 of N, until the ranking is ready (ADR 0261)`() {
        var ready by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                val feed = rememberFeedView("header", emptyList(), SearchVisibilityFilters(), FeedDurations.NONE, RelatedPostsUiState.Idle)
                LibrarySearchHeader(feed, 12, ready, notSearched = 3) {}
            }
        }
        compose.onNodeWithText("12 posts").assertExists()
        compose.onNodeWithText("0 of 12 posts", substring = true).assertDoesNotExist()

        ready = true
        compose.onNodeWithText("0 of 12 posts · 3 not searched yet").assertExists()
    }

    @Test fun `the animated-duration reveal follows the ranked order (ADR 0261)`() {
        val pending = testPost(SourceKey.RULE34VIDEO, "p", isVideo = true)
        val first = testPost(SourceKey.RULE34VIDEO, "d1", isVideo = true)
        val second = testPost(SourceKey.RULE34VIDEO, "d2", isVideo = true)
        val library = listOf(pending, first, second)
        val lengths = mediaDurationStates(library, listOf(first, second).associate {
            mediaDurationKey(it) to MediaDurationState.Known(4_000, MediaDurationProvenance.CONTAINER_PROBE)
        })
        val result = ranked(10, second to 2f, first to 1f)
        var shown = emptyList<String>()
        compose.setContent {
            val feedPosts = rememberRankedPosts(library, search(phrase = "clip", result = result, revision = 1), "phrase-test")
            val feed = rememberCodexDetailFeed(
                "codex", feedPosts.orEmpty(), CodexCollectionFilters(animatedDurationRange = AnimatedDurationRange(maxBucket = 2)),
                FeedDurations(lengths, resolveInBackground = true), null, CodexSortMode.NEWEST_SAVED, maxVisible = result.shown,
            )
            SideEffect { shown = feed.visiblePosts.ids() }
        }
        compose.waitUntilSettled { shown == listOf("d2", "d1") }
    }
}
