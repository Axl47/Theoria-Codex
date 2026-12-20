package com.theoriacodex.app.media

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.SourceResult
import coil.request.Options
import coil.request.Parameters
import coil.size.Scale
import coil.size.Size
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AnimatedWebPCorruptionTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    @Test fun `a frame whose pixels do not decode, or a file with no frame data, is undecodable in every decoded mode (ADR 0108)`() = runBlocking {
        val loader = ImageLoader(context)
        try {
            for (corrupt in listOf(CorruptWebPs.brokenFramePixels(), CorruptWebPs.headerOnly())) {
                for (mode in listOf(AnimatedWebPDecodeMode.STATIC_FIRST_FRAME, AnimatedWebPDecodeMode.CONTROLLABLE)) {
                    val failure = runCatching { decode(loader, corrupt, mode) }.exceptionOrNull()
                    assertTrue("$mode of ${corrupt.size} bytes ended with $failure", failure is UndecodableImageException)
                }
            }
            for (mode in listOf(AnimatedWebPDecodeMode.STATIC_FIRST_FRAME, AnimatedWebPDecodeMode.CONTROLLABLE)) {
                assertTrue(runCatching { decode(loader, CorruptWebPs.whole, mode) }.isSuccess)
            }
        } finally {
            loader.shutdown()
        }
    }

    private suspend fun decode(loader: ImageLoader, bytes: ByteArray, mode: AnimatedWebPDecodeMode) =
        ImageSource(Buffer().write(bytes), context).use { source ->
            val options = Options(context, size = Size(1, 1), scale = Scale.FIT,
                parameters = Parameters.Builder().set(ANIMATED_WEBP_DECODE_MODE_PARAMETER, mode).build())
            val decoder = requireNotNull(AnimatedWebPDecoder.Factory().create(SourceResult(source, "image/webp", DataSource.MEMORY), options, loader))
            decoder.decode()
        }
}
