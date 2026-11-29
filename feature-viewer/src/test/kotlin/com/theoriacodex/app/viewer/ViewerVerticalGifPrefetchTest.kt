package com.theoriacodex.app.viewer

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.ImageLoader
import coil.disk.DiskCache
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoQuality
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class ViewerVerticalGifPrefetchTest {
    @Before fun unconfinedMain() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After fun reset() {
        Coil.reset()
        Dispatchers.resetMain()
    }

    @Test
    fun `a Vertical Reader GIF downloads once, into the cache the page then shows it from (ADR 0230)`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val gif = ByteArray(GIF_BYTES).also { "GIF89a".toByteArray().copyInto(it) }
        val requests = AtomicInteger()
        val served = AtomicLong()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/page.gif") { exchange ->
            requests.incrementAndGet()
            exchange.responseHeaders.add("Content-Type", "image/gif")
            exchange.sendResponseHeaders(200, gif.size.toLong())
            exchange.responseBody.use { it.write(gif) }
            served.addAndGet(gif.size.toLong())
        }
        server.start()
        val loader = ImageLoader.Builder(context)
            .diskCache { DiskCache.Builder().directory(context.cacheDir.resolve("vertical-gif-test")).build() }
            .respectCacheHeaders(false)
            .build()
        Coil.setImageLoader(loader)
        val url = "http://127.0.0.1:${server.address.port}/page.gif"
        val media = ViewerMediaState(
            key = ViewerMediaKey(PostId(SourceKey.PIXIV, "1"), 0),
            ref = ImageRef(url, null, "image/gif"),
            kind = ViewerMediaKind.GIF,
            displayLocation = url,
        )
        try {
            prefetchViewerMedia(context, media, VideoQuality.AUTO, pageWidthPx = PAGE_WIDTH_PX)
            loader.execute(buildViewerPageRequest(context, url, SourceKey.PIXIV, PAGE_WIDTH_PX))

            assertEquals(1, requests.get())
            assertEquals(gif.size.toLong(), served.get())
        } finally {
            server.stop(0)
            loader.shutdown()
        }
    }
}

private const val GIF_BYTES = 256 * 1024
private const val PAGE_WIDTH_PX = 1080
