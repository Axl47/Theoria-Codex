package com.theoriacodex.app.journeys

import android.graphics.Color
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.viewer.BenchMediaServer
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerNeighbourPrefetchJourneyTest : AppJourneyFixture() {
    private val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "journey-neighbour-prefetch").apply {
        mkdirs()
        resolve(GIF_PATH).writeBytes(literalGif(GIF_SIZE, GIF_SIZE, GIF_FRAMES))
    }
    private val server = BenchMediaServer(root, bytesPerSecond = UNTHROTTLED, ttfbMs = 0L, holdUntilReleased = true, bodyHoldMs = BODY_HOLD_MS)

    @After
    fun stopServer() {
        server.close()
        root.deleteRecursively()
    }

    override fun customizePost(index: Int, post: Post): Post = when (index) {
        GIF_POST -> {
            val gif = ImageRef("${server.baseUrl}/$GIF_PATH", null, "image/gif")
            post.copy(preview = solidPoster("gif-poster", Color.MAGENTA), full = gif, media = listOf(gif))
        }
        GIF_POST + 1 -> {
            File(checkNotNull(solidImage("neighbour", Color.GREEN).localPath)).copyTo(root.resolve(NEIGHBOUR_PATH), overwrite = true)
            val original = ImageRef("${server.baseUrl}/$NEIGHBOUR_PATH", null, "image/png")
            post.copy(
                preview = solidPoster("neighbour-poster", Color.GREEN), full = original, media = listOf(original),
                width = EDGE_THE_FEED_LEAVES_ON_ITS_PREVIEW, height = EDGE_THE_FEED_LEAVES_ON_ITS_PREVIEW,
            )
        }
        else -> post
    }

    @Test
    fun aNeighboursFirstRequestComesAfterTheOpenedGifShowsItsFirstFrame_adr_0170() {
        val openedAt = openTheGif()
        server.release()
        waitFor("the GIF's own frames replace its poster", timeoutMillis = SLOW_EMULATOR_WAIT_MS, clockStepMillis = LITERAL_GIF_FRAME_MS) { viewerMediaColour() in GIF_COLOURS }
        waitFor("the neighbour is requested once the GIF shows") { server.firstRequestAt("/$NEIGHBOUR_PATH") != null }

        val gifsFirstByteAt = checkNotNull(server.firstResponseAt("/$GIF_PATH")) + BODY_HOLD_MS - openedAt
        val neighbourAt = neighbourRequestedAfter(openedAt)
        assertTrue(
            "the neighbour was requested $neighbourAt ms after the GIF opened, before the GIF's first byte at $gifsFirstByteAt ms",
            neighbourAt >= minOf(gifsFirstByteAt, FIRST_MEDIA_WAIT_MS - EARLY_MARGIN_MS),
        )
    }

    @Test
    fun aNeighbourStillLoadsOnceTheWaitRunsOutWhenTheFirstFrameNeverShows_adr_0170() {
        val openedAt = openTheGif()
        waitFor("the neighbour is requested once the wait runs out", timeoutMillis = FIRST_MEDIA_WAIT_MS + LATE_MARGIN_MS) {
            server.firstRequestAt("/$NEIGHBOUR_PATH") != null
        }

        val neighbourAt = neighbourRequestedAfter(openedAt)
        assertTrue("the neighbour was requested $neighbourAt ms after the GIF opened", neighbourAt >= FIRST_MEDIA_WAIT_MS - EARLY_MARGIN_MS)
        assertNull("the GIF has received nothing", server.firstResponseAt("/$GIF_PATH"))
    }

    private fun openTheGif(): Long {
        openRecentSearch(RECENT_SEARCH)
        val card = compose.onNodeWithTag(searchCardTestTag(posts.getValue(SourceKey.PIXIV)[GIF_POST].id))
        waitFor("the GIF's search card is on screen") { card.isDisplayed() }
        assertNull("the feed leaves the neighbour's original alone", server.firstRequestAt("/$NEIGHBOUR_PATH"))
        val openedAt = SystemClock.elapsedRealtime()
        card.performSemanticsAction(SemanticsActions.OnClick)
        waitFor("the Viewer opens on the GIF post") { selectedPost() == "journey-$GIF_POST" }
        return openedAt
    }

    private fun neighbourRequestedAfter(openedAt: Long): Long = checkNotNull(server.firstRequestAt("/$NEIGHBOUR_PATH")) - openedAt

    private companion object {
        const val RECENT_SEARCH = "journey:neighbour-prefetch"
        const val GIF_POST = 4
        const val GIF_PATH = "opened.gif"
        const val NEIGHBOUR_PATH = "neighbour.png"
        const val GIF_SIZE = 160
        const val GIF_FRAMES = 20
        val GIF_COLOURS = (1 until GIF_FRAMES).map(::literalGifColour).toSet()
        const val EDGE_THE_FEED_LEAVES_ON_ITS_PREVIEW = 2_000
        const val SLOW_EMULATOR_WAIT_MS = 30_000L
        const val UNTHROTTLED = 1L shl 40
        const val BODY_HOLD_MS = 300L
        const val FIRST_MEDIA_WAIT_MS = 1_500L
        const val EARLY_MARGIN_MS = 100L
        const val LATE_MARGIN_MS = 5_000L
    }
}
