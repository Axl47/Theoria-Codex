package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerSharpWindowTest {
    @get:Rule val folder = TemporaryFolder()
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    @Test fun `a window is only worth it where the source has pixels the scaled picture lost`() {
        assertTrue(viewerNeedsSharpWindow(baseWidthPx = 621, sourceWidthPx = 800, shownWidthPx = 1080f))
        assertTrue(viewerNeedsSharpWindow(baseWidthPx = 1080, sourceWidthPx = 1440, shownWidthPx = 2160f))
        assertTrue(!viewerNeedsSharpWindow(baseWidthPx = 800, sourceWidthPx = 800, shownWidthPx = 2160f))
        assertTrue(!viewerNeedsSharpWindow(baseWidthPx = 1080, sourceWidthPx = 2160, shownWidthPx = 1080f))
    }

    @Test fun `the window keeps at least the shown width and reaches half a screen past it`() {
        assertEquals(ViewerSharpWindow(1, 9_000..<13_000), window(held = null, sourceWidth = 800, top = 10_000f))
        assertEquals(2, window(held = null, sourceWidth = 2160, top = 10_000f)?.sample)
        assertEquals(1, window(held = null, sourceWidth = 2159, top = 10_000f)?.sample)
        assertNull(viewerSharpWindow(null, 800, 40_000, 800, 1080f, 54_000f, 0f, 2000f))
        assertNull(viewerSharpWindow(null, 800, 40_000, 200, 1080f, 54_000f, 2700f, 2700f))
        assertEquals(1, viewerSharpWindow(null, 4000, 3000, 1080, 2160f, 1620f, -390f, 2010f)?.sample)
        assertNull(window(held = null, sourceWidth = 800, top = 40_000f))
    }

    @Test fun `scrolling, zooming and slow decodes keep what is shown inside the window and the budget (ADR 0313)`() {
        val random = Random(366)
        repeat(300) {
            val sourceWidth = random.nextInt(400, 6000)
            val sourceHeight = random.nextInt(8_000, 40_000)
            val baseWidth = sourceWidth / 4
            var held: ViewerSharpWindow? = null
            var zoom = 1f
            var shownTop = 0f
            repeat(100) {
                if (random.nextInt(6) == 0) zoom = listOf(1f, 1.3f, 2f, 4f)[random.nextInt(4)]
                val pageWidth = 1080f * zoom
                val pageHeight = pageWidth * sourceHeight / sourceWidth
                shownTop = when (random.nextInt(4)) {
                    0 -> random.nextFloat() * pageHeight
                    else -> shownTop + random.nextInt(-600, 600)
                }.coerceIn(0f, pageHeight - 1f)
                fun next(from: ViewerSharpWindow?) =
                    viewerSharpWindow(from, sourceWidth, sourceHeight, baseWidth, pageWidth, pageHeight, shownTop, shownTop + 2400f)
                val window = next(held)
                if (window != null) {
                    val rowsPerPx = sourceHeight / pageHeight
                    assertTrue(window.rows.first <= shownTop * rowsPerPx)
                    assertTrue(window.rows.last + 1 >= minOf((shownTop + 2400f) * rowsPerPx, sourceHeight.toFloat()).toInt())
                    val bytes = 4L * (sourceWidth / window.sample) * (window.rows.count() / window.sample)
                    assertTrue("held $bytes bytes", bytes <= 48L * 1024 * 1024 + 64L * sourceWidth)
                    assertEquals(window, next(window))
                }
                if (window == null || random.nextBoolean()) held = window
            }
        }
    }

    private fun window(held: ViewerSharpWindow?, sourceWidth: Int, top: Float): ViewerSharpWindow? {
        val pageHeight = 1080f * 40_000 / sourceWidth
        val shownTop = top * pageHeight / 40_000
        return viewerSharpWindow(held, sourceWidth, 40_000, 200, 1080f, pageHeight, shownTop, shownTop + 2000f * pageHeight / 40_000)
    }

    @Test fun `an open image still decodes after the cache drops its file (ADR 0313)`() {
        val file = strip("strip.png")
        val image = assertNotNullValue(ViewerRegionImage.open(context, file.path, null))
        image.use {
            assertTrue(file.delete())
            val tile = assertNotNullValue(it.decode(ViewerSharpWindow(sample = 1, rows = 1024..<1200)))
            assertEquals(64 to 176, tile.width to tile.height)
            assertEquals(Color.BLUE, tile.getPixel(1, 1))
        }
    }

    @OptIn(ExperimentalCoilApi::class)
    @Test fun `a downloaded image is read from the disk cache and outlives its eviction (ADR 0313)`() {
        val cache = assertNotNullValue(context.imageLoader.diskCache)
        val key = "https://example.invalid/strip.png"
        val editor = assertNotNullValue(cache.openEditor(key))
        strip("downloaded.png").copyTo(editor.data.toFile(), overwrite = true)
        editor.metadata.toFile().writeText("")
        editor.commit()
        assertNotNullValue(ViewerRegionImage.open(context, key, key)).use {
            assertTrue(cache.remove(key))
            assertEquals(Color.BLUE, assertNotNullValue(it.decode(ViewerSharpWindow(1, 1024..<1200))).getPixel(1, 1))
        }
        assertNull(ViewerRegionImage.open(context, key, key))
    }

    @Test fun `a rotated, unreadable or missing image gets no window (ADR 0313)`() {
        val rotated = strip("rotated.jpg", Bitmap.CompressFormat.JPEG)
        ExifInterface(rotated.path).run {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_180.toString())
            saveAttributes()
        }
        assertNull(ViewerRegionImage.open(context, rotated.path, null))
        assertNull(ViewerRegionImage.open(context, folder.newFile("empty.png").path, null))
        assertNull(ViewerRegionImage.open(context, folder.root.resolve("gone.png").path, null))
        assertNull(ViewerRegionImage.open(context, "https://example.invalid/a.png", diskCacheKey = null))
    }

    private fun <T> assertNotNullValue(value: T?): T {
        assertNotNull(value)
        return value!!
    }

    private fun strip(name: String, format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG): File {
        val file = folder.newFile(name)
        val bitmap = Bitmap.createBitmap(64, 1200, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.RED)
        bitmap.setPixels(IntArray(64 * 176) { Color.BLUE }, 0, 64, 0, 1024, 64, 176)
        file.outputStream().use { bitmap.compress(format, 100, it) }
        bitmap.recycle()
        return file
    }
}
