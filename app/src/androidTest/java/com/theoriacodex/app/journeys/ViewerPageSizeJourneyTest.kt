package com.theoriacodex.app.journeys

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.platform.app.InstrumentationRegistry
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.viewer.BenchMediaServer
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerPageSizeJourneyTest : AppJourneyFixture() {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val served = File(context.cacheDir, "page-size-fixture")
    private val servers = mutableListOf<BenchMediaServer>()

    @After
    fun closeServers() {
        servers.forEach(BenchMediaServer::close)
        served.deleteRecursively()
    }

    override fun customizePost(index: Int, post: Post): Post =
        if (index == GALLERY) post.copy(full = pages.first(), media = pages, mediaCount = pages.size) else post

    @Test
    fun aPageKeepsItsPlaceWhilePagesAboveItPaint_adr_0345() {
        io {
            pages.forEach { page ->
                val request = ImageRequest.Builder(context).data(page.url).memoryCachePolicy(CachePolicy.DISABLED).build()
                assertTrue("original ${page.url} is on disk", context.imageLoader.execute(request) is SuccessResult)
            }
        }
        openGallery()
        activate(compose.onNodeWithContentDescription("Open media overview"))
        activate(compose.onNodeWithText("Vertical"))
        activate(compose.onNode(hasText("$TARGET") and hasClickAction()))
        if (compose.onNodeWithContentDescription("Close media overview").isDisplayed()) {
            activate(compose.onNodeWithContentDescription("Close media overview"))
        }
        waitFor("Page $TARGET is on screen") { compose.onNodeWithContentDescription("Page $TARGET").isDisplayed() }
        compose.waitForIdle()
        compose.onRoot().performTouchInput { swipeDown(startY = centerY, endY = centerY + height / 6f, durationMillis = 800) }
        waitFor("Page ${TARGET - 1} comes in above") { compose.onNodeWithContentDescription("Page ${TARGET - 1}").isDisplayed() }
        compose.waitForIdle()

        val (width, height) = SIZES[(TARGET - 2) % SIZES.size]
        fun above() = compose.onNodeWithContentDescription("Page ${TARGET - 1}").fetchSemanticsNode()
        runCatching {
            waitFor("page ${TARGET - 1} has its file's shape", timeoutMillis = 3_000) {
                above().size.let { abs(it.height - it.width * height / width.toFloat()) <= 1f }
            }
        }
        val above = above()
        Log.i(TAG, "before painting: page ${TARGET - 1} is ${above.size} at ${above.positionInRoot.y}, page $TARGET at ${top()}")
        assertTrue("page ${TARGET - 1} is above page $TARGET on screen", above.positionInRoot.y < top())
        assertEquals("page ${TARGET - 1} lays out at its file's shape before it paints", above.size.width * height / width.toFloat(), above.size.height.toFloat(), 1f)

        val start = top()
        servers.last().release()
        val tops = buildList {
            repeat(SAMPLES) {
                Thread.sleep(SAMPLE_MS)
                add(top())
            }
        }
        Log.i(TAG, "page $TARGET top from $start while pages paint: $tops")
        val painted = "/p${TARGET - 2}.png"
        assertTrue("page ${TARGET - 1}'s rendition was served while sampling", servers.last().firstResponseAt(painted) != null)
        assertEquals("page ${TARGET - 1} kept its shape once painted", above.size.height, above().size.height)
        assertTrue("page $TARGET kept its place: started at $start, then $tops", tops.all { abs(it - start) <= 1f })
    }

    private fun top(): Float = compose.onNodeWithContentDescription("Page $TARGET").fetchSemanticsNode().positionInRoot.y

    private val pages: List<ImageRef> by lazy {
        val originals = File(served, "originals").apply { mkdirs() }
        val renditions = File(served, "renditions").apply { mkdirs() }
        repeat(PAGE_COUNT) { index ->
            val (width, height) = SIZES[index % SIZES.size]
            write(File(originals, "p$index.png"), width, height, COLOURS[index % COLOURS.size])
            write(File(renditions, "p$index.png"), width / 2, height / 2, COLOURS[index % COLOURS.size])
        }
        val fast = BenchMediaServer(originals, bytesPerSecond = 1L shl 40, ttfbMs = 0).also(servers::add)
        val held = BenchMediaServer(renditions, bytesPerSecond = 1L shl 40, ttfbMs = 0, holdUntilReleased = true).also(servers::add)
        (0 until PAGE_COUNT).map { index ->
            val rendition = listOf("${held.baseUrl}/p$index.png").takeIf { index > 0 }.orEmpty()
            ImageRef("${fast.baseUrl}/p$index.png", null, "image/png", progressiveUrls = rendition)
        }
    }

    private fun write(file: File, width: Int, height: Int, colour: Int) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun openGallery() {
        io {
            container.data.recentsRepository.recordSearch(
                Query(QueryMode.Source(SourceKey.PIXIV), listOf("multi"), emptyList(), SortMode.POPULAR, null),
                RECENT_SEARCH,
            )
        }
        launch()
        library(LibrarySection.History)
        openRecentsSection("Searches")
        activate(compose.onNodeWithTag("Recent search:$RECENT_SEARCH"))
        val card = compose.onNodeWithTag(searchCardTestTag(posts.getValue(SourceKey.PIXIV)[GALLERY].id))
        waitFor("gallery card is displayed") { card.isDisplayed() }
        activate(card)
    }

    private companion object {
        const val TAG = "ViewerPageSize"
        const val GALLERY = 3
        const val RECENT_SEARCH = "journey:page-size"
        const val PAGE_COUNT = 8
        const val TARGET = 5
        const val SAMPLES = 30
        const val SAMPLE_MS = 100L
        val SIZES = listOf(800 to 400, 800 to 640)
        val COLOURS = listOf(Color.RED, Color.BLUE, Color.GREEN, Color.YELLOW)
    }
}
