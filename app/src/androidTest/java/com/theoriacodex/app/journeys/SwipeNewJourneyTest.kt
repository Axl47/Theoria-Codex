package com.theoriacodex.app.journeys

import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.markKey
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import org.junit.Test

class SwipeNewJourneyTest : AppJourneyFixture() {
    private val uploads = CopyOnWriteArrayList<Post>()

    override fun fixturePosts(media: ImageRef): Map<SourceKey, List<Post>> {
        val fixtures = super.fixturePosts(media)
        uploads.addAll(fixtures.getValue(SourceKey.PIXIV))
        return fixtures + (SourceKey.PIXIV to uploads)
    }

    @Test
    fun swipingTheNewPostsOfASavedSearchMarksEachOneSeen() {
        val query = Query(QueryMode.Source(SourceKey.PIXIV), listOf("landscape"), emptyList(), SortMode.NEWEST, null, null)
        val saved = io { container.data.savedSearches.save("Landscapes", RecentSearchEntry(query, "landscapes", 1)) }
        launch()
        waitFor("the launch new-posts check finishes", timeoutMillis = 15_000) {
            io { saved.id in container.data.uiRestoreRepository.observeSavedSearchNewPosts().first().marks }
        }
        val fresh = uploads.last().copy(id = PostId(SourceKey.PIXIV, "swipe-new"), createdAtEpochMs = 10_000L)
        val shown = uploads.take(20).map { it.id.markKey() }
        uploads.add(0, fresh)
        io {
            container.data.uiRestoreRepository.updateSavedSearchNewPosts { state ->
                state.copy(marks = mapOf(saved.id to NewPostMarks(shown, listOf(fresh.id.markKey()) + shown, System.currentTimeMillis())))
            }
        }
        library(LibrarySection.Saved)
        waitFor("the Searches shelf shows 1 new") { compose.onAllNodesWithText("1 new").fetchSemanticsNodes().isNotEmpty() }
        waitFor("the swipe button is displayed") { compose.onNodeWithContentDescription("Swipe new posts in Searches").isDisplayed() }
        activate(compose.onNodeWithContentDescription("Swipe new posts in Searches"))
        val deck = compose.onNodeWithTag("triage-deck")
        waitFor("the deck is displayed") { deck.isDisplayed() }

        deck.performTouchInput { swipeLeft() }
        waitFor("the swiped post is no longer new") {
            io { container.data.uiRestoreRepository.observeSavedSearchNewPosts().first().marks.getValue(saved.id).newPostIds.isEmpty() }
        }
    }
}
