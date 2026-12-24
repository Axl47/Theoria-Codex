package com.theoriacodex.app.journeys

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.os.Debug
import android.util.Log
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.platform.app.InstrumentationRegistry
import coil.imageLoader
import coil.request.SuccessResult
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.testing.captureFromDevice
import com.theoriacodex.app.viewer.BenchMediaServer
import com.theoriacodex.app.viewer.buildViewerPageRequest
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerTallStripJourneyTest : AppJourneyFixture() {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val width = context.resources.displayMetrics.widthPixels
    private val served = File(context.cacheDir, "tall-strip-fixture")
    private var server: BenchMediaServer? = null

    @After
    fun closeServer() {
        server?.close()
        served.deleteRecursively()
    }

    override fun customizePost(index: Int, post: Post): Post {
        if (index != GALLERY) return post
        val strip = ImageRef(stripUrl, null, "image/png")
        val cover = solidImage("cover", Color.MAGENTA)
        return post.copy(preview = cover, full = strip, media = listOf(strip, cover), mediaCount = 2)
    }

    @Test
    fun aStripTooTallForOneBitmapStaysSharpWhileScrolledAndAfterLeavingMidDecode_adr_0313() {
        openGallery()
        activate(compose.onNodeWithContentDescription("Open media overview"))
        activate(compose.onNodeWithText("Vertical"))
        activate(compose.onNodeWithContentDescription("Close media overview"))
        logBase()

        awaitSharp("on opening")
        repeat(SCROLLS) { scroll() }
        awaitSharp("after scrolling")
        logMemory("sharp after scrolling")

        compose.onRoot().performTouchInput { doubleClick(center) }
        awaitSharp("zoomed in")
        compose.onRoot().performTouchInput { doubleClick(center) }
        awaitSharp("zoomed back out")

        scroll()
        pressSystemBack()
        showGallery()
        awaitSharp("after leaving mid-decode and coming back")
    }

    private fun scroll() {
        compose.onRoot().performTouchInput { swipeUp(startY = centerY + height / 4f, endY = centerY - height / 4f) }
        compose.waitForIdle()
    }

    private fun awaitSharp(moment: String) {
        var match = 0f
        val started = System.currentTimeMillis()
        try {
            waitFor("the strip is sharp $moment", timeoutMillis = 20_000) { sharpShare().also { match = it } >= SHARP }
        } finally {
            Log.i(TAG, "$moment: $match of sampled pixels match the source after ${System.currentTimeMillis() - started}ms")
        }
        assertTrue(match >= SHARP)
    }

    private fun sharpShare(): Float {
        val page = compose.onNodeWithContentDescription("Page 1")
        if (!page.isDisplayed()) return 0f
        val node = page.fetchSemanticsNode()
        val pageTop = node.positionInRoot.y
        val rowsPerPx = STRIP_HEIGHT.toFloat() / node.size.height
        val screen: Bitmap = compose.onRoot().captureFromDevice().asAndroidBitmap()
        return SAMPLING_OFFSETS.maxOf { offset -> matchingShare(screen) { y -> (y - pageTop + 0.5f) * rowsPerPx - 0.5f + offset } }
    }

    private fun matchingShare(screen: Bitmap, rowAt: (Int) -> Float): Float {
        var matched = 0
        var sampled = 0
        for (y in screen.height / 4 until screen.height * 11 / 20) {
            val row = rowAt(y)
            if (row < 0f || row >= STRIP_HEIGHT - 1) continue
            val expected = blend(colourAt(row.toInt()), colourAt(row.toInt() + 1), row - row.toInt())
            for (x in SAMPLE_STEP until screen.width - SAMPLE_STEP step SAMPLE_STEP) {
                sampled += 1
                if (near(screen.getPixel(x, y), expected)) matched += 1
            }
        }
        return if (sampled == 0) 0f else matched.toFloat() / sampled
    }

    private fun colourAt(row: Int): Int = if ((row / LINE_PX) % 2 == 0) BANDS[(row / BAND_PX) % BANDS.size] else Color.BLACK

    private fun blend(first: Int, second: Int, share: Float) = Color.rgb(
        lerp(Color.red(first), Color.red(second), share),
        lerp(Color.green(first), Color.green(second), share),
        lerp(Color.blue(first), Color.blue(second), share),
    )

    private fun lerp(from: Int, to: Int, share: Float) = (from + (to - from) * share).roundToInt()

    private fun near(actual: Int, expected: Int) =
        abs(Color.red(actual) - Color.red(expected)) < TOLERANCE &&
            abs(Color.green(actual) - Color.green(expected)) < TOLERANCE &&
            abs(Color.blue(actual) - Color.blue(expected)) < TOLERANCE

    private val stripUrl by lazy {
        served.mkdirs()
        val bitmap = Bitmap.createBitmap(width, STRIP_HEIGHT, Bitmap.Config.RGB_565)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.BLACK)
        val paint = Paint()
        for (top in 0 until STRIP_HEIGHT step LINE_PX * 2) {
            paint.color = colourAt(top)
            canvas.drawRect(0f, top.toFloat(), width.toFloat(), (top + LINE_PX).toFloat(), paint)
        }
        File(served, STRIP).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val running = BenchMediaServer(served, bytesPerSecond = 1L shl 40, ttfbMs = 0).also { server = it }
        "${running.baseUrl}/$STRIP"
    }

    private fun logBase() = io {
        val request = buildViewerPageRequest(context, stripUrl, SourceKey.PIXIV, width).newBuilder().allowHardware(false).build()
        val bitmap = ((context.imageLoader.execute(request) as SuccessResult).drawable as BitmapDrawable).bitmap
        Log.i(
            TAG,
            "strip ${width}x$STRIP_HEIGHT decodes as one bitmap of ${bitmap.width}x${bitmap.height} (${bitmap.allocationByteCount} bytes); " +
                "image memory cache holds ${context.imageLoader.memoryCache?.maxSize} bytes",
        )
        assertTrue("the fixture must be too tall for one bitmap", bitmap.width < width)
    }

    private fun logMemory(moment: String) {
        val info = Debug.MemoryInfo().also(Debug::getMemoryInfo)
        Log.i(TAG, "$moment: graphics ${info.getMemoryStat("summary.graphics")} KB, total ${info.totalPss} KB")
    }

    private fun openGallery() {
        io {
            container.data.recentsRepository.recordSearch(
                Query(QueryMode.Source(SourceKey.PIXIV), listOf("multi"), emptyList(), SortMode.POPULAR, null),
                RECENT_SEARCH,
            )
        }
        launch()
        showGallery()
    }

    private fun showGallery() {
        library(LibrarySection.History)
        openRecentsSection("Searches")
        activate(compose.onNodeWithTag("Recent search:$RECENT_SEARCH"))
        val card = compose.onNodeWithTag(searchCardTestTag(posts.getValue(SourceKey.PIXIV)[GALLERY].id))
        waitFor("gallery card is displayed") { card.isDisplayed() }
        activate(card)
    }

    private companion object {
        const val TAG = "ViewerTallStrip"
        const val GALLERY = 3
        const val RECENT_SEARCH = "journey:strip"
        const val STRIP = "strip.png"
        const val STRIP_HEIGHT = 24_000
        const val LINE_PX = 3
        const val BAND_PX = 1_200
        const val SAMPLE_STEP = 97
        const val TOLERANCE = 32
        const val SHARP = 0.97f
        const val SCROLLS = 4
        val SAMPLING_OFFSETS = floatArrayOf(-0.2f, -0.1f, 0f, 0.1f, 0.2f)
        val BANDS = intArrayOf(Color.WHITE, Color.YELLOW, Color.CYAN)
    }
}
