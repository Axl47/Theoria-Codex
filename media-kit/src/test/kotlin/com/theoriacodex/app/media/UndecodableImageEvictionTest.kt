package com.theoriacodex.app.media

import android.app.Application
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import coil.disk.DiskCache
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.network.HttpException
import java.io.IOException
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class UndecodableImageEvictionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `a cached body that fails to decode is dropped while network and HTTP failures keep the cache (ADR 0108)`() {
        val cache = DiskCache.Builder().directory(folder.root.toOkioPath()).maxSizeBytes(1_000_000L).build()
        val eviction = UndecodableImageEviction(cache)
        val undecodable = "https://media.example/page.jpg"
        val unreachable = "https://media.example/other.jpg"
        val refused = "https://media.example/refused.jpg"
        listOf(undecodable, unreachable, refused).forEach { key -> cache.openEditor(key)!!.commitAndOpenSnapshot()!!.close() }
        val forbidden = Response.Builder().request(Request.Builder().url(refused).build()).protocol(Protocol.HTTP_1_1)
            .code(403).message("Forbidden").build()

        eviction.onError(request(unreachable), ErrorResult(null, request(unreachable), IOException("offline")))
        eviction.onError(request(refused), ErrorResult(null, request(refused), HttpException(forbidden)))
        eviction.onError(request(undecodable), ErrorResult(null, request(undecodable), IllegalStateException("not an image")))

        assertNull(cache.openSnapshot(undecodable))
        assertNotNull(cache.openSnapshot(unreachable)?.also { it.close() })
        assertNotNull(cache.openSnapshot(refused)?.also { it.close() })
    }

    @Test
    fun `an ImageDecoder failure on malformed or incomplete data drops the cached body and discards the spool file, one reading the source keeps both, and any other failure keeps the spool file (ADR 0108, 0237)`() {
        val cache = DiskCache.Builder().directory(folder.root.toOkioPath()).maxSizeBytes(1_000_000L).build()
        val discarded = mutableListOf<Any>()
        val eviction = UndecodableImageEviction(cache) { request ->
            assertNull("Coil's entry is gone before the spool hook runs", cache.openSnapshot(request.data.toString()))
            discarded += request.data
        }
        val malformed = "https://media.example/malformed.gif"
        val incomplete = "https://media.example/incomplete.gif"
        val unreadable = "https://media.example/unreadable.gif"
        val exhausted = "https://media.example/exhausted.gif"
        listOf(malformed, incomplete, unreadable, exhausted).forEach { key -> cache.openEditor(key)!!.commitAndOpenSnapshot()!!.close() }

        eviction.onError(uriRequest(malformed), ErrorResult(null, uriRequest(malformed), decodeFailure(ImageDecoder.DecodeException.SOURCE_MALFORMED_DATA)))
        eviction.onError(uriRequest(incomplete), ErrorResult(null, uriRequest(incomplete), decodeFailure(ImageDecoder.DecodeException.SOURCE_INCOMPLETE)))
        eviction.onError(uriRequest(unreadable), ErrorResult(null, uriRequest(unreadable), decodeFailure(ImageDecoder.DecodeException.SOURCE_EXCEPTION)))
        eviction.onError(uriRequest(exhausted), ErrorResult(null, uriRequest(exhausted), OutOfMemoryError()))

        assertNull(cache.openSnapshot(malformed))
        assertNull(cache.openSnapshot(incomplete))
        assertNotNull(cache.openSnapshot(unreadable)?.also { it.close() })
        assertNull(cache.openSnapshot(exhausted))
        assertEquals(listOf(Uri.parse(malformed), Uri.parse(incomplete)), discarded)
    }

    private fun uriRequest(url: String) = ImageRequest.Builder(ApplicationProvider.getApplicationContext()).data(Uri.parse(url)).build()

    private fun request(url: String) = ImageRequest.Builder(ApplicationProvider.getApplicationContext()).data(url).build()
}

internal fun decodeFailure(error: Int): Throwable =
    ImageDecoder.DecodeException::class.java
        .getDeclaredConstructor(Int::class.javaPrimitiveType, Throwable::class.java, ImageDecoder.Source::class.java)
        .apply { isAccessible = true }
        .newInstance(error, null, null)
