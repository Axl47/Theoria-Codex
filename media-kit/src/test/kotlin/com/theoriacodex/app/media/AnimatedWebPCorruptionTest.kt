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
import java.util.concurrent.locks.LockSupport
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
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

    @Test fun `a whole file decodes even when its decoding thread is woken before the library has parsed it (ADR 0108)`() = runBlocking {
        val loader = ImageLoader(context)
        try {
            for (mode in listOf(AnimatedWebPDecodeMode.STATIC_FIRST_FRAME, AnimatedWebPDecodeMode.CONTROLLABLE)) {
                val wakesItsReader = object : ForwardingSource(Buffer().write(CorruptWebPs.whole)) {
                    override fun read(sink: Buffer, byteCount: Long): Long =
                        super.read(sink, byteCount).also { LockSupport.unpark(Thread.currentThread()) }
                }
                decode(loader, wakesItsReader.buffer(), mode)
            }
        } finally {
            loader.shutdown()
        }
    }

    private suspend fun decode(loader: ImageLoader, bytes: ByteArray, mode: AnimatedWebPDecodeMode) =
        decode(loader, Buffer().write(bytes), mode)

    private suspend fun decode(loader: ImageLoader, bytes: BufferedSource, mode: AnimatedWebPDecodeMode) =
        ImageSource(bytes, context).use { source ->
            val options = Options(context, size = Size(1, 1), scale = Scale.FIT,
                parameters = Parameters.Builder().set(ANIMATED_WEBP_DECODE_MODE_PARAMETER, mode).build())
            val decoder = requireNotNull(AnimatedWebPDecoder.Factory().create(SourceResult(source, "image/webp", DataSource.MEMORY), options, loader))
            decoder.decode()
        }
}
