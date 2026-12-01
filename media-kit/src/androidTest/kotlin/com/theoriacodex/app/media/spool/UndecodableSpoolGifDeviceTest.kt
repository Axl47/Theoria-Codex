package com.theoriacodex.app.media.spool

import android.graphics.ImageDecoder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil.ImageLoader
import coil.decode.ImageDecoderDecoder
import coil.disk.DiskCache
import coil.request.ErrorResult
import coil.request.ImageRequest
import com.theoriacodex.app.media.FileBackedGifDecoder
import com.theoriacodex.app.media.UndecodableImageEviction
import com.theoriacodex.app.media.admission.MediaAdmission
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UndecodableSpoolGifDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun anUndecodableCompleteGifIsDiscardedAndDownloadedOncePerLoadNeverAgainByItself() = runBlocking {
        val root = File(context.cacheDir, "undecodable-spool-gif").apply { deleteRecursively(); mkdirs() }
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requests.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(HTTP_OK)
                    .message("")
                    .body(TRUNCATED_GIF.toResponseBody(GIF.toMediaType()))
                    .build()
            }
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val spool = MediaSpool(File(root, "spool"), client, scope = scope, admission = MediaAdmission())
        val factory = SpoolGifFetcher.Factory({ spool }, newStart = { null })
        val diskCache = DiskCache.Builder().directory(File(root, "coil")).maxSizeBytes(DISK_CACHE_BYTES).build()
        val loader = ImageLoader.Builder(context)
            .components {
                add(factory)
                add(FileBackedGifDecoder.Factory())
                add(ImageDecoderDecoder.Factory())
            }
            .diskCache(diskCache)
            .memoryCache(null)
            .eventListener(UndecodableImageEviction(diskCache, factory::discardUndecodable))
            .build()
        val key = SpoolRequest(URL, emptyMap()).key
        try {
            repeat(LOADS) { load ->
                val image = ImageRequest.Builder(context).data(URL).setParameter(PROGRESSIVE_GIF_PARAMETER, ProgressiveGif.FEED_CARD).build()
                val failure = (loader.execute(image) as? ErrorResult)?.throwable
                assertTrue(
                    "load ${load + 1} failed as undecodable: $failure",
                    failure is ImageDecoder.DecodeException && failure.error in UNDECODABLE,
                )
                assertEquals("load ${load + 1} downloaded the file once", load + 1, requests.get())
                val discarded = withTimeoutOrNull(DISCARD_MS) {
                    while (spool.audit().entries[key] != null || !spool.directory.list().isNullOrEmpty()) delay(POLL_MS)
                }
                assertNotNull("load ${load + 1} discarded the spool file", discarded)
            }
            delay(QUIET_MS)
            assertEquals("nothing downloaded the file again by itself", LOADS, requests.get())
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    private companion object {
        const val URL = "https://undecodable.device.test/card.gif"
        const val GIF = "image/gif"
        const val HTTP_OK = 200
        const val LOADS = 2
        const val DISK_CACHE_BYTES = 4L * 1024 * 1024
        const val DISCARD_MS = 5_000L
        const val POLL_MS = 20L
        const val QUIET_MS = 2_000L
        val UNDECODABLE = setOf(ImageDecoder.DecodeException.SOURCE_MALFORMED_DATA, ImageDecoder.DecodeException.SOURCE_INCOMPLETE)
        val TRUNCATED_GIF = byteArrayOf(
            0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0x01, 0x00, 0x01, 0x00, 0x80.toByte(), 0x00, 0x00,
            0x00, 0x00, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
            0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
            0x02, 0x10, 0x44, 0x01,
        )
    }
}
