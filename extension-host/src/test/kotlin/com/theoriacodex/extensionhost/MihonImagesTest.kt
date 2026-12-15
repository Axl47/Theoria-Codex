package com.theoriacodex.extensionhost

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MihonImagesTest {
    @Test(timeout = 10_000)
    fun `two requests for one page ask its image address once, and the one that stops waiting does not stop the other (ADR 0280)`() {
        val source = SlowAddressSource()
        val pages = MihonImages(source, MihonKind.sourceKey(source.id), HostServices(ExtensionImages()))
        val page = Page(0, "${source.baseUrl}/p/1")
        val address = checkNotNull(pages.pageAddress(SChapter.create().apply { url = "/c/1" }, page)).also { pages.remember(it, page) }
        val url = address.toHttpUrl().newBuilder().fragment(null).build()
        val data = address.toHttpUrl().fragment!!.substringAfter('/')
        val (kept, stopped) = List(2) { OkHttpClient().newCall(Request.Builder().url(url).build()) }
        val fetching = Executors.newFixedThreadPool(2)
        try {
            val answered = fetching.submit<String> { pages.fetch(address, url, data, kept).use { it.body.string() } }
            assertTrue(source.asked.await(5, TimeUnit.SECONDS))
            val given = fetching.submit<Result<Response>> { runCatching { pages.fetch(address, url, data, stopped) } }
            Thread.sleep(100)

            stopped.cancel()

            assertTrue(given.get(2, TimeUnit.SECONDS).isFailure)
            source.release.countDown()
            assertEquals("image https://img.test/1.jpg", answered.get(5, TimeUnit.SECONDS))
            assertEquals(1, source.lookups.get())
        } finally {
            source.release.countDown()
            fetching.shutdownNow()
        }
    }

    private class SlowAddressSource : HttpSource() {
        override val id = 9L
        override val name = "Slow"
        override val lang = "en"
        override val baseUrl = "https://reader.test"
        override val supportsLatest = false
        override val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(answering { cannedResponse(it, body = "image ${it.url}") }).build()
        val asked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val lookups = AtomicInteger()

        override fun headersBuilder() = Headers.Builder()

        override suspend fun getImageUrl(page: Page): String {
            lookups.incrementAndGet()
            asked.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            return "https://img.test/1.jpg"
        }
    }
}
