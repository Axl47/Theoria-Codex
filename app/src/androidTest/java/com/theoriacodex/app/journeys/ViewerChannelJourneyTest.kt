package com.theoriacodex.app.journeys

import android.graphics.Color
import android.os.Build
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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ViewerChannelJourneyTest : AppJourneyFixture() {
    private val players = InstrumentationRegistry.getInstrumentation().targetContext.videoPlaybackInfrastructure()

    override fun customizePost(index: Int, post: Post): Post {
        val media = when (index) {
            GIF -> fixtureMedia("gif-$index.gif", "image/gif", twoFrameGif())
            VIDEO -> assetVideo("resume-clip.mp4", "video-$index")
            WEBP -> fixtureMedia("webp-$index.webp", "image/webp", twoFrameWebp())
            BROKEN -> fixtureMedia("broken-$index.jpg", "image/jpeg", byteArrayOf(0, 1, 2, 3)).copy(isAnimated = false)
                .let { broken -> return post.copy(preview = broken, full = broken, media = listOf(broken)) }
            POSTER_ONLY -> fixtureMedia("poster-only-$index.webp", "image/webp", byteArrayOf(0, 1, 2, 3))
            else -> return post.copy(preview = solidImage("still-$index", Color.HSVToColor(floatArrayOf(index * 40f, 0.6f, 0.9f))))
        }
        return post.copy(preview = solidImage("poster-$index", Color.MAGENTA), full = media, media = listOf(media))
    }

    @Test
    fun aChannelCrossesStillsGifVideoAndWebpSkipsABrokenImageGivesAStillPosterFiveSecondsThenStopsAndEndsWithThePlayersItStartedWith_adr_0259() {
        openRecentSearch(RECENT_SEARCH)
        val first = compose.onNodeWithTag(searchCardTestTag(posts.getValue(SourceKey.PIXIV)[0].id))
        waitFor("the grid's video card autoplays") { first.isDisplayed() && players.feedPreviewPlayerPool.activePlayerCount() > 0 }
        val feedPlayers = players.feedPreviewPlayerPool.activePlayerCount()
        val viewerPlayers = players.viewerVideoPlayerPool.activePlayerCount()
        activate(first)
        activate(compose.onNodeWithContentDescription("Start slideshow"))

        val played = ids(0..AFTER_POSTER) - ids(BROKEN..BROKEN).toSet()
        waitFor("the Channel plays the GIF, the video, the WebP, a broken image, a poster-only animation and a still in order", timeoutMillis = CROSSING_MS, diagnostics = { "watched ${watched()}" }) {
            watched().filter { it in played }.take(played.size) == played
        }
        val skipMs = viewedAt(ids(AFTER_BROKEN..AFTER_BROKEN).single()) - viewedAt(ids(WEBP..WEBP).single())
        assertTrue("the broken image is skipped at once, not after the load limit (${skipMs} ms)", skipMs < SKIP_GAP_MS)
        val posterMs = viewedAt(ids(AFTER_POSTER..AFTER_POSTER).single()) - viewedAt(ids(POSTER_ONLY..POSTER_ONLY).single())
        assertTrue("an animation that shows only its poster stays as a still, not the untimed limit (${posterMs} ms)", posterMs < SKIP_GAP_MS)
        compose.onRoot().performTouchInput { click(center) }
        waitFor("a tap stops the Channel and shows its controls") { compose.onNodeWithContentDescription("Start slideshow").isDisplayed() }
        val stoppedOn = watched().size
        Thread.sleep(STOPPED_MS)
        assertEquals("a stopped Channel stays on its post", stoppedOn, watched().size)

        pressSystemBack()
        waitFor("the grid is back and the Viewer's players are released", diagnostics = {
            "viewer ${players.viewerVideoPlayerPool.activePlayerCount()} (started $viewerPlayers)"
        }) { first.isDisplayed() && players.viewerVideoPlayerPool.activePlayerCount() == viewerPlayers }
        assumeTrue(
            "Android 17 drops the grid card's player after a Viewer return (#885)",
            Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN,
        )
        waitFor("the grid has its own players back", diagnostics = {
            "feed ${players.feedPreviewPlayerPool.activePlayerCount()} (started $feedPlayers)"
        }) { players.feedPreviewPlayerPool.activePlayerCount() == feedPlayers }
    }

    private fun ids(range: IntRange): List<PostId> = range.map { posts.getValue(SourceKey.PIXIV)[it].id }

    private fun watched(): List<PostId> =
        io { container.data.recentsRepository.observeWatchedPosts().first() }.sortedBy { it.viewedAtEpochMs }.map { it.post.id }.distinct()

    private fun viewedAt(id: PostId): Long =
        io { container.data.recentsRepository.observeWatchedPosts().first() }.filter { it.post.id == id }.minOf { it.viewedAtEpochMs }

    private companion object {
        const val GIF = 1
        const val VIDEO = 2
        const val WEBP = 3
        const val BROKEN = 4
        const val AFTER_BROKEN = 5
        const val POSTER_ONLY = 6
        const val AFTER_POSTER = 7
        const val RECENT_SEARCH = "journey:channel"
        const val CROSSING_MS = 240_000L
        const val SKIP_GAP_MS = 60_000L
        const val STOPPED_MS = 8_000L
    }
}
