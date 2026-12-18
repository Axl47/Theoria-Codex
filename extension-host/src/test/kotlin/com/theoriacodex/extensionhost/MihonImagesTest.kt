package com.theoriacodex.extensionhost

import com.theoriacodex.sources.http.HostUnavailableException
import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesId
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Headers
import okhttp3.HttpUrl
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

    @Test
    fun `a page whose picture answered 429 or was refused for a held host keeps its image address, so the next try asks the source nothing (ADR 0050)`() {
        for (refused in listOf(false, true)) {
            val source = LimitedPictureSource(refused)
            val pages = MihonImages(source, MihonKind.sourceKey(source.id), HostServices(ExtensionImages()))
            val page = Page(0, "${source.baseUrl}/p/1")
            val address = checkNotNull(pages.pageAddress(SChapter.create().apply { url = "/c/1" }, page)).also { pages.remember(it, page) }
            val url = address.toHttpUrl().newBuilder().fragment(null).build()
            val data = address.toHttpUrl().fragment!!.substringAfter('/')
            fun fetch() = runCatching { pages.fetch(address, url, data, OkHttpClient().newCall(Request.Builder().url(url).build())).use { it.code } }.getOrDefault(-1)

            assertEquals(listOf(if (refused) -1 else 429, 200), listOf(fetch(), fetch()))
            assertEquals(1, source.lookups.get())
        }
    }

    @Test
    fun `a named page no longer held is fetched with the request its source builds for it, where that request asks for the same address (ADR 0059)`() {
        val rewriting = RequestBuildingSource { checkNotNull(it.imageUrl).toHttpUrl().newBuilder().setQueryParameter("quality", "full").build() }
        val page = Page(3, "https://reader.test/c/1", imageUrl = "https://img.test/3.jpg")

        val sent = rewriting.sentForForgotten(page)

        assertEquals("https://img.test/3.jpg?quality=full", sent.url.toString())
        assertEquals("3", sent.header(RequestBuildingSource.PAGE_HEADER))
        assertEquals("https://reader.test/", sent.header("Referer"))
    }

    @Test
    fun `a named page no longer held whose source builds its address from the page's own is fetched as a plain request at the address it was handed out at (ADR 0059)`() {
        val resolving = RequestBuildingSource { page -> page.url.toHttpUrl().resolve(checkNotNull(page.imageUrl))!! }
        val joining = RequestBuildingSource { page -> "https://reader.test/data/${page.url}/${page.imageUrl}".toHttpUrl() }

        listOf(
            resolving to Page(3, "https://reader.test/c/1/", imageUrl = "3.jpg"),
            joining to Page(3, "hash", imageUrl = "3.jpg"),
        ).forEach { (source, page) ->
            val sent = source.sentForForgotten(page)
            assertEquals(source.imageCall(page).request().url, sent.url)
            assertEquals(null, sent.header(RequestBuildingSource.PAGE_HEADER))
            assertEquals("https://reader.test/", sent.header("Referer"))
        }
    }

    @Test
    fun `a cover is fetched as a plain request even when its source would build the same address for a page (ADR 0059)`() {
        val source = RequestBuildingSource { checkNotNull(it.imageUrl).toHttpUrl() }

        val sent = source.sentFor { images, key -> images.address(Series(SeriesId(key, "/s"), "Series", coverUrl = "https://img.test/c.jpg")) }

        assertEquals("https://img.test/c.jpg", sent.url.toString())
        assertEquals(null, sent.header(RequestBuildingSource.PAGE_HEADER))
    }

    private fun RequestBuildingSource.sentForForgotten(page: Page): Request =
        sentFor { images, key -> MihonImages(this, key, HostServices(images)).pageAddress(SChapter.create().apply { url = "/c/1" }, page) }

    private fun RequestBuildingSource.sentFor(address: (ExtensionImages, SourceKey) -> String?): Request {
        val images = ExtensionImages(lazyOf(ByteArray(ExtensionImages.KEY_BYTES) { 7 }))
        val key = MihonKind.sourceKey(id)
        images.publish(listOf(MihonKind.hosted(this, HostServices(images))))
        val client = OkHttpClient.Builder().addInterceptor(images).build()
        client.newCall(Request.Builder().url(checkNotNull(address(images, key))).build()).execute().close()
        return sent.single()
    }

    private class RequestBuildingSource(private val image: (Page) -> HttpUrl) : HttpSource() {
        override val id = 10L
        override val name = "Builder"
        override val lang = "en"
        override val baseUrl = "https://reader.test"
        override val supportsLatest = false
        val sent: MutableList<Request> = Collections.synchronizedList(mutableListOf())

        override val client: OkHttpClient = OkHttpClient.Builder()
            .addInterceptor(
                answering { request ->
                    sent += request
                    cannedResponse(request, body = "image")
                },
            )
            .build()

        override fun headersBuilder() = Headers.Builder().add("Referer", "$baseUrl/")

        override fun imageRequest(page: Page): Request = GET(image(page), headers.newBuilder().set(PAGE_HEADER, "${page.index}").build())

        companion object {
            const val PAGE_HEADER = "X-Page"
        }
    }

    private class LimitedPictureSource(private val refused: Boolean) : HttpSource() {
        override val id = 11L
        override val name = "Limited"
        override val lang = "en"
        override val baseUrl = "https://reader.test"
        override val supportsLatest = false
        private val answers = AtomicInteger()
        override val client: OkHttpClient = OkHttpClient.Builder()
            .addInterceptor(
                answering {
                    val first = answers.getAndIncrement() == 0
                    if (first && refused) throw HostUnavailableException("img.test", HostOutageKind.RATE_LIMITED)
                    cannedResponse(it, code = if (first) 429 else 200)
                },
            )
            .build()
        val lookups = AtomicInteger()

        override fun headersBuilder() = Headers.Builder()

        override suspend fun getImageUrl(page: Page): String {
            lookups.incrementAndGet()
            return "https://img.test/1.jpg"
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
