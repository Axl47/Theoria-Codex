package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Bitmap
import java.io.FileOutputStream
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowCloseGuard

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class UgoiraMp4ExportTest {
    @get:Rule val temp = TemporaryFolder()

    @Before fun setUp() {
        ShadowCloseGuard.reset()
    }

    @Test fun `cancelled export stops before encoding a frame and releases its muxer`() {
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val playback = UgoiraPlayback(listOf(UgoiraFrame(bitmap, 50), UgoiraFrame(bitmap, 50)))
        var checks = 0
        val result = FileOutputStream(temp.newFile("cancelled.mp4")).use { stream ->
            runCatching { encodeUgoiraMp4(playback, stream.fd) { checks++; throw CancellationException("cancelled") } }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(1, checks)
        assertEquals(emptyList<Throwable>(), ShadowCloseGuard.getErrors())
    }
}
