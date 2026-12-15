package com.theoriacodex.app.recents

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.viewer.LocalViewerReturnTransition
import com.theoriacodex.app.viewer.ViewerReturnTestFeed
import com.theoriacodex.app.viewer.ViewerReturnTransition
import com.theoriacodex.data.repository.RecentActivityEntry
import com.theoriacodex.data.repository.RecentPostEntry
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.RecentSearchKind
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w400dp-h800dp-mdpi")
class RecentsViewerReturnTest {
    @get:Rule val compose = createComposeRule()

    private val now = System.currentTimeMillis()
    private val first = entry("first", 0)
    private val neighbor = entry("neighbor", 1)
    private val otherRow = entry("other-row", 3)

    private fun entry(id: String, age: Long) = RecentPostEntry(
        post = Post(
            id = PostId(SourceKey.GELBOORU, id), preview = ImageRef(null, null, null), full = null, pageUrl = null,
            width = 800, height = 1000, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
        ),
        viewedAtEpochMs = now - age, origin = ViewerStreamSource.RECENTS, originQueryHash = null, section = RecentPostSection.WATCHED,
    )

    private val feed = ViewerReturnTestFeed()

    private fun search(hash: String, age: Long) = RecentSearchEntry(
        query = Query(QueryMode.Unified, listOf("night"), emptyList(), SortMode.NEWEST, null, null),
        queryHash = hash, searchedAtEpochMs = now - age, kind = RecentSearchKind.SOURCE, sources = listOf(SourceKey.GELBOORU),
    )

    private fun showAllView(older: List<RecentPostEntry> = emptyList()): ViewerReturnTransition {
        val transition = ViewerReturnTransition()
        compose.setContent {
            CompositionLocalProvider(LocalViewerReturnTransition provides transition) {
                feed.Content {
                    RecentsScreen(
                        watchedPosts = listOf(first, neighbor, otherRow) + older, codexPosts = emptyList(), searches = listOf(search("split", 2)),
                        activity = listOf(
                            RecentActivityEntry.Watched(first), RecentActivityEntry.Watched(neighbor),
                            RecentActivityEntry.Search(search("split", 2)), RecentActivityEntry.Watched(otherRow),
                        ) + older.flatMap {
                            listOf(RecentActivityEntry.Search(search(it.post.id.sourcePostId, 3)), RecentActivityEntry.Watched(it))
                        },
                        onGoToSearch = {},
                        onOpenWatchedPost = { _, _ -> }, onOpenCodexPost = { _, _ -> }, onOpenSearch = {}, onClear = {},
                    )
                }
            }
        }
        compose.onNodeWithTag(searchCardTestTag(first.post.id)).performClick()
        return transition
    }

    private fun assertLandsOnCard(transition: ViewerReturnTransition, post: PostId) {
        feed.closeViewerOnto(compose, transition, post)
        compose.runOnIdle { assertNotNull("$post should land on its card, not use the fallback", transition.targetBounds) }
    }

    @Test fun `closing the opened post lands on its own card`() = assertLandsOnCard(showAllView(), first.post.id)

    @Test fun `swiping to a neighbor in the row lands on that card`() = assertLandsOnCard(showAllView(), neighbor.post.id)

    @Test fun `swiping to a post in another row lands on that card`() = assertLandsOnCard(showAllView(), otherRow.post.id)

    @Test fun `Back from a post Recents does not hold scrolls to the row of the post it followed (ADR 0131)`() {
        val older = (0 until 12).map { entry("older-$it", 4L + it) }
        val transition = showAllView(older)
        val followed = searchCardTestTag(older.last().post.id)
        compose.onNodeWithTag(followed).assertDoesNotExist()
        feed.closeViewerOnto(compose, transition, entry("queued", 0).post.id, fallback = older.last().post.id)
        compose.onNodeWithTag(followed).assertIsDisplayed()
        compose.runOnIdle { assertNull(transition.targetBounds) }
    }
}
