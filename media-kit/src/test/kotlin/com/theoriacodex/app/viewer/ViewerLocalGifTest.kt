package com.theoriacodex.app.viewer

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.asGifInput
import com.theoriacodex.app.media.spool.SpoolOutcome
import com.theoriacodex.app.media.spool.SpoolView
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerLocalGifTest {
    @get:Rule val temporary = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val shown = CopyOnWriteArrayList<StreamedViewerGif?>()

    @Before
    fun registerProvider() {
        val provider = FileProvider(temporary.root)
        provider.attachInfo(context, ProviderInfo().apply { authority = AUTHORITY })
        ShadowContentResolver.registerProviderInternal(AUTHORITY, provider)
    }

    @Test
    fun `a content GIF plays on the streaming decoder and never reaches the fallback (ADR 0336)`() = runBlocking(Dispatchers.IO) {
        temporary.newFile("valid.gif").writeBytes(VALID)
        var fallbacks = 0
        val load = async { play("content://$AUTHORITY/valid.gif") { bytes -> bytes.also { fallbacks += 1 } } }
        withTimeout(TIMEOUT_MS) { while (shown.lastOrNull()?.timeline?.value?.complete != true) delay(POLL_MS) }
        assertTrue(load.isActive)
        load.cancelAndJoin()
        assertEquals(4, checkNotNull(shown.filterNotNull().last().timeline.value).width)
        assertEquals(0, fallbacks)
    }

    @Test
    fun `a content GIF past the limits and a missing file are refused before any decoder opens them (ADR 0336)`() = runBlocking(Dispatchers.IO) {
        temporary.newFile("canvas.gif").writeBytes(VALID.copyOf().also { bytes -> (6..9).forEach { bytes[it] = ALL_BITS } })
        val refused = runCatching { play("content://$AUTHORITY/canvas.gif") { it } }.exceptionOrNull()
        assertTrue("$refused", refused is GifDecodeException)
        val missing = runCatching { play(File(temporary.root, "missing.gif").absolutePath) { it } }.exceptionOrNull()
        assertTrue("$missing", missing is FileNotFoundException)
        assertTrue(shown.isEmpty())
    }

    @Test
    fun `a saved GIF the streaming decoder rejects reaches the fallback with its whole file (ADR 0336)`() = runBlocking(Dispatchers.IO) {
        val damaged = VALID.copyOf().also { it[lzwStart] = ALL_BITS; it[lzwStart + 1] = ALL_BITS }
        val file = temporary.newFile("damaged.gif").apply { writeBytes(damaged) }
        val load = async { play(file.absolutePath) { it } }
        withTimeout(TIMEOUT_MS) { while (shown.filterNotNull().isEmpty()) delay(POLL_MS) }
        shown.filterNotNull().first().decodeFrame(0)

        val fallback = withTimeout(TIMEOUT_MS) { load.await() }

        assertArrayEquals(damaged, checkNotNull(fallback).value)
        assertEquals(null, shown.last())
    }

    @Test
    fun `a GIF the frame index refuses is not read again for Movie, while one only the raster refuses is (ADR 0231)`() = runBlocking(Dispatchers.IO) {
        val hugeCanvas = VALID.copyOf().also { bytes -> (6..9).forEach { bytes[it] = ALL_BITS } }
        val indexReads = AtomicInteger()
        val refused = withTimeout(TIMEOUT_MS) { streamDecoded(completeStream(hugeCanvas, indexReads), MutableStateFlow(true), null, shown::add) { it } }
        assertEquals(null, refused)
        assertEquals(0, indexReads.get())

        val damaged = VALID.copyOf().also { it[lzwStart] = ALL_BITS; it[lzwStart + 1] = ALL_BITS }
        val rasterReads = AtomicInteger()
        val load = async { streamDecoded(completeStream(damaged, rasterReads), MutableStateFlow(true), null, shown::add) { it } }
        withTimeout(TIMEOUT_MS) { while (shown.filterNotNull().none { it.timeline.value?.complete == true }) delay(POLL_MS) }
        shown.filterNotNull().last().decodeFrame(0)
        assertArrayEquals(damaged, checkNotNull(withTimeout(TIMEOUT_MS) { load.await() }).value)
        assertEquals(1, rasterReads.get())
    }

    private fun completeStream(bytes: ByteArray, reads: AtomicInteger): ViewerGifStream {
        val view = SpoolView(1L, bytes.size.toLong(), bytes.size.toLong(), SpoolOutcome.Complete)
        val input = bytes.asGifInput()
        return ViewerGifStream(
            MediaStartPath.CACHE, { view }, MutableStateFlow(view),
            { _, position, buffer, offset, count -> if (position >= bytes.size) -1 else input.read(position, buffer, offset, count) },
            { CompleteViewerGif { reads.incrementAndGet(); bytes } },
        )
    }

    private suspend fun play(location: String, decode: (ByteArray) -> ByteArray?): ViewerGifDecoded<ByteArray>? =
        openLocalViewerGif(context, location) { stream -> streamDecoded(stream, MutableStateFlow(true), null, shown::add, decode = decode) }

    private val lzwStart = FixtureGif(4, 2, emptyList(), globalPalette = PALETTE, trailer = false).encode().size + FRAME_HEADER_BYTES

    private class FileProvider(private val root: File) : ContentProvider() {
        override fun onCreate() = true
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            ParcelFileDescriptor.open(File(root, checkNotNull(uri.lastPathSegment)), ParcelFileDescriptor.MODE_READ_ONLY)
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun getType(uri: Uri) = "image/gif"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }

    private companion object {
        const val AUTHORITY = "local-gifs"
        const val TIMEOUT_MS = 10_000L
        const val POLL_MS = 10L
        const val FRAME_HEADER_BYTES = 20
        const val ALL_BITS = 0xFF.toByte()
        val PALETTE = intArrayOf(0xFF0000, 0x0000FF)
        val VALID = FixtureGif(4, 2, listOf(FixtureFrame(0, 0, 4, 2, ByteArray(8))), globalPalette = PALETTE).encode()
    }
}
