package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import com.theoriacodex.app.media.MediaDurationProvenance
import com.theoriacodex.app.media.MediaDurationState
import com.theoriacodex.app.media.mediaDurationKey
import com.theoriacodex.app.media.mediaDurationStates
import com.theoriacodex.app.testing.SteppedDispatcher
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.components.FeedDurations
import com.theoriacodex.app.ui.components.LocalFeedComputationContext
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CodexHeaderRefillCountTest {
    @get:Rule val compose = createComposeRule()

    private val background = SteppedDispatcher()
    private val videos = List(4) { testPost(SourceKey.RULE34VIDEO, "v$it", isVideo = true) }
    private val states = mediaDurationStates(videos, videos.mapIndexed { index, video ->
        val ms = if (index < 3) 1_000L else 600_000L
        mediaDurationKey(video) to MediaDurationState.Known(ms, MediaDurationProvenance.CONTAINER_PROBE)
    }.toMap())
    private var posts by mutableStateOf(videos.take(2) + videos.last(), referentialEqualityPolicy())

    @Test fun `a Codex does not count while the length filter refills for a new list`() =
        assertRefill(null, settled = "2 of 3 posts", refilling = "4 posts", refilled = "3 of 4 posts")

    @Test fun `Library search does not count while the length filter refills for a new list`() =
        assertRefill(Header.LIBRARY, settled = "2 of 3 posts", refilling = "4 posts", refilled = "3 of 4 posts")

    @Test fun `a live Codex does not count while the length filter refills for a new list`() =
        assertRefill(Header.LIVE, settled = "2 posts", refilling = "4 posts", refilled = "3 posts")

    @Test fun `a Codex with no match still counts zero after its list is replaced by an equal copy`() {
        posts = listOf(videos.last())
        show(null)
        assertHeader("0 of 1 posts")

        posts = posts.toList()
        settle()

        assertHeader("0 of 1 posts")
    }

    private enum class Header { LIBRARY, LIVE }

    private fun show(header: Header?) {
        compose.mainClock.autoAdvance = false
        val owner = LiveCodexRefreshTest.FakeOwner()
        compose.setContent {
            CompositionLocalProvider(LocalFeedComputationContext provides background) {
                MaterialTheme { Screen(header, owner) }
            }
        }
        settle()
    }

    private fun assertRefill(header: Header?, settled: String, refilling: String, refilled: String) {
        show(header)
        assertHeader(settled)

        posts = videos.reversed()
        frame()
        assertHeader(refilling)

        settle()
        assertHeader(refilled)
    }

    @Composable
    private fun Screen(header: Header?, owner: LiveCodexRefreshTest.FakeOwner) {
        CodexDetailScreen(
            codexId = "collection", codexName = "Collection", posts = posts, sortMode = CodexSortMode.NEWEST_SAVED,
            availableSources = emptySet(), durations = FeedDurations(states, resolveInBackground = true),
            fabRestoreState = FeedFabRestoreState(durationMaxBucket = 2),
            onOpenViewer = { _, _, _ -> }, onAddPostsToAnotherCodex = {}, onRemovePosts = {}, onSavePostToDevice = {},
            onBack = {},
            customHeader = when (header) {
                null -> null
                Header.LIBRARY -> { feed, _ -> LibrarySearchHeader(feed, posts.size, ready = true, notSearched = 0) {} }
                Header.LIVE -> { feed, grid ->
                    LiveCodexHeader(
                        "Followed", "collection", owner, emptyMap(), feed, posts, grid, {}, branches = "Authors",
                        manageLabel = "Authors", onManage = {}, onMoreLike = {},
                    )
                }
            },
        )
    }

    private fun assertHeader(text: String) =
        assertEquals(text, 1, compose.onAllNodesWithText(text).fetchSemanticsNodes().size)

    private fun frame() {
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
    }

    private fun settle() = repeat(3) {
        frame()
        background.drain()
        frame()
    }
}
