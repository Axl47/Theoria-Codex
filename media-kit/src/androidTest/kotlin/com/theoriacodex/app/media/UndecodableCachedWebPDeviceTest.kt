package com.theoriacodex.app.media

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil.ImageLoader
import coil.disk.DiskCache
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.SuccessResult
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UndecodableCachedWebPDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun aCachedAnimatedWebPItsDecoderCannotReadIsDownloadedAgainAndAWholeOneIsKept() = runBlocking {
        val root = File(context.cacheDir, "undecodable-cached-webp").apply { deleteRecursively(); mkdirs() }
        val whole = Base64.decode(TWO_FRAME_WEBP, Base64.DEFAULT)
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requests.incrementAndGet()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(HTTP_OK).message("")
                    .body((if (chain.request().url.toString() == URL) whole.copyOf(TRUNCATED_BYTES) else whole).toResponseBody()).build()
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
        val request = { url: String -> ImageRequest.Builder(context).data(url).staticAnimatedWebPFrame(true).build() }
        try {
            repeat(LOADS) { load ->
                val failure = (loader.execute(request(URL)) as? ErrorResult)?.throwable
                assertTrue("load ${load + 1} failed as undecodable: $failure", failure is UndecodableImageException)
                assertEquals("load ${load + 1} downloaded the file", load + 1, requests.get())
            }
            repeat(LOADS) { assertTrue(loader.execute(request(WHOLE_URL)) is SuccessResult) }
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
        const val TRUNCATED_BYTES = 60
        const val DISK_CACHE_BYTES = 4L * 1024 * 1024
        const val TWO_FRAME_WEBP =
            "UklGRoQAAABXRUJQVlA4WAoAAAACAAAAAQAAAQAAQU5JTQYAAAD/////AABBTk1GKAAAAAAAAAAAAAEAAAEAAHgAAAJWUDhMDwAAAC8BQ" +
                "AAABxD9j/4HIqL/AQBBTk1GKAAAAAAAAAAAAAEAAAEAAHgAAABWUDhMDwAAAC8BQAAABxDR//4HIqL/AQA="
    }
}
