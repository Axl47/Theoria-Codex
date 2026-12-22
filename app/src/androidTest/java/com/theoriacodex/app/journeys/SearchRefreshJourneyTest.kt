package com.theoriacodex.app.journeys

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchRefreshJourneyTest : AppJourneyFixture() {
    private val uploads = CopyOnWriteArrayList<Post>()

    override fun fixturePosts(media: ImageRef): Map<SourceKey, List<Post>> {
        val fixtures = super.fixturePosts(media)
        uploads.addAll(fixtures.getValue(SourceKey.PIXIV))
        return fixtures + (SourceKey.PIXIV to uploads)
    }

    @Test
    fun aFailedPullKeepsThePostsAndTheNextOneShowsTheNewestFirst() {
        openRecentSearch("journey:pull")
        val oldest = card(uploads.first().id)
        waitFor("the search shows its first post") { oldest.isDisplayed() }

        container.registry.failingSources = setOf(SourceKey.PIXIV)
        pull()
        waitFor("the failed pull shows its message above the posts") {
            compose.onNodeWithText("Retry").isDisplayed() && oldest.isDisplayed()
        }

        container.registry.failingSources = emptySet()
        val newer = (0 until 8).map { uploads.first().copy(id = PostId(SourceKey.PIXIV, "journey-newer-$it")) }
        uploads.addAll(0, newer)
        pull()
        waitFor("the newest post is in view") { card(newer.first().id).isDisplayed() }
    }

    @Test
    fun scrollingGoesOnLoadingAfterAFailedPageIsRetried() {
        openRecentSearch("journey:paging")
        waitFor("the search shows its first post") { card(uploads.first().id).isDisplayed() }

        container.registry.failingSources = setOf(SourceKey.PIXIV)
        scrollUntil("the second page fails") { compose.onNodeWithText("Retry").isDisplayed() }
        repeat(3) { scroll() }
        assertEquals(1, asked("20"))

        container.registry.failingSources = emptySet()
        activate(compose.onNodeWithText("Retry"))
        waitFor("Retry loads the second page") { asked("20") == 2 && !compose.onNodeWithText("Retry").isDisplayed() }
        scrollUntil("the third page loads by scrolling") { asked("40") == 1 }
        scrollUntil("a third-page post is in view") {
            compose.onAllNodesWithTag(searchCardTestTag(uploads[45].id)).fetchSemanticsNodes().isNotEmpty()
        }
        card(uploads[45].id).assertIsDisplayed()
    }

    private fun card(id: PostId) = compose.onNodeWithTag(searchCardTestTag(id))

    private fun asked(token: String) = container.registry.requests.count { it.source == SourceKey.PIXIV && it.pageToken == token }

    private fun grid() = compose.onNodeWithTag("Search results", useUnmergedTree = true)

    private fun pull() {
        grid().performTouchInput { swipeDown(startY = height * 0.2f, endY = height * 0.8f, durationMillis = 400) }
    }

    private fun scroll() {
        grid().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.4f, durationMillis = 400) }
        compose.waitForIdle()
    }

    private fun scrollUntil(what: String, reached: () -> Boolean) {
        repeat(25) {
            if (reached()) return
            scroll()
        }
        waitFor(what, condition = reached)
    }
}
