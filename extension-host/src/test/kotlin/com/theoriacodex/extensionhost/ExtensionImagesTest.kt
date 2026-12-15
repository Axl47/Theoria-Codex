package com.theoriacodex.extensionhost

import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.CacheControl
import okhttp3.Headers
import okhttp3.OkHttpClient
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionImagesTest {
    private val key = lazyOf(ByteArray(ExtensionImages.KEY_BYTES) { 7 })
    private val images = ExtensionImages(key)
    private val source = ImageServerSource()
    private val server = mihon(source).also { images.publish(listOf(it)) }
    private val serverImages = server.images as MihonImages
    private val page = Page(0, url = "chapter-hash", imageUrl = "/data/1.jpg")
    private val chapter = SChapter.create().apply { url = "/c/1" }

    @Test
    fun `a page gets the address the source builds for it, tagged with the source`() {
        assertTrue(Regex("https://cdn\\.test/data/chapter-hash/data/1\\.jpg#mihon=custom_mihon_1\\.[0-9a-f]{32}/0").matches(serverImages.pageAddress(chapter, page)!!))
    }

    @Test
    fun `a page is fetched by the source's client with the request the source builds (ADR 0059)`() {
        val address = serverImages.remembered(chapter, page)

        assertEquals("source-token page-request", fetch(address))
    }

    @Test
    fun `a cover is fetched by the source's client at its untagged address (ADR 0059)`() {
        val address = images.cover(server.key, "https://covers.test/1.jpg")

        assertTrue(address.startsWith("https://covers.test/1.jpg#mihon=custom_mihon_1."))
        assertEquals("source-token https://covers.test/1.jpg", fetch(address))
        assertEquals("https://cdn.test/", source.sent.last().header("Referer"))
    }

    @Test
    fun `a stored cover is tagged from its series' source key without loading the extension (ADR 0059)`() {
        val asked = mutableListOf<SourceKey>()
        lateinit var cold: ExtensionImages
        cold = ExtensionImages(key) { source ->
            asked += source
            cold.publish(listOf(mihon(this.source, cold)))
        }
        val stored = Series(SeriesId(server.key, "/s"), "Series", coverUrl = "https://covers.test/1.jpg")

        val address = checkNotNull(cold.address(stored))
        assertTrue(asked.isEmpty())
        assertEquals(images.address(stored), address)
        assertEquals("source-token https://covers.test/1.jpg", fetch(address, cold))
        assertEquals(listOf(server.key), asked)
        val named = stored.copy(coverUrl = "https://covers.test/1.jpg#mihon=7.00000000000000000000000000000000")
        assertEquals(address, cold.address(named))
        assertEquals(null, cold.address(stored.copy(coverUrl = null)))
    }

    @Test
    fun `a cover of a source that is no extension's is handed over as stored`() {
        val custom = Series(SeriesId(SourceKey.parseOrThrow("custom_site_example"), "/s"), "Series", coverUrl = "https://site.test/c.jpg#mihon=1")

        assertEquals("https://site.test/c.jpg#mihon=1", images.address(custom))
    }

    @Test
    fun `a page saved in an earlier run is fetched by the source's client at its address`() {
        val saved = images.cover(server.key, "https://cdn.test/old/2.jpg")

        assertEquals("source-token https://cdn.test/old/2.jpg", fetch(saved, ExtensionImages(key).also { it.publish(listOf(mihon(source, it))) }))
    }

    @Test
    fun `a tag this host did not issue is not sent through an extension and is taken off (ADR 0059)`() {
        var loads = 0
        lateinit var checking: ExtensionImages
        checking = ExtensionImages(key) {
            loads += 1
            checking.publish(listOf(server))
        }
        val issued = checking.cover(server.key, "https://covers.test/1.jpg")
        val forged = listOf(
            "https://custom-site.test/thumb.jpg#mihon=custom_mihon_1",
            "https://custom-site.test/thumb.jpg#mihon=custom_mihon_1.00000000000000000000000000000000",
            "https://custom-site.test/thumb.jpg#" + issued.substringAfter('#'),
            "https://custom-site.test/p/1#mihon=custom_mihon_1.00000000000000000000000000000000/0//c/1",
        )

        forged.forEach { assertEquals("app " + it.substringBefore('#'), fetch(it, checking)) }
        assertEquals(0, loads)
        assertEquals("source-token https://covers.test/1.jpg", fetch(issued, checking))
        assertEquals("app https://covers.test/1.jpg", fetch(ExtensionImages().cover(server.key, "https://covers.test/1.jpg"), checking))
    }

    @Test
    fun `an address tagged with a source that is no longer loaded passes down the chain`() {
        val gone = SourceKey.parseOrThrow("custom_mihon_7")

        assertEquals("app https://cdn.test/old/2.jpg", fetch(images.cover(gone, "https://cdn.test/old/2.jpg")))
    }

    @Test
    fun `covers of two kinds' sources with the same numeric id are fetched by their own source (ADR 0056, 0059)`() {
        val anime = HostedSource(
            series = object : SeriesSource by server.series {
                override val key = SourceKey.parseOrThrow("custom_aniyomi_1")
            },
            name = "Anime",
            language = "en",
            siteAddress = { null },
            settings = null,
            images = SourceImages { _, url, _, _ -> cannedResponse(Request.Builder().url(url).build(), body = "anime $url") },
        )
        images.publish(listOf(server, anime))

        assertEquals("source-token https://covers.test/1.jpg", fetch(images.cover(server.key, "https://covers.test/1.jpg")))
        assertEquals("anime https://covers.test/1.jpg", fetch(images.cover(anime.key, "https://covers.test/1.jpg")))
    }

    @Test
    fun `an untagged address passes down the chain unchanged (ADR 0059)`() {
        assertEquals("app https://other.test/a.jpg", fetch("https://other.test/a.jpg"))
        assertEquals("app https://other.test/a.jpg#theirs", fetch("https://other.test/a.jpg#theirs"))
        val seen = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor(images).addInterceptor(answering { seen += it; cannedResponse(it, body = "") }).build()
        val sent = Request.Builder().url("https://other.test/a.jpg#theirs").header("Referer", "https://site.test/").build()
        client.newCall(sent).execute().close()
        assertEquals(listOf(sent.url to sent.headers), seen.map { it.url to it.headers })
    }

    @Test
    fun `an extension failure that is not an IOException still reaches the caller as one`() {
        val address = serverImages.remembered(chapter, page)
        val missingHostClass = NoClassDefFoundError("androidx/preference/PreferenceScreen")
        source.failure = missingHostClass

        val failure = assertFailsWith<IOException> { fetch(address) }

        assertSame(missingHostClass, failure.cause)
    }

    @Test
    fun `a source turned off or removed stops answering once the sources are published again (ADR 0059)`() {
        val address = images.cover(server.key, "https://covers.test/1.jpg")
        assertEquals("source-token https://covers.test/1.jpg", fetch(address))

        images.publish(emptyList())

        assertEquals("app https://covers.test/1.jpg", fetch(address))
    }

    @Test
    fun `a request loads only its own source's extension, and only while that source is not published`() {
        val asked = mutableListOf<SourceKey>()
        lateinit var loading: ExtensionImages
        loading = ExtensionImages(key) { source ->
            asked += source
            loading.publish(listOf(server))
        }
        val address = images.cover(server.key, "https://covers.test/1.jpg")

        repeat(3) { assertEquals("source-token https://covers.test/1.jpg", fetch(address, loading)) }
        assertEquals(listOf(server.key), asked)
    }

    @Test
    fun `a cover request cancelled while its extension loads lets go at once and leaves the source to be asked again (ADR 0059)`() {
        val loadStarted = CountDownLatch(1)
        var hang = true
        lateinit var loading: ExtensionImages
        loading = ExtensionImages(key) {
            loadStarted.countDown()
            if (hang) awaitCancellation()
            loading.publish(listOf(server))
        }
        val address = images.cover(server.key, "https://covers.test/1.jpg")
        val call = appClient(loading).newCall(Request.Builder().url(address).build())
        val fetching = Executors.newSingleThreadExecutor()
        try {
            val fetch = fetching.submit<Result<Response>> { runCatching { call.execute() } }
            check(loadStarted.await(5, TimeUnit.SECONDS))

            call.cancel()

            assertTrue(fetch.get(5, TimeUnit.SECONDS).exceptionOrNull() is IOException)
        } finally {
            call.cancel()
            fetching.shutdownNow()
        }
        hang = false
        assertEquals("source-token https://covers.test/1.jpg", fetch(address, loading))
    }

    @Test
    fun `a request that may only read caches never asks the source or loads its extension (ADR 0059)`() {
        var loads = 0
        val loading = ExtensionImages(key) { loads += 1 }
        val address = images.cover(server.key, "https://covers.test/1.jpg")
        val cachedOnly = Request.Builder().url(address).cacheControl(CacheControl.FORCE_CACHE).build()

        assertEquals("app https://covers.test/1.jpg", appClient(images).newCall(cachedOnly).execute().body.string())
        appClient(loading).newCall(cachedOnly).execute().close()
        assertEquals(0, loads)
    }

    @Test
    fun `a source its load does not publish is asked for once per publish (ADR 0059)`() {
        var loads = 0
        val off = ExtensionImages(key) { loads += 1 }
        val address = images.cover(server.key, "https://covers.test/1.jpg")

        repeat(3) { assertEquals("app https://covers.test/1.jpg", fetch(address, off)) }
        assertEquals(1, loads)
        off.publish(emptyList())
        assertEquals("app https://covers.test/1.jpg", fetch(address, off))
        assertEquals(2, loads)
    }

    @Test
    fun `a load that fails is not retried per image and the request goes out as an ordinary one`() {
        var loads = 0
        val failing = ExtensionImages(key) {
            loads += 1
            error("The device could not be listed")
        }
        val address = images.cover(server.key, "https://covers.test/1.jpg")

        repeat(2) { assertEquals("app https://covers.test/1.jpg", fetch(address, failing)) }
        assertEquals(1, loads)
        failing.publish(listOf(server))
        assertEquals("source-token https://covers.test/1.jpg", fetch(address, failing))
    }

    @Test
    fun `a chapter's pages are handed out without asking where each image is (ADR 0059)`() = runTest {
        val reader = PagePerImageSource()

        val pages = mihon(reader).also { images.publish(listOf(it)) }.series.entryPages(SeriesEntry("/c/1", "Chapter 1"))

        val tagged = listOf("1", "broken", "3").mapIndexed { index, page -> Regex("https://reader\\.test/p/$page#mihon=custom_mihon_2\\.[0-9a-f]{32}/$index//c/1") }
        assertTrue(tagged.zip(pages.map { it.url!! }).all { (expected, address) -> expected.matches(address) })
        assertEquals(emptyList<String>(), reader.asked)
    }

    @Test
    fun `an image's address is asked for when the image is, and one page failing leaves the others`() = runTest {
        val reader = PagePerImageSource()
        val (first, broken, third) = mihon(reader).also { images.publish(listOf(it)) }.series.entryPages(SeriesEntry("/c/1", "Chapter 1")).map { it.url!! }

        assertEquals("image https://img.test/3-2.jpg", fetch(third))
        assertFailsWith<IOException> { fetch(broken) }
        assertEquals("image https://img.test/1-0.jpg", fetch(first))
        fetch(first)

        assertEquals(listOf("/p/3", "/p/broken", "/p/1"), reader.asked)
    }

    @Test
    fun `pages that share an address are told apart, also once they are no longer held (ADR 0059)`() = runTest {
        val reader = PagePerImageSource(pages = listOf("viewer", "viewer"))
        val (first, second) = mihon(reader).also { images.publish(listOf(it)) }.series.entryPages(SeriesEntry("/c/1", "Chapter 1")).map { it.url!! }
        val restarted = ExtensionImages(key).also { it.publish(listOf(mihon(reader, it))) }

        assertTrue(second.startsWith("https://reader.test/p/viewer#mihon=custom_mihon_2.") && second.endsWith("/1//c/1") && first != second)
        assertEquals(listOf("image https://img.test/viewer-1.jpg", "image https://img.test/viewer-0.jpg"), listOf(fetch(second), fetch(first)))
        assertEquals("image https://img.test/viewer-1.jpg", fetch(second, restarted))
        assertEquals(listOf("/c/1", "/c/1"), reader.listed)
    }

    @Test
    fun `a chapter's pages beyond the newest 8192 are forgotten oldest first and listed again when asked (ADR 0059)`() = runTest {
        listOf(8_192 to 1, 8_193 to 2).forEach { (count, listings) ->
            val reader = PagePerImageSource(pages = List(count) { "p$it" })
            val pages = mihon(reader).also { images.publish(listOf(it)) }.series.entryPages(SeriesEntry("/c/1", "Chapter 1")).map { it.url!! }

            assertEquals("image https://img.test/p${count - 1}-${count - 1}.jpg", fetch(pages.last()))
            assertEquals(1, reader.listed.size)
            assertEquals("image https://img.test/p0-0.jpg", fetch(pages.first()))
            assertEquals(listings, reader.listed.size)
        }
    }

    @Test
    fun `an image address that did not give the image is asked for again (ADR 0059)`() = runTest {
        val reader = PagePerImageSource()
        val first = mihon(reader).also { images.publish(listOf(it)) }.series.entryPages(SeriesEntry("/c/1", "Chapter 1")).first().url!!

        reader.expired = true
        assertEquals("expired", fetch(first))
        reader.expired = false
        assertEquals("image https://img.test/1-0.jpg", fetch(first))
        fetch(first)

        assertEquals(listOf("/p/1", "/p/1"), reader.asked)
    }

    @Test
    fun `pages missing together list their chapter once, and a failed listing is not kept (ADR 0059)`() {
        val waiting = 4
        val reader = GatedPagesSource()
        val pages = MihonImages(reader, MihonKind.sourceKey(reader.id), HostServices(images), chapter = { reader.arrived.countDown(); null })
        val pageUrl = "https://reader.test/p/x".toHttpUrl()
        val callers = Executors.newFixedThreadPool(waiting)
        fun loadAll() = (0 until waiting).also { reader.arrived = CountDownLatch(waiting) }.map { index ->
            callers.submit<Result<String>> {
                runCatching { pages.fetch("missing-$index", pageUrl, "$index//c/1", caller.newCall(Request.Builder().url(pageUrl).build())).use { it.body.string() } }
            }
        }.map { it.get(5, TimeUnit.SECONDS) }

        val (failed, loaded) = try {
            reader.failing = true
            val failed = loadAll()
            reader.failing = false
            failed to loadAll()
        } finally {
            callers.shutdownNow()
        }

        assertTrue(failed.all { it.exceptionOrNull() != null })
        assertEquals((0 until waiting).map { "image https://img.test/p$it.jpg" }, loaded.map { it.getOrThrow() })
        assertEquals(2, reader.listings.get())
    }

    @Test
    fun `a reader closed mid-load hands its source's rate limit back to the next page list (ADR 0059)`() {
        val source = RateLimitedSource()
        val hosted = mihon(source).also { images.publish(listOf(server, it)) }
        val pages = hosted.images as MihonImages
        val chapter = SChapter.create().apply { url = "/c/1" }
        val calls = (0 until 4).map { index ->
            val address = pages.remembered(chapter, Page(index, imageUrl = "https://img.test/$index.jpg"))
            appClient(images).newCall(Request.Builder().url(address).build()).also { it.enqueue(ignoringReplies) }
        }
        try {
            assertTrue(source.imageStarted.await(5, TimeUnit.SECONDS))
            calls.forEach(Call::cancel)

            val listed = runBlocking { withTimeout(2_000) { source.getPageList(chapter) } }

            assertEquals(listOf("https://img.test/listed.jpg"), listed.map { it.imageUrl })
        } finally {
            source.released.countDown()
        }
    }

    @Test
    fun `a page the app no longer wants never reaches its source (ADR 0059)`() {
        val reader = PagePerImageSource()
        val hosted = mihon(reader).also { images.publish(listOf(server, it)) }
        val pages = hosted.images as MihonImages
        val chapter = SChapter.create().apply { url = "/c/1" }
        val addresses = listOf(
            pages.remembered(chapter, Page(0, "${reader.baseUrl}/p/1")),
            pages.remembered(chapter, Page(1, imageUrl = "https://img.test/2.jpg")),
            images.tag(hosted.series.key, "${reader.baseUrl}/p/9", "9//c/1"),
        )

        val app = appClient(images)
        for (address in addresses) {
            val gone = app.newCall(Request.Builder().url(address).build()).apply { cancel() }
            assertFailsWith<IOException> { gone.execute() }
        }
        var loads = 0
        val cold = ExtensionImages(key) { loads += 1 }
        val coldCover = checkNotNull(cold.address(Series(SeriesId(server.key, "/s"), "Series", coverUrl = "https://covers.test/1.jpg")))
        assertFailsWith<IOException> { appClient(cold).newCall(Request.Builder().url(coldCover).build()).apply { cancel() }.execute() }
        assertEquals(0, loads)

        assertEquals(emptyList<String>(), reader.listed)
        assertEquals(emptyList<String>(), reader.asked)
        assertEquals(0, reader.requests.get())
    }

    @Test(timeout = 10_000)
    fun `an image address the source never names fails at the call limit instead of holding the request (ADR 0059)`() {
        val reader = PagePerImageSource()
        val pages = MihonImages(reader, MihonKind.sourceKey(reader.id), HostServices(images), limitMs = 200)
        val chapter = SChapter.create().apply { url = "/c/1" }
        val address = pages.remembered(chapter, Page(0, "${reader.baseUrl}/p/1"))
        val url = address.toHttpUrl().newBuilder().fragment(null).build()
        val data = address.toHttpUrl().fragment!!.substringAfter('/')
        val gate = CountDownLatch(1).also { reader.urlGate = it }
        try {
            assertFailsWith<IOException> { pages.fetch(address, url, data, caller.newCall(Request.Builder().url(url).build())) }
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun `a page cancelled while it loads keeps the image address its source named (ADR 0059)`() {
        val reader = PagePerImageSource()
        val pages = MihonImages(reader, MihonKind.sourceKey(reader.id), HostServices(images))
        val chapter = SChapter.create().apply { url = "/c/1" }
        val address = pages.remembered(chapter, Page(0, "${reader.baseUrl}/p/1"))
        val url = address.toHttpUrl().newBuilder().fragment(null).build()
        val data = address.toHttpUrl().fragment!!.substringAfter('/')
        reader.hangImages = true
        val loading = caller.newCall(Request.Builder().url(url).build())
        val fetching = Executors.newSingleThreadExecutor()
        try {
            val fetch = fetching.submit<Result<Response>> { runCatching { pages.fetch(address, url, data, loading) } }
            check(reader.imageStarted.await(5, TimeUnit.SECONDS))

            loading.cancel()

            assertTrue(fetch.get(5, TimeUnit.SECONDS).isFailure)
        } finally {
            loading.cancel()
            fetching.shutdownNow()
        }
        reader.hangImages = false
        pages.fetch(address, url, data, caller.newCall(Request.Builder().url(url).build())).close()
        assertEquals(listOf("/p/1"), reader.asked)
    }

    @Test
    fun `an image's own fragment reaches its source through the tag (ADR 0059)`() {
        val source = FragmentSource()
        val key = MihonKind.sourceKey(source.id)
        images.publish(listOf(server, mihon(source)))
        val forgotten = MihonImages(source, key, HostServices(images))
        listOf("""{"tiles":[3,0,2,1],"tileCols":2,"n":"a%b#c/d"}""", "tile%20").forEachIndexed { index, tiles ->
            val own = "https://img.test/#$tiles".toHttpUrl().encodedFragment
            val page = checkNotNull(forgotten.pageAddress(chapter, Page(index, imageUrl = "https://img.test/$index.webp#$tiles")))

            assertEquals("fragment $own", fetch(page))
            assertEquals("fragment $own", fetch(images.cover(key, "https://img.test/cover$index.webp#$tiles")))
        }
        val plain = images.cover(key, "https://img.test/plain.webp")
        assertEquals(images.tag(key, "https://img.test/plain.webp#"), plain)
        assertEquals("app https://img.test/plain.webp", fetch("$plain~e30"))
    }

    private fun mihon(source: HttpSource, images: ExtensionImages = this.images) = MihonKind.hosted(source, HostServices(images))

    private fun MihonImages.remembered(chapter: SChapter, page: Page): String = checkNotNull(pageAddress(chapter, page)).also { remember(it, page) }

    private fun ExtensionImages.cover(source: SourceKey, url: String): String =
        checkNotNull(address(Series(SeriesId(source, "/s"), "Series", coverUrl = url)))

    private fun fetch(address: String, images: ExtensionImages = this.images): String =
        appClient(images).newCall(Request.Builder().url(address).build()).execute().body.string()

    private fun appClient(images: ExtensionImages) = OkHttpClient.Builder()
        .addInterceptor(images)
        .addInterceptor(answering { request -> cannedResponse(request, body = "app ${request.url}") })
        .build()

    private class PagePerImageSource(private val pages: List<String> = listOf("1", "broken", "3")) : HttpSource() {
        override val id = 2L
        override val name = "Reader"
        override val lang = "en"
        override val baseUrl = "https://reader.test"
        override val supportsLatest = false
        val asked = mutableListOf<String>()
        val listed = mutableListOf<String>()
        val requests = AtomicInteger()
        val imageStarted = CountDownLatch(1)
        var expired = false

        @Volatile
        var hangImages = false

        override val client: OkHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (hangImages && chain.request().url.host == "img.test") {
                    imageStarted.countDown()
                    while (!chain.call().isCanceled()) Thread.sleep(POLL_MS)
                    throw IOException("Canceled")
                }
                chain.proceed(chain.request())
            }
            .addInterceptor(
                answering { request ->
                    requests.incrementAndGet()
                    val image = request.url.host == "img.test"
                    if (image && expired) cannedResponse(request, body = "expired", code = 403) else cannedResponse(request, body = "image ${request.url}")
                },
            )
            .build()

        override fun headersBuilder() = Headers.Builder()

        override suspend fun getPageList(chapter: SChapter): List<Page> {
            listed += chapter.url
            return pages.mapIndexed { index, page -> Page(index, "$baseUrl/p/$page") }
        }

        var urlGate: CountDownLatch? = null

        override suspend fun getImageUrl(page: Page): String {
            urlGate?.await()
            val path = page.url.removePrefix(baseUrl)
            asked += path
            check(!path.endsWith("broken")) { "No image on this page" }
            return "https://img.test/${path.substringAfterLast('/')}-${page.index}.jpg"
        }
    }

    private class RateLimitedSource : HttpSource() {
        override val id = 4L
        override val name = "Rated"
        override val lang = "en"
        override val baseUrl = "https://rated.test"
        override val supportsLatest = false
        val imageStarted = CountDownLatch(1)
        val released = CountDownLatch(1)
        private val permit = Semaphore(1, true)

        override val client: OkHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                while (!permit.tryAcquire(POLL_MS, TimeUnit.MILLISECONDS)) if (chain.call().isCanceled()) throw IOException("Canceled")
                try {
                    chain.proceed(chain.request())
                } finally {
                    permit.release()
                }
            }
            .addInterceptor { chain ->
                if (chain.request().url.host == "img.test") {
                    imageStarted.countDown()
                    while (!released.await(POLL_MS, TimeUnit.MILLISECONDS)) if (chain.call().isCanceled()) throw IOException("Canceled")
                }
                cannedResponse(chain.request(), body = "served ${chain.request().url}")
            }
            .build()

        override fun headersBuilder() = Headers.Builder()

        override fun pageListParse(response: Response): List<Page> = listOf(Page(0, imageUrl = "https://img.test/listed.jpg"))
    }

    private class FragmentSource : HttpSource() {
        override val id = 5L
        override val name = "Tiles"
        override val lang = "en"
        override val baseUrl = "https://tiles.test"
        override val supportsLatest = false

        override val client: OkHttpClient = OkHttpClient.Builder()
            .addInterceptor(answering { request -> cannedResponse(request, body = "fragment ${request.url.encodedFragment}") })
            .build()

        override fun headersBuilder() = Headers.Builder()
    }

    private class GatedPagesSource : HttpSource() {
        override val id = 3L
        override val name = "Gated"
        override val lang = "en"
        override val baseUrl = "https://reader.test"
        override val supportsLatest = false
        val listings = AtomicInteger()

        @Volatile
        var failing = false

        @Volatile
        var arrived = CountDownLatch(0)

        override val client: OkHttpClient = OkHttpClient.Builder()
            .addInterceptor(answering { request -> cannedResponse(request, body = "image ${request.url}") })
            .build()

        override fun headersBuilder() = Headers.Builder()

        override suspend fun getPageList(chapter: SChapter): List<Page> {
            listings.incrementAndGet()
            check(arrived.await(5, TimeUnit.SECONDS))
            delay(100)
            check(!failing) { "Rate limited" }
            return List(4) { Page(it, "$baseUrl/p/$it", imageUrl = "https://img.test/p$it.jpg") }
        }
    }

    private class ImageServerSource : HttpSource() {
        override val id = 1L
        override val name = "Fake"
        override val lang = "en"
        override val baseUrl = "https://cdn.test"
        override val supportsLatest = false

        override val client: OkHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header(TOKEN_HEADER, "source-token").build()) }
            .addInterceptor(
                answering { request ->
                    sent += request
                    cannedResponse(request, body = "${request.header(TOKEN_HEADER)} ${request.header(PAGE_HEADER) ?: request.url}")
                },
            )
            .build()

        val sent = mutableListOf<Request>()

        override fun headersBuilder() = Headers.Builder().add("Referer", "https://cdn.test/")

        var failure: Throwable? = null

        override fun imageRequest(page: Page): Request {
            failure?.let { throw it }
            return Request.Builder().url("$baseUrl/data/${page.url}${page.imageUrl}").header(PAGE_HEADER, "page-request").build()
        }

        private companion object {
            const val TOKEN_HEADER = "X-Source-Token"
            const val PAGE_HEADER = "X-Page"
        }
    }
}

private const val POLL_MS = 10L

private val caller = OkHttpClient()

private val ignoringReplies = object : Callback {
    override fun onFailure(call: Call, e: IOException) = Unit
    override fun onResponse(call: Call, response: Response) = response.close()
}

private suspend fun SeriesSource.entryPages(entry: SeriesEntry): List<ImageRef> = (media(entry) as EntryMedia.Pages).pages
