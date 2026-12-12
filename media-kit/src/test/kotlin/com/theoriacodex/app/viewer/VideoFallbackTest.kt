@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VideoFallbackTest {
    private val app = RuntimeEnvironment.getApplication()
    private val cache = SimpleCache(
        File(app.cacheDir, "fallback-${System.nanoTime()}"), NoOpCacheEvictor(), StandaloneDatabaseProvider(app),
    )
    private val spec = DataSpec.Builder().setUri("https://example.test/clip.mp4").setKey("clip").build()
    private val requests = mutableListOf<Request>()

    @After fun release() = cache.release()

    @Test
    fun `capped responses use their own end even when the stated total changes (ADR 0273)`() {
        val source = source {
            when (requests.size) {
                1 -> partial("ab", "bytes 0-1/6")
                2 -> partial("cd", "bytes 2-3/10")
                3 -> partial("efgh", "bytes 4-7/8")
                4 -> ok("").code(416).header("Content-Range", "bytes */8")
                else -> error("Repeated the EOF request")
            }
        }
        assertEquals("abcdefgh", source.fetch())
        assertEquals(10L, ContentMetadata.getContentLength(cache.getContentMetadata("clip")))
    }

    @Test
    fun `a terminal 416 without a usable size stops unknown totals without inventing a length (ADR 0273)`() {
        val source = source {
            if (requests.size == 1) partial("abcd", "bytes 0-3/*") else ok("").code(416)
        }
        assertEquals("abcd", source.fetch())
        assertEquals(UNKNOWN_SIZE, ContentMetadata.getContentLength(cache.getContentMetadata("clip")))
    }

    @Test
    fun `a clean chunked 200 overrides an extraneous length and completes the cache (ADR 0273)`() {
        val source = source(bounded = false) { ok().header("Content-Length", "99").header("Transfer-Encoding", "chunked") }
        assertEquals("abcdefgh", source.fetch())
        assertEquals(8L, ContentMetadata.getContentLength(cache.getContentMetadata("clip")))
        assertEquals("abcdefgh", source.fetch())
        assertEquals(1, requests.size)
    }

    @Test
    fun `untrusted whole responses play through the uncached reader (ADR 0273)`() {
        val source = source { ok().header("Content-Encoding", "unexpected") }
        assertEquals("abcdefgh", source.fetch())
        assertEquals(0L, cache.getCachedBytes("clip", 0L, 8))
        assertEquals(null, requests.last().header("Range"))
    }

    @Test
    fun `after a shifted range the next cache gap asks for a whole file directly (ADR 0273)`() {
        val source = source {
            if (requests.last().header("Range") == null) ok() else partial("xxxx", "bytes 1-4/8")
        }
        assertEquals("abcdefgh", source.fetch())
        assertEquals(listOf("bytes=0-3", null, null), requests.map { it.header("Range") })
    }

    @Test
    fun `a shifted Viewer seek reads only through the requested byte of the whole response (ADR 0273)`() {
        val body = Buffer().writeUtf8("abcdefgh")
        val source = source(bounded = false) {
            if (requests.last().header("Range") != null) partial("xxxx", "bytes 3-6/8") else ok().body(body.asResponseBody())
        }
        try {
            source.open(spec.subrange(2))
            val one = ByteArray(1)
            assertEquals(1, source.read(one, 0, 1))
            assertEquals("c", one.decodeToString())
            assertEquals(5L, body.size)
        } finally {
            source.close()
        }
        assertEquals(listOf("bytes=2-", null), requests.map { it.header("Range") })
    }

    private fun source(bounded: Boolean = true, response: () -> Response.Builder): DataSource {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            response().request(chain.request()).protocol(Protocol.HTTP_1_1).message("test").build()
        }.build()
        val source = videoCacheDataSourceFactory(
            cache, VideoChunkSource.Factory { ProgressiveVideoHttp(client) }, lockChunkBytes = 4L.takeIf { bounded },
        ).createDataSource()
        return OpenFallbackDataSource(source, AbandoningHttpDataSourceFactory(client))
    }

    private fun ok(body: String = "abcdefgh") = Response.Builder().code(200)
        .header("Content-Length", body.length.toString()).body(Buffer().writeUtf8(body).asResponseBody())

    private fun partial(body: String = "abcd", range: String = "bytes 0-3/8") =
        ok(body).code(206).header("Content-Range", range)

    private fun DataSource.fetch(offset: Long = 0): String = try {
        open(spec.subrange(offset))
        DataSourceUtil.readToEnd(this).decodeToString()
    } finally {
        close()
    }
}
