package com.theoriacodex.app.media

import android.app.Application
import android.graphics.drawable.BitmapDrawable
import androidx.test.core.app.ApplicationProvider
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.SourceResult
import coil.request.Options
import coil.request.Parameters
import coil.size.Scale
import coil.size.Size
import com.github.penfeizhou.animation.webp.WebPDrawable
import java.io.File
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.runBlocking
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import okio.Buffer
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AnimatedWebPDecodeIntegrationTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val bytes get() = Base64.getMimeDecoder().decode(File("src/androidTest/assets/animated/two-frame.webp.b64").readText())

    @Test fun `overview decodes a sampled still frame and viewer retains both controllable frames`() = runBlocking {
        val loader = ImageLoader(context)
        try {
            for (mode in listOf(AnimatedWebPDecodeMode.STATIC_FIRST_FRAME, AnimatedWebPDecodeMode.CONTROLLABLE)) {
                ImageSource(Buffer().write(bytes), context).use { source ->
                    val options = Options(context, size = Size(1, 1), scale = Scale.FIT,
                        parameters = Parameters.Builder().set(ANIMATED_WEBP_DECODE_MODE_PARAMETER, mode).build())
                    val decoder = requireNotNull(AnimatedWebPDecoder.Factory().create(
                        SourceResult(source, "image/webp", DataSource.MEMORY), options, loader,
                    ))
                    val decoded = requireNotNull(decoder.decode())
                    when (mode) {
                        AnimatedWebPDecodeMode.STATIC_FIRST_FRAME -> {
                            val bitmap = (decoded.drawable as BitmapDrawable).bitmap
                            assertEquals(1, bitmap.width)
                            assertEquals(1, bitmap.height)
                            assertTrue(decoded.isSampled)
                            bitmap.recycle()
                        }
                        else -> {
                            val drawable = decoded.drawable as WebPDrawable
                            assertEquals(2, drawable.frameSeqDecoder.frameCount)
                            assertEquals(2, drawable.intrinsicWidth)
                            drawable.stop()
                        }
                    }
                }
            }
        } finally { loader.shutdown() }
    }

    @Test fun `a large animation decodes from its file without copying the file onto the heap (ADR 0230)`() = runBlocking {
        val file = File(context.cacheDir, "padded.webp").apply { writeBytes(paddedWebP(PAD_BYTES)) }
        val loader = ImageLoader(context)
        try {
            ImageSource(file.toOkioPath(), FileSystem.SYSTEM).use { source ->
                val options = Options(context, size = Size(1, 1), scale = Scale.FIT,
                    parameters = Parameters.Builder().set(ANIMATED_WEBP_DECODE_MODE_PARAMETER, AnimatedWebPDecodeMode.CONTROLLABLE).build())
                val decoder = requireNotNull(AnimatedWebPDecoder.Factory().create(SourceResult(source, "image/webp", DataSource.DISK), options, loader))
                val before = allocatedBytes()
                val drawable = requireNotNull(decoder.decode()).drawable as WebPDrawable
                val allocated = allocatedBytes() - before

                assertEquals(2, drawable.frameSeqDecoder.frameCount)
                assertTrue("allocated $allocated bytes for a ${file.length()}-byte file", allocated < file.length() / 4)
                drawable.stop()
            }
        } finally {
            loader.shutdown()
            file.delete()
        }
    }

    private fun paddedWebP(padBytes: Int): ByteArray {
        val chunk = ByteBuffer.allocate(8 + padBytes).order(ByteOrder.LITTLE_ENDIAN)
            .put("JUNK".toByteArray()).putInt(padBytes).array()
        val padded = bytes + chunk
        ByteBuffer.wrap(padded).order(ByteOrder.LITTLE_ENDIAN).putInt(4, padded.size - 8)
        return padded
    }

    private fun allocatedBytes(): Long {
        val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        return threads.getThreadAllocatedBytes(threads.allThreadIds).filter { it > 0 }.sum()
    }

    @Test fun `ordinary animation delegates to the platform decoder`() {
        val loader = ImageLoader(context)
        try {
            ImageSource(Buffer().write(bytes), context).use { source ->
                assertNull(AnimatedWebPDecoder.Factory().create(
                    SourceResult(source, "image/webp", DataSource.MEMORY), Options(context), loader,
                ))
            }
        } finally { loader.shutdown() }
    }

    @Test fun `a frame whose pixels do not decode, or a file with no frame data, is undecodable in every decoded mode (ADR 0108)`() = runBlocking {
        val loader = ImageLoader(context)
        try {
            for (corrupt in listOf(brokenFramePixels(), bytes.copyOf(HEADER_BYTES).withRiffSize())) {
                for (mode in listOf(AnimatedWebPDecodeMode.STATIC_FIRST_FRAME, AnimatedWebPDecodeMode.CONTROLLABLE)) {
                    ImageSource(Buffer().write(corrupt), context).use { source ->
                        val options = Options(context, size = Size(1, 1), scale = Scale.FIT,
                            parameters = Parameters.Builder().set(ANIMATED_WEBP_DECODE_MODE_PARAMETER, mode).build())
                        val decoder = requireNotNull(AnimatedWebPDecoder.Factory().create(SourceResult(source, "image/webp", DataSource.MEMORY), options, loader))
                        val failure = runCatching { decoder.decode() }.exceptionOrNull()
                        assertTrue("$mode of ${corrupt.size} bytes ended with $failure", failure is UndecodableImageException)
                    }
                }
            }
        } finally { loader.shutdown() }
    }

    private fun brokenFramePixels(): ByteArray = bytes.copyOf().also { broken ->
        var chunk = FIRST_CHUNK
        while (chunk + CHUNK_HEADER <= broken.size) {
            val size = ByteBuffer.wrap(broken, chunk + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (String(broken, chunk, 4) == "ANMF") {
                val bitstream = chunk + CHUNK_HEADER + ANMF_HEADER + CHUNK_HEADER
                broken.fill(0xFF.toByte(), bitstream + VP8L_HEADER, chunk + CHUNK_HEADER + size)
            }
            chunk += CHUNK_HEADER + size + (size and 1)
        }
    }

    private fun ByteArray.withRiffSize(): ByteArray = also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(4, it.size - 8) }

    @Test fun `changed dimensions are rejected before allocating a frame`() = runBlocking {
        ImageSource(Buffer().write(bytes), context).use { source ->
            val decoder = AnimatedWebPDecoder(source, Options(context), AnimatedWebPDecodeMode.STATIC_FIRST_FRAME,
                AnimatedWebPHeader(100, 100))
            assertTrue(runCatching { decoder.decode() }.exceptionOrNull() is IOException)
        }
    }
}

private const val PAD_BYTES = 32 * 1024 * 1024
private const val HEADER_BYTES = 30
private const val FIRST_CHUNK = 12
private const val CHUNK_HEADER = 8
private const val ANMF_HEADER = 16
private const val VP8L_HEADER = 5
