package com.theoriacodex.app.creator

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.theoriacodex.app.creator.state.CreatorUiState
import com.theoriacodex.app.related.testRelatedShelf
import com.theoriacodex.app.ui.components.SeenPosts
import com.theoriacodex.app.ui.components.SeenPostsReport
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.ui.components.FeedMarks
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.FeedCards
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.util.concurrent.CopyOnWriteArraySet
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.theoriacodex.domain.model.foldedByFile
import androidx.compose.ui.test.onNodeWithText

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CreatorProfileSeenPostsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `a followed creator's profile reports only the new posts it showed (ADR 0019)`() {
        val posts = (0 until 30).map { testPost(sourcePostId = "upload-$it") }
        val newest = posts.first().id
        val oldest = posts.last().id
        val seen = CopyOnWriteArraySet<PostId>()
        compose.setContent {
            MaterialTheme {
                CreatorProfileScreen(
                    state = CreatorUiState(
                        creator = CreatorProfile(SourceKey.PIXIV, "Artist", profileId = "artist"),
                        queryHash = "creator:PIXIV:artist",
                        cards = FeedCards(posts),
                    ),
                    newPostIds = setOf(newest, oldest),
                    onNewPostsSeen = SeenPostsReport(SeenPosts()) { seen += it },
                    related = testRelatedShelf(),
                    marks = FeedMarks.NONE,
                    onAction = {},
                    onOpenUrl = {},
                )
            }
        }
        compose.waitUntilSettled(5_000) { newest in seen }
        compose.runOnIdle { assertFalse(oldest in seen) }
    }

    @Test
    fun `Animated only and a length filter show the animated copy folded into a still card (ADR 0248)`() {
        val still = testPost(sourcePostId = "still").copy(contentHash = FILE)
        val moving = testPost(sourcePostId = "moving").copy(contentHash = FILE, isVideo = true, durationMs = 8_000)
        val restore = mutableStateOf(FeedFabRestoreState(animatedOnly = true))
        val seen = CopyOnWriteArraySet<PostId>()
        val feed = CreatorUiState(
            creator = CreatorProfile(SourceKey.PIXIV, "Artist", profileId = "artist"),
            queryHash = "creator:PIXIV:artist",
            cards = listOf(still, moving).foldedByFile(),
        )
        compose.setContent {
            MaterialTheme {
                CreatorProfileScreen(
                    state = feed, newPostIds = setOf(still.id, moving.id), onNewPostsSeen = SeenPostsReport(SeenPosts()) { seen += it },
                    related = testRelatedShelf(), marks = FeedMarks.NONE, fabRestoreState = restore.value, onAction = {}, onOpenUrl = {},
                )
            }
        }
        compose.waitUntilSettled(5_000) { seen == setOf(moving.id) }
        seen.clear()
        compose.runOnIdle { restore.value = FeedFabRestoreState() }
        compose.waitUntilSettled(5_000) { still.id in seen }
        seen.clear()
        compose.runOnIdle { restore.value = FeedFabRestoreState(durationMinBucket = 1, durationMaxBucket = 2) }
        compose.waitForIdle()
        compose.onNodeWithText("No uploads match the current filters.").assertDoesNotExist()
    }

    private companion object {
        const val FILE = "0123456789abcdef0123456789abcdef"
    }
}
