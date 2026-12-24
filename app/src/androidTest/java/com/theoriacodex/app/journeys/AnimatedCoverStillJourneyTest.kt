package com.theoriacodex.app.journeys

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import coil.Coil
import coil.EventListener
import coil.imageLoader
import coil.request.ImageRequest
import com.theoriacodex.app.FrameStepper
import com.theoriacodex.app.media.spool.PROGRESSIVE_GIF_PARAMETER
import com.theoriacodex.app.media.spool.ProgressiveGif
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.viewer.BenchMediaServer
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimatedCoverStillJourneyTest : AppJourneyFixture() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val root = File(instrumentation.targetContext.cacheDir, "journey-cover-still").apply {
        mkdirs()
        resolve(ANIMATION).writeBytes(literalGif(GIF_SIZE, GIF_SIZE, GIF_FRAMES))
        writeSolidPng(resolve(PAGE), PAGE_COLOUR)
        writeSolidPng(resolve(STILL), STILL_COLOUR)
    }
    private val server = BenchMediaServer(root, bytesPerSecond = UNTHROTTLED, ttfbMs = 0L)
    private val frames = FrameStepper(compose)
    private val requests = CopyOnWriteArrayList<ImageRequest>()
    private val appImageLoader = instrumentation.targetContext.imageLoader

    @After
    fun stopRecordingRequests() = Coil.setImageLoader(appImageLoader)

    @After
    fun stopServer() {
        server.close()
        root.deleteRecursively()
    }

    override fun customizePost(index: Int, post: Post): Post {
        if (index != COVER) return post
        val animation = ImageRef("${server.baseUrl}/$ANIMATION", null, "image/gif", isAnimated = true, thumbnailUrl = "${server.baseUrl}/$STILL")
        val page = ImageRef("${server.baseUrl}/$PAGE", null, "image/png")
        return post.copy(preview = animation, full = page, media = listOf(page))
    }

    @Test
    fun theHoldMenuAndTheViewerDrawAnAnimatedCoverFromItsNamedStillWhileItsCardAnimates_adr_0105() {
        Coil.setImageLoader(appImageLoader.newBuilder().eventListener(object : EventListener {
            override fun onStart(request: ImageRequest) {
                requests += request
            }
        }).build())
        openRecentSearch(RECENT_SEARCH)
        val card = compose.onNodeWithTag(cardTag())
        waitFor("the cover's card is laid out") { card.isDisplayed() }
        assertCardAnimates()

        val stillsBeforeMenu = stillRequests()
        longPress(card)
        waitFor("the hold menu opens") { compose.onAllNodesWithText("Save to Codex").fetchSemanticsNodes().isNotEmpty() }
        waitFor("the hold menu's header draws the still", diagnostics = ::describeRequests) { stillShownOutsideCard() }
        frames.run(SETTLE_MS)
        assertTrue("the hold menu asked for the still: ${describeRequests()}", stillRequests() > stillsBeforeMenu)
        assertEquals("the hold menu asked for the animation: ${describeRequests()}", emptyList<String>(), animationReaders())
        UiDevice.getInstance(instrumentation).pressBack()
        compose.waitForIdle()

        val stillsBeforeViewer = stillRequests()
        activate(card)
        waitFor("the Viewer opens on the cover") { selectedPost() == "journey-$COVER" }
        waitFor("the Viewer loads the post's page", diagnostics = ::describeRequests) { requests.any { it.data.toString().endsWith("/$PAGE") } }
        frames.run(SETTLE_MS)
        assertTrue("the Viewer asked for the still: ${describeRequests()}", stillRequests() > stillsBeforeViewer)
        assertEquals("the Viewer asked for the animation: ${describeRequests()}", emptyList<String>(), animationReaders())
        pressSystemBack()

        waitFor("the card is back") { card.isDisplayed() }
        assertCardAnimates()
    }

    private fun assertCardAnimates() {
        val colours = mutableSetOf<Int>()
        waitFor("the card plays its animation", diagnostics = { "card colours ${colours.map(Integer::toHexString)}; ${describeRequests()}" }) {
            frames.run(SAMPLE_GAP_MS)
            colours += cardCentre()
            colours.count { it != STILL_COLOUR } >= MOVING_FRAMES
        }
    }

    private fun stillRequests(): Int = requests.count { it.data.toString().endsWith("/$STILL") }

    private fun animationReaders(): List<String> = requests
        .filter { it.data.toString().endsWith("/$ANIMATION") }
        .filterNot { it.parameters.value<ProgressiveGif>(PROGRESSIVE_GIF_PARAMETER) in CARD_ROLES }
        .map(::describe)

    private fun describeRequests(): String = requests.joinToString(prefix = "requests: ") { describe(it) }

    private fun describe(request: ImageRequest): String =
        "${request.data.toString().substringAfterLast('/')}[${request.parameters.value<ProgressiveGif>(PROGRESSIVE_GIF_PARAMETER)}]"

    private fun cardTag() = searchCardTestTag(posts.getValue(SourceKey.PIXIV)[COVER].id)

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

    private fun writeSolidPng(file: File, colour: Int) {
        val bitmap = Bitmap.createBitmap(GIF_SIZE, GIF_SIZE, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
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
        const val STILL = "cover-still.png"
        const val ANIMATION = "cover.gif"
        const val PAGE = "page.png"
        const val STILL_COLOUR = Color.MAGENTA
        const val PAGE_COLOUR = Color.YELLOW
        const val GIF_SIZE = 160
        const val GIF_FRAMES = 20
        const val UNTHROTTLED = 1L shl 40
        const val SETTLE_MS = 3_000L
        const val SAMPLE_GAP_MS = 120L
        const val MOVING_FRAMES = 3
        const val PROBE_STEP = 4
        val CARD_ROLES = setOf(ProgressiveGif.FEED_CARD, ProgressiveGif.FEED_PRELOAD)
    }
}
