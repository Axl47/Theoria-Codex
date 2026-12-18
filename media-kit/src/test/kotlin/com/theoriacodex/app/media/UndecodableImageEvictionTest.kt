package com.theoriacodex.app.media

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import coil.EventListener
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageDecoderDecoder
import coil.decode.ImageSource
import coil.disk.DiskCache
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.Options
import coil.network.HttpException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class UndecodableImageEvictionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `a cached body that fails to decode is dropped while network and HTTP failures keep the cache (ADR 0108)`() {
        val cache = DiskCache.Builder().directory(folder.root.toOkioPath()).maxSizeBytes(1_000_000L).build()
        val undecodable = "https://media.example/page.jpg"
        val unreachable = "https://media.example/other.jpg"
        val refused = "https://media.example/refused.jpg"
        listOf(undecodable, unreachable, refused).forEach { key -> cache.openEditor(key)!!.commitAndOpenSnapshot()!!.close() }
        val forbidden = Response.Builder().request(Request.Builder().url(refused).build()).protocol(Protocol.HTTP_1_1)
            .code(403).message("Forbidden").build()

        fail(cache, request(unreachable), IOException("offline"))
        fail(cache, request(refused), HttpException(forbidden))
        fail(cache, request(undecodable), IllegalStateException("not an image"))

        assertNull(cache.openSnapshot(undecodable))
        assertNotNull(cache.openSnapshot(unreachable)?.also { it.close() })
        assertNotNull(cache.openSnapshot(refused)?.also { it.close() })
    }

    @Test
    fun `an ImageDecoder failure on malformed or incomplete data drops the cached body and discards the spool file, one reading the source keeps both, and any other failure keeps the spool file (ADR 0108, 0237)`() {
        val cache = DiskCache.Builder().directory(folder.root.toOkioPath()).maxSizeBytes(1_000_000L).build()
        val discarded = mutableListOf<Any>()
        val spooled = { request: ImageRequest ->
            DiscardingFetch {
                assertNull("Coil's entry is gone before the spool file is discarded", cache.openSnapshot(request.data.toString()))
                discarded += request.data
            }
        }
        val malformed = "https://media.example/malformed.gif"
        val incomplete = "https://media.example/incomplete.gif"
        val unreadable = "https://media.example/unreadable.gif"
        val exhausted = "https://media.example/exhausted.gif"
        listOf(malformed, incomplete, unreadable, exhausted).forEach { key -> cache.openEditor(key)!!.commitAndOpenSnapshot()!!.close() }

        fail(cache, uriRequest(malformed), decodeFailure(ImageDecoder.DecodeException.SOURCE_MALFORMED_DATA), spooled)
        fail(cache, uriRequest(incomplete), decodeFailure(ImageDecoder.DecodeException.SOURCE_INCOMPLETE), spooled)
        fail(cache, uriRequest(unreadable), decodeFailure(ImageDecoder.DecodeException.SOURCE_EXCEPTION), spooled)
        fail(cache, uriRequest(exhausted), OutOfMemoryError(), spooled)

        assertNull(cache.openSnapshot(malformed))
        assertNull(cache.openSnapshot(incomplete))
        assertNotNull(cache.openSnapshot(unreadable)?.also { it.close() })
        assertNull(cache.openSnapshot(exhausted))
        assertEquals(listOf(Uri.parse(malformed), Uri.parse(incomplete)), discarded)
    }

    @Test
    fun `a fetcher that declined the load is not told when another fetcher supplied the bytes (ADR 0237)`() {
        val cache = DiskCache.Builder().directory(folder.root.toOkioPath()).maxSizeBytes(1_000_000L).build()
        val told = mutableListOf<String>()
        val request = uriRequest("https://media.example/malformed.gif")
        val listener = UndecodableImageEviction.factory(cache).create(request)

        listener.fetched(request, DiscardingFetch { told += "the declining fetcher" }, null)
        listener.fetched(request, Fetcher { null }, served())
        listener.onError(request, ErrorResult(null, request, decodeFailure(ImageDecoder.DecodeException.SOURCE_MALFORMED_DATA)))

        assertEquals(emptyList<String>(), told)
    }

    @Test
    fun `a failed removal of the cached body stays inside the listener, so the load reports once and the spool file is still discarded (ADR 0108, 0237)`() {
        val cache = DiskCache.Builder().directory(folder.root.toOkioPath()).maxSizeBytes(1_000_000L).build()
        val removals = mutableListOf<String>()
        val failing = object : DiskCache by cache {
            override fun remove(key: String): Boolean {
                removals += key
                throw IOException("the cache journal could not be written")
            }
        }
        val discarded = mutableListOf<Any>()
        val animated = uriRequest("https://media.example/malformed.gif")
        val still = request("https://media.example/still.png")
        cache.openEditor(animated.data.toString())!!.commitAndOpenSnapshot()!!.close()
        cache.openEditor(still.data.toString())!!.commitAndOpenSnapshot()!!.close()

        listOf(
            animated to decodeFailure(ImageDecoder.DecodeException.SOURCE_MALFORMED_DATA),
            still to IllegalStateException("the bitmap could not be decoded"),
        ).forEach { (request, failure) -> fail(failing, request, failure) { DiscardingFetch { discarded += it.data } } }

        assertEquals(listOf("https://media.example/malformed.gif", "https://media.example/still.png"), removals)
        assertEquals(listOf(animated.data), discarded)
    }

    @Test
    fun `a decode error removes only the cached body its own load read, however the entry changed since (ADR 0108)`() {
        val url = "https://media.example/changing.jpg"
        repeat(SEQUENCES) { seed ->
            val random = Random(seed)
            val cache = DiskCache.Builder().directory(folder.newFolder().toOkioPath()).maxSizeBytes(1_000_000L).build()
            val loads = mutableListOf<Pair<EventListener, Int?>>()
            val readers = mutableListOf<DiskCache.Snapshot>()
            var writer: Pair<DiskCache.Editor, Int>? = null
            var doomed = false
            var stored: Int? = null
            var writes = 0
            val steps = mutableListOf<String>()
            repeat(STEPS) {
                when (random.nextInt(8)) {
                    0 -> if (writer == null) {
                        cache.openEditor(url)?.let { editor ->
                            writes++
                            editor.metadata.toFile().writeText("m".repeat(writes))
                            editor.data.toFile().writeText("body")
                            writer = editor to writes
                            doomed = false
                            steps += "write $writes begins"
                        }
                    }
                    1 -> writer?.let { (editor, version) ->
                        editor.commit()
                        if (!doomed) stored = version
                        writer = null
                        steps += "write $version commits"
                    }
                    2 -> writer?.let { (editor, version) ->
                        editor.abort()
                        writer = null
                        steps += "write $version aborts"
                    }
                    3 -> {
                        cache.remove(url)
                        stored = null
                        doomed = true
                        steps += "removed"
                    }
                    4 -> {
                        val listener = UndecodableImageEviction.factory(cache).create(request(url))
                        listener.fetched(request(url), Fetcher { null }, served())
                        loads += listener to stored.takeIf { writer == null }
                        steps += "load reads ${loads.last().second}"
                    }
                    5 -> cache.openSnapshot(url)?.let { reader ->
                        readers += reader
                        reader.data.toFile().writeText("BODY")
                        steps += "reader holds and patches the body"
                    }
                    6 -> readers.removeLastOrNull()?.let { reader ->
                        reader.close()
                        steps += "reader closes"
                    }
                    else -> if (loads.isNotEmpty()) {
                        val (listener, version) = loads.removeAt(random.nextInt(loads.size))
                        listener.onError(request(url), ErrorResult(null, request(url), IllegalStateException("not an image")))
                        if (writer == null && version == stored) stored = null
                        steps += "load of $version fails"
                    }
                }
                if (writer == null) {
                    val actual = cache.openSnapshot(url)?.use { it.metadata.toFile().length().toInt() }
                    assertEquals("seed $seed: $steps", stored, actual)
                }
            }
            readers.forEach { it.close() }
        }
    }

    @Test
    fun `a rewrite of the same size and a response the cache did not take are not the body a load read (ADR 0108)`() {
        val cache = DiskCache.Builder().directory(folder.newFolder().toOkioPath()).maxSizeBytes(1_000_000L).build()
        val url = "https://media.example/twice.jpg"
        val write = { body: String ->
            val editor = cache.openEditor(url)!!
            editor.metadata.toFile().writeText(body)
            editor.commit()
        }
        val load = { result: FetchResult ->
            UndecodableImageEviction.factory(cache).create(request(url)).also { it.fetched(request(url), Fetcher { null }, result) }
        }
        val failure = ErrorResult(null, request(url), IllegalStateException("not an image"))

        write("first")
        val replaced = load(served())
        write("again")
        val streamed = load(uncached())
        replaced.onError(request(url), failure)
        streamed.onError(request(url), failure)
        assertNotNull(cache.openSnapshot(url)?.also { it.close() })

        load(served()).onError(request(url), failure)
        assertNull(cache.openSnapshot(url))
    }

    @Test
    fun `a load that failed before any fetch returned, or whose lookup failed, removes nothing and fails only for its own reason (ADR 0108)`() {
        val cache = DiskCache.Builder().directory(folder.newFolder().toOkioPath()).maxSizeBytes(1_000_000L).build()
        val url = "https://media.example/unread.jpg"
        cache.openEditor(url)!!.commitAndOpenSnapshot()!!.close()
        UndecodableImageEviction.factory(cache).create(request(url))
            .onError(request(url), ErrorResult(null, request(url), IllegalStateException("the fetcher failed")))
        assertNotNull(cache.openSnapshot(url)?.also { it.close() })

        var broken = true
        val failing = object : DiskCache by cache {
            override fun openSnapshot(key: String): DiskCache.Snapshot? =
                if (broken) throw IOException("the cache journal could not be read") else cache.openSnapshot(key)
        }
        val listener = UndecodableImageEviction.factory(failing).create(request(url))
        listener.fetched(request(url), Fetcher { null }, served())
        broken = false
        listener.onError(request(url), ErrorResult(null, request(url), IllegalStateException("not an image")))
        assertNotNull(cache.openSnapshot(url)?.also { it.close() })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a truncated image the platform decoder refuses leaves the disk cache, so the next load downloads it again (ADR 0108)`() {
        val outcomes = loadTwice(truncatedImages()) { this }

        assertEquals(
            listOf(
                "header.jpg: IllegalStateException, evicted, 2 download(s)",
                "half.jpg: shown, kept, 1 download(s)",
                "header.png: IllegalStateException, evicted, 2 download(s)",
                "half.png: shown, kept, 1 download(s)",
                "header.webp: DecodeException, evicted, 2 download(s)",
                "half.webp: DecodeException, evicted, 2 download(s)",
                "header.gif: DecodeException, evicted, 2 download(s)",
                "half.gif: DecodeException, evicted, 2 download(s)",
            ),
            outcomes,
        )
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `an animated WebP its own decoder cannot read leaves the disk cache, and a whole one stays (ADR 0108)`() {
        val whole = Base64.getDecoder().decode(TWO_FRAME_WEBP)
        val bodies = listOf("whole" to whole) + listOf(44, 60).map { "cut-at-$it" to whole.copyOf(it) }

        val outcomes = listOf<ImageRequest.Builder.() -> ImageRequest.Builder>(
            { staticAnimatedWebPFrame(true) },
            { animatedWebPDecodeMode(AnimatedWebPDecodeMode.CONTROLLABLE) },
        ).flatMap { mode -> loadTwice(bodies.map { (name, bytes) -> "$name.webp" to bytes }, mode) }

        assertEquals(
            listOf(
                "whole.webp: shown, kept, 1 download(s)",
                "cut-at-44.webp: UndecodableImageException, evicted, 2 download(s)",
                "cut-at-60.webp: UndecodableImageException, evicted, 2 download(s)",
                "whole.webp: shown, kept, 1 download(s)",
                "cut-at-44.webp: UndecodableImageException, evicted, 2 download(s)",
                "cut-at-60.webp: UndecodableImageException, evicted, 2 download(s)",
            ),
            outcomes,
        )
    }

    private fun loadTwice(
        bodies: List<Pair<String, ByteArray>>,
        configure: ImageRequest.Builder.() -> ImageRequest.Builder,
    ): List<String> {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val cache = DiskCache.Builder().directory(folder.newFolder().toOkioPath()).maxSizeBytes(1_000_000L).build()
        var body = ByteArray(0)
        var downloads = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            downloads++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        val loader = ImageLoader.Builder(context)
            .components {
                add(AnimatedWebPDecoder.Factory())
                add(FileBackedGifDecoder.Factory())
                add(ImageDecoderDecoder.Factory())
            }
            .diskCache(cache)
            .memoryCache(null)
            .respectCacheHeaders(false)
            .okHttpClient(client)
            .eventListenerFactory(UndecodableImageEviction.factory(cache))
            .build()
        return bodies.map { (name, bytes) ->
            body = bytes
            downloads = 0
            val url = "https://media.example/$name"
            val request = ImageRequest.Builder(context).data(url).allowHardware(false).configure().build()
            val first = onMain { loader.execute(request) }
            val kept = cache.openSnapshot(url)?.also { it.close() } != null
            onMain { loader.execute(request) }
            val failure = (first as? ErrorResult)?.throwable?.javaClass?.simpleName ?: "shown"
            cache.remove(url)
            "$name: $failure, ${if (kept) "kept" else "evicted"}, $downloads download(s)"
        }.also { loader.shutdown() }
    }

    private fun truncatedImages(): List<Pair<String, ByteArray>> {
        val noise = Random(1)
        val picture = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            for (x in 0 until width) for (y in 0 until height) setPixel(x, y, noise.nextInt() or (0xFF shl 24))
        }
        val encoded = listOf(
            "jpg" to Bitmap.CompressFormat.JPEG,
            "png" to Bitmap.CompressFormat.PNG,
            "webp" to Bitmap.CompressFormat.WEBP_LOSSY,
        ).map { (name, format) -> name to ByteArrayOutputStream().also { picture.compress(format, 90, it) }.toByteArray() }
        val gif = "gif" to Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7")
        return (encoded + gif).flatMap { (format, bytes) ->
            listOf("header.$format" to bytes.copyOf(20), "half.$format" to bytes.copyOf(bytes.size / 2))
        }
    }

    private fun <T> onMain(block: suspend () -> T): T {
        val running = CoroutineScope(Dispatchers.IO).async { block() }
        val deadline = System.nanoTime() + LOAD_TIMEOUT_NS
        while (!running.isCompleted) {
            check(System.nanoTime() < deadline) { "The image loader did not finish" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
        return runBlocking { running.await() }
    }

    private fun fail(cache: DiskCache, request: ImageRequest, failure: Throwable, fetcher: (ImageRequest) -> Fetcher = { Fetcher { null } }) {
        val listener = UndecodableImageEviction.factory(cache).create(request)
        listener.fetched(request, fetcher(request), served())
        listener.onError(request, ErrorResult(null, request, failure))
    }

    private fun EventListener.fetched(request: ImageRequest, fetcher: Fetcher, result: FetchResult?) =
        fetchEnd(request, fetcher, Options(ApplicationProvider.getApplicationContext()), result)

    private fun served(): FetchResult = SourceResult(
        source = ImageSource(folder.newFile().toOkioPath(), FileSystem.SYSTEM),
        mimeType = null,
        dataSource = DataSource.DISK,
    )

    private fun uncached(): FetchResult = SourceResult(
        source = ImageSource(Buffer(), ApplicationProvider.getApplicationContext<Application>()),
        mimeType = null,
        dataSource = DataSource.NETWORK,
    )

    private class DiscardingFetch(private val discard: () -> Unit) : Fetcher, UndecodableFetch {
        override suspend fun fetch(): FetchResult? = null

        override fun discardUndecodable() = discard()
    }

    private fun uriRequest(url: String) = ImageRequest.Builder(ApplicationProvider.getApplicationContext()).data(Uri.parse(url)).build()

    private fun request(url: String) = ImageRequest.Builder(ApplicationProvider.getApplicationContext()).data(url).build()
}

private const val TWO_FRAME_WEBP =
    "UklGRoQAAABXRUJQVlA4WAoAAAACAAAAAQAAAQAAQU5JTQYAAAD/////AABBTk1GKAAAAAAAAAAAAAEAAAEAAHgAAAJWUDhMDwAAAC8BQAAABxD9j/4HIqL/AQBBTk1GKAAAAAAAAAAAAAEAAAEAAHgAAABWUDhMDwAAAC8BQAAABxDR//4HIqL/AQA="
private const val SEQUENCES = 300
private const val STEPS = 40
private const val LOAD_TIMEOUT_NS = 20_000_000_000L

internal fun decodeFailure(error: Int): Throwable =
    ImageDecoder.DecodeException::class.java
        .getDeclaredConstructor(Int::class.javaPrimitiveType, Throwable::class.java, ImageDecoder.Source::class.java)
        .apply { isAccessible = true }
        .newInstance(error, null, null)
