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
import org.junit.Assert.assertTrue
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
        var feedPlayers = 0
        skippingTheEmulatorDecoder(VideoSurface.FEED, since = 0) {
            waitFor("the grid's video card autoplays") {
                first.isDisplayed() && feedPlayerCount().also { feedPlayers = it } > 0
            }
        }
        val viewerPlayers = viewerPlayerCount()
        activate(first)
        activate(compose.onNodeWithContentDescription("Start slideshow"))

        val played = ids(0..AFTER_POSTER) - ids(BROKEN..BROKEN).toSet()
        waitFor("the Channel plays the GIF, the video, the WebP, a broken image, a poster-only animation and a still in order", timeoutMillis = CROSSING_MS, clockStepMillis = CHANNEL_CLOCK_STEP_MS, diagnostics = { "watched ${watched()}" }) {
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

        val beforeBack = playbackErrors.recorded()
        pressSystemBack()
        waitFor("the grid is back and the Viewer's players are released", diagnostics = {
            "viewer ${viewerPlayerCount()} (started $viewerPlayers)"
        }) { first.isDisplayed() && viewerPlayerCount() == viewerPlayers }
        skippingTheEmulatorDecoder(VideoSurface.FEED, since = beforeBack) {
            waitFor("the grid has its own players back", diagnostics = {
                "feed ${feedPlayerCount()} (started $feedPlayers)"
            }) { feedPlayerCount() == feedPlayers }
            Thread.sleep(GRID_HOLD_MS)
            assertEquals("the grid keeps its own players after the Viewer", feedPlayers, feedPlayerCount())
        }
    }

    private fun feedPlayerCount(): Int = compose.runOnUiThread { players.feedPreviewPlayerPool.activePlayerCount() }

    private fun viewerPlayerCount(): Int = compose.runOnUiThread { players.viewerVideoPlayerPool.activePlayerCount() }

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
        const val GRID_HOLD_MS = 3_000L
    }
}
