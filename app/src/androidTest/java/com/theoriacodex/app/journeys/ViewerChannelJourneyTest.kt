package com.theoriacodex.app.journeys

import android.graphics.Color
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.viewer.videoPlaybackInfrastructure
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerChannelJourneyTest : AppJourneyFixture() {
    private val players = InstrumentationRegistry.getInstrumentation().targetContext.videoPlaybackInfrastructure()

    override fun customizePost(index: Int, post: Post): Post {
        val media = when (index) {
            GIF -> fixtureMedia("gif-$index.gif", "image/gif", twoFrameGif())
            VIDEO -> assetVideo("resume-clip.mp4", "video-$index")
            WEBP -> fixtureMedia("webp-$index.webp", "image/webp", twoFrameWebp())
            else -> return post.copy(preview = solidImage("still-$index", Color.HSVToColor(floatArrayOf(index * 40f, 0.6f, 0.9f))))
        }
        return post.copy(preview = solidImage("poster-$index", Color.MAGENTA), full = media, media = listOf(media))
    }

    @Test
    fun aChannelCrossesStillsGifVideoAndWebpThenStopsAndEndsWithThePlayersItStartedWith_adr_0259() {
        openRecentSearch(RECENT_SEARCH)
        val first = compose.onNodeWithTag(searchCardTestTag(posts.getValue(SourceKey.PIXIV)[0].id))
        waitFor("the grid's video card autoplays") { first.isDisplayed() && players.feedPreviewPlayerPool.activePlayerCount() > 0 }
        val feedPlayers = players.feedPreviewPlayerPool.activePlayerCount()
        val viewerPlayers = players.viewerVideoPlayerPool.activePlayerCount()
        activate(first)
        activate(compose.onNodeWithContentDescription("Start slideshow"))

        waitFor("the Channel plays the GIF, the video and the WebP in order", timeoutMillis = CROSSING_MS) { watched().take(5) == ids(0..4) }
        compose.onRoot().performTouchInput { click(center) }
        waitFor("a tap stops the Channel and shows its controls") { compose.onNodeWithContentDescription("Start slideshow").isDisplayed() }
        val stoppedOn = watched().size
        Thread.sleep(STOPPED_MS)
        assertEquals("a stopped Channel stays on its post", stoppedOn, watched().size)

        pressSystemBack()
        waitFor("the grid is back with its own players and the Viewer's released", diagnostics = {
            "viewer ${players.viewerVideoPlayerPool.activePlayerCount()} (started $viewerPlayers), " +
                "feed ${players.feedPreviewPlayerPool.activePlayerCount()} (started $feedPlayers)"
        }) {
            first.isDisplayed() &&
                players.viewerVideoPlayerPool.activePlayerCount() == viewerPlayers &&
                players.feedPreviewPlayerPool.activePlayerCount() == feedPlayers
        }
    }

    private fun ids(range: IntRange): List<PostId> = range.map { posts.getValue(SourceKey.PIXIV)[it].id }

    private fun watched(): List<PostId> =
        io { container.data.recentsRepository.observeWatchedPosts().first() }.sortedBy { it.viewedAtEpochMs }.map { it.post.id }.distinct()

    private companion object {
        const val GIF = 1
        const val VIDEO = 2
        const val WEBP = 3
        const val RECENT_SEARCH = "journey:channel"
        const val CROSSING_MS = 120_000L
        const val STOPPED_MS = 8_000L
    }
}
