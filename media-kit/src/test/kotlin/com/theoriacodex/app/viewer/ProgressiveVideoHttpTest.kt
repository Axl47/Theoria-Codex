@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import java.io.EOFException
import java.io.IOException
import okhttp3.Headers.Companion.headersOf
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ProgressiveVideoHttpTest {
    private val request = DataSpec.Builder().setUri("https://example.test/video.mp4").setPosition(4).setLength(4).build()

    @Test
    fun `partial ranges must agree with the request and framing (ADR 0273)`() {
        val range = "Content-Range"
        val correct = "bytes 4-7/10"
        for (headers in listOf(
            headersOf(range, "bytes 5-8/10"),
            headersOf(range, "bytes 4-8/10"),
            headersOf(range, "bytes 4-3/10"),
            headersOf(range, "bytes 4-7/7"),
            headersOf(range, "bytes 4-7/unknown"),
            headersOf(range, correct, range, correct),
            headersOf(range, correct, "Content-Length", "3"),
            headersOf(range, correct, "Content-Length", "4,5"),
            headersOf(range, correct, "Content-Encoding", "gzip"),
        )) {
            assertThrows(headers.toString(), IOException::class.java) { videoRange(request, 206, headers) }
        }
    }

    @Test
    fun `a partial head with neither a validator nor a total cannot be reused (ADR 0273)`() {
        val range = headersOf("Content-Range", "bytes 0-3/*")
        val spec = request.buildUpon().setPosition(0).build()
        for (headers in listOf(range, range.newBuilder().add("ETag", "W/\"v1\"").build())) {
            val response = videoRange(spec, 206, headers)
            assertFalse(response.reusable)
            assertEquals(UNKNOWN_SIZE, response.total)
        }
    }

    @Test
    fun `a sufficiently old modification date validates an otherwise untagged range (ADR 0273)`() {
        val modified = "Sun, 06 Nov 1994 08:49:37 GMT"
        val headers = headersOf("Content-Range", "bytes 4-7/10", "Last-Modified", modified, "ETag", "W/\"v1\"")
        fun validator(sent: String) = videoRange(request, 206, headers.newBuilder().add("Date", sent).build()).validator
        assertEquals(null, validator("Sun, 06 Nov 1994 08:50:36 GMT"))
        assertEquals(modified, validator("Sun, 06 Nov 1994 08:50:37 GMT"))
    }

    @Test
    fun `none encoding denotes unencoded video (ADR 0273)`() {
        val headers = headersOf("Content-Range", "bytes 4-7/10", "Content-Encoding", "none")
        assertEquals(4L, videoRange(request, 206, headers).length)
    }

    @Test
    fun `a chunked body must deliver exactly its declared interval (ADR 0273)`() {
        for (bytes in listOf("abc", "abcde")) {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(206).message("Partial Content")
                    .header("Transfer-Encoding", "chunked").header("Content-Range", "bytes 4-7/10")
                    .body(Buffer().writeUtf8(bytes).asResponseBody()).build()
            }.build()
            val source = ProgressiveVideoHttp(client)
            try {
                source.open(request)
                val expected = if (bytes.length < 4) EOFException::class.java else IOException::class.java
                assertThrows(expected) { DataSourceUtil.readToEnd(source) }
            } finally {
                source.close()
            }
        }
    }
}
