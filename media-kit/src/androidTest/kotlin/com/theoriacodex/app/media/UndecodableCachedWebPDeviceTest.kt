package com.theoriacodex.app.media

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil.ImageLoader
import coil.disk.DiskCache
import coil.request.ErrorResult
import coil.request.ImageRequest
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UndecodableCachedWebPDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val whole = CorruptWebPs.whole

    @Test
    fun aCachedAnimatedWebPItsDecoderCannotReadIsDownloadedAgainAndAWholeOneIsKept() = assertEvicted(
        CorruptWebPs.truncated(), AnimatedWebPDecodeMode.STATIC_FIRST_FRAME,
    )

    @Test
    fun aCachedAnimatedWebPWhoseFirstFrameDoesNotDecodeIsDownloadedAgainInEveryDecodedMode() {
        for (mode in listOf(AnimatedWebPDecodeMode.STATIC_FIRST_FRAME, AnimatedWebPDecodeMode.CONTROLLABLE)) {
            assertEvicted(CorruptWebPs.brokenFramePixels(), mode)
            assertEvicted(CorruptWebPs.headerOnly(), mode)
        }
    }

    private fun assertEvicted(corrupt: ByteArray, mode: AnimatedWebPDecodeMode) = runBlocking {
        val root = File(context.cacheDir, "undecodable-cached-webp").apply { deleteRecursively(); mkdirs() }
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requests.incrementAndGet()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(HTTP_OK).message("")
                    .body((if (chain.request().url.toString() == URL) corrupt else whole).toResponseBody()).build()
            }
            .build()
        val diskCache = DiskCache.Builder().directory(root).maxSizeBytes(DISK_CACHE_BYTES).build()
        val loader = ImageLoader.Builder(context)
            .components { add(AnimatedWebPDecoder.Factory()) }
            .diskCache(diskCache)
            .memoryCache(null)
            .respectCacheHeaders(false)
            .okHttpClient(client)
            .eventListenerFactory(UndecodableImageEviction.factory(diskCache))
            .build()
        val request = { url: String -> ImageRequest.Builder(context).data(url).animatedWebPDecodeMode(mode).build() }
        try {
            repeat(LOADS) { load ->
                val failure = (loader.execute(request(URL)) as? ErrorResult)?.throwable
                assertTrue("$mode load ${load + 1} of ${corrupt.size} bytes failed as undecodable: $failure", failure is UndecodableImageException)
                assertEquals("$mode load ${load + 1} downloaded the file", load + 1, requests.get())
            }
            repeat(LOADS) { load ->
                val failure = (loader.execute(request(WHOLE_URL)) as? ErrorResult)?.throwable
                assertNull("$mode load ${load + 1} of the whole file failed: $failure", failure)
            }
            assertEquals("the whole file was downloaded once", LOADS + 1, requests.get())
        } finally {
            loader.shutdown()
            root.deleteRecursively()
        }
    }

    private companion object {
        const val URL = "https://undecodable.device.test/thumbnail.webp"
        const val WHOLE_URL = "https://undecodable.device.test/whole.webp"
        const val HTTP_OK = 200
        const val LOADS = 2
        const val DISK_CACHE_BYTES = 4L * 1024 * 1024
    }
}
