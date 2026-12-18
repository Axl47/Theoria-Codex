package com.theoriacodex.app.journeys

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.theoriacodex.app.FrameStepper
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.viewer.BenchMediaServer
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimatedCoverStillJourneyTest : AppJourneyFixture() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val root = File(instrumentation.targetContext.cacheDir, "journey-cover-still").apply {
        mkdirs()
        resolve(STILL_ROOT).mkdirs()
        resolve(MOTION_ROOT).mkdirs()
        resolve(MOTION_ROOT).resolve(ANIMATION).writeBytes(literalGif(GIF_SIZE, GIF_SIZE, GIF_FRAMES))
        resolve(MOTION_ROOT).resolve(PAGE).writeBytes(literalGif(GIF_SIZE, GIF_SIZE, GIF_FRAMES))
        val still = Bitmap.createBitmap(GIF_SIZE, GIF_SIZE, Bitmap.Config.ARGB_8888).apply { eraseColor(STILL_COLOUR) }
        resolve(STILL_ROOT).resolve(STILL).outputStream().use { still.compress(Bitmap.CompressFormat.PNG, 100, it) }
        still.recycle()
    }
    private val stills = BenchMediaServer(root.resolve(STILL_ROOT), bytesPerSecond = UNTHROTTLED, ttfbMs = 0L)
    private val motion = BenchMediaServer(root.resolve(MOTION_ROOT), bytesPerSecond = UNTHROTTLED, ttfbMs = 0L, holdUntilReleased = true)
    private val frames = FrameStepper(compose)

    @After
    fun stopServers() {
        stills.close()
        motion.close()
        root.deleteRecursively()
    }

    override fun customizePost(index: Int, post: Post): Post {
        if (index != COVER) return post
        val animation = ImageRef(
            "${motion.baseUrl}/$ANIMATION", null, "image/gif", isAnimated = true, thumbnailUrl = "${stills.baseUrl}/$STILL",
        )
        val page = ImageRef("${motion.baseUrl}/$PAGE", null, "image/gif", isAnimated = true)
        return post.copy(preview = animation, full = page, media = listOf(page))
    }

    @Test
    fun theHoldMenuAndTheViewerDrawAnAnimatedCoverFromItsNamedStillWhileItsCardStillAnimates_adr_0105() {
        openRecentSearch(RECENT_SEARCH, source = SourceKey.GELBOORU)
        val card = compose.onNodeWithTag(cardTag())
        waitFor("the cover's card shows its still while the animation is held") {
            card.isDisplayed() && cardCentre() == STILL_COLOUR
        }
        waitFor("the card asks for its animation") { motion.requestsReceived("/$ANIMATION") > 0 }
        assertTrue("the card painted the named still", stills.requestsReceived("/$STILL") > 0)
        val cardAsked = motion.requestsReceived("/$ANIMATION")

        longPress(card)
        waitFor("the hold menu opens") { compose.onAllNodesWithText("Save to Codex").fetchSemanticsNodes().isNotEmpty() }
        waitFor("the hold menu's header draws the still") { stillShownOutsideCard() }
        frames.run(SETTLE_MS)
        assertEquals("the hold menu asked for the animation", cardAsked, motion.requestsReceived("/$ANIMATION"))
        UiDevice.getInstance(instrumentation).pressBack()
        compose.waitForIdle()

        activate(card)
        waitFor("the Viewer opens on the cover") { selectedPost() == "journey-$COVER" }
        waitFor("the Viewer asks for the post's page") { motion.requestsReceived("/$PAGE") > 0 }
        frames.run(SETTLE_MS)
        assertEquals("the Viewer asked for the cover's animation", cardAsked, motion.requestsReceived("/$ANIMATION"))
        pressSystemBack()

        motion.release()
        waitFor("the card is back") { card.isDisplayed() }
        val colours = mutableSetOf<Int>()
        waitFor("the card plays its animation", diagnostics = { "card colours ${colours.map(Integer::toHexString)}" }) {
            frames.run(SAMPLE_GAP_MS)
            colours += cardCentre()
            colours.count { it != STILL_COLOUR } >= MOVING_FRAMES
        }
    }

    private fun cardTag() = searchCardTestTag(posts.getValue(SourceKey.GELBOORU)[COVER].id)

    private fun cardBounds(): Rect = compose.onNodeWithTag(cardTag()).fetchSemanticsNode().boundsInWindow.let {
        Rect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt())
    }

    private fun cardCentre(): Int = screen { shot ->
        val card = cardBounds()
        shot.getPixel(card.centerX(), card.centerY())
    }

    private fun stillShownOutsideCard(): Boolean = screen { shot ->
        val card = cardBounds()
        (0 until shot.height step PROBE_STEP).any { y ->
            (0 until shot.width step PROBE_STEP).any { x -> !card.contains(x, y) && shot.getPixel(x, y) == STILL_COLOUR }
        }
    }

    private fun <T> screen(read: (Bitmap) -> T): T {
        val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        return try {
            read(shot)
        } finally {
            shot.recycle()
        }
    }

    private companion object {
        const val RECENT_SEARCH = "journey:cover-still"
        const val COVER = 0
        const val STILL_ROOT = "stills"
        const val MOTION_ROOT = "motion"
        const val STILL = "cover-still.png"
        const val ANIMATION = "cover.gif"
        const val PAGE = "page.gif"
        const val STILL_COLOUR = Color.MAGENTA
        const val GIF_SIZE = 160
        const val GIF_FRAMES = 20
        const val UNTHROTTLED = 1L shl 40
        const val SETTLE_MS = 3_000L
        const val SAMPLE_GAP_MS = 120L
        const val MOVING_FRAMES = 3
        const val PROBE_STEP = 4
    }
}
