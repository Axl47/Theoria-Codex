package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.util.Size
import androidx.test.core.app.ApplicationProvider
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
class ViewerImageSizeTest {
    @get:Rule val folder = TemporaryFolder()
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    @Test fun `a local page's size is read from its file in every form the app names it (ADR 0345)`() {
        val file = image("local.png", 300, 1700)
        assertEquals(Size(300, 1700), readViewerImageSize(context, file.path))
        assertEquals(Size(300, 1700), readViewerImageSize(context, Uri.fromFile(file).toString()))
    }

    @OptIn(ExperimentalCoilApi::class)
    @Test fun `a downloaded page's size is read from the disk cache, and a page not downloaded has none (ADR 0345)`() {
        val url = "https://example.invalid/page.webp"
        assertNull(readViewerImageSize(context, url))
        val cache = requireNotNull(context.imageLoader.diskCache)
        val editor = requireNotNull(cache.openEditor(url))
        image("page.webp", 720, 410, Bitmap.CompressFormat.WEBP_LOSSLESS).copyTo(editor.data.toFile(), overwrite = true)
        editor.metadata.toFile().writeText("")
        editor.commit()
        assertEquals(Size(720, 410), readViewerImageSize(context, url))
        cache.remove(url)
        assertNull(readViewerImageSize(context, url))
    }

    @Test fun `a rotated, unreadable or missing file has no size (ADR 0345)`() {
        val rotated = image("rotated.jpg", 300, 600, Bitmap.CompressFormat.JPEG)
        ExifInterface(rotated.path).run {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        assertNull(readViewerImageSize(context, rotated.path))
        assertNull(readViewerImageSize(context, folder.newFile("empty.png").path))
        assertNull(readViewerImageSize(context, File(folder.root, "gone.png").path))
        assertNull(readViewerImageSize(context, "spool:page"))
    }

    private fun image(name: String, width: Int, height: Int, format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG): File {
        val file = File(folder.root, name)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        file.outputStream().use { bitmap.compress(format, 100, it) }
        bitmap.recycle()
        return file
    }
}
