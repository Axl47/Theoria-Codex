@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.net.Uri
import androidx.media3.datasource.DataSpec
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VideoHttpDataSourceTest {
    private val origin = StalledOrigin()

    @After fun stopOrigin() = origin.close()

    @Test fun `interrupting before or after callback delivery closes each unclaimed response (ADR 0270)`() {
        val opens = InterruptedVideoOpens()
        opens.interrupt(origin.url, publishFirst = true)
        StalledOrigin().use { opens.interrupt(it.url, publishFirst = false) }
    }

    @Test fun `closing a half-read response drops its connection without waiting to drain it`() {
        val ends = CopyOnWriteArrayList<String>()
        val listener = object : EventListener() {
            override fun canceled(call: Call) { ends += "cancelled" }
            override fun connectionReleased(call: Call, connection: Connection) { ends += "released" }
        }
        val source = AbandoningHttpDataSourceFactory(videoHttpClient(OkHttpClient(), listener)).createDataSource()
        source.open(DataSpec(Uri.parse(origin.url)))
        source.read(ByteArray(SENT_BYTES), 0, SENT_BYTES)

        source.close()

        assertEquals("a call released before it is cancelled is drained first", listOf("cancelled", "released"), ends)
        assertTrue("the origin saw its connection end", origin.disconnected.await(10, TimeUnit.SECONDS))
    }

    @Test fun `a custom site's video sends the agent its images do, once, with its other headers`() {
        val siteHeaders = mapOf("Referer" to "https://booru.example/", "User-Agent" to "SiteAgent/2")
        val source = AbandoningHttpDataSourceFactory(videoHttpClient()).createDataSource()
        source.open(DataSpec.Builder().setUri(origin.url).setHttpRequestHeaders(siteHeaders).build())
        source.close()

        val headers = origin.requestHeaders.single()
        assertEquals(listOf("SiteAgent/2"), headers.valuesOf("user-agent"))
        assertEquals(listOf("https://booru.example/"), headers.valuesOf("referer"))
        assertEquals(listOf("identity"), headers.valuesOf("accept-encoding"))
    }

    private fun List<Pair<String, String>>.valuesOf(name: String) = filter { it.first == name }.map { it.second }
}

private const val SENT_BYTES = 1024

private class StalledOrigin : AutoCloseable {
    private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${server.localPort}/video.mp4"
    val requestHeaders = CopyOnWriteArrayList<List<Pair<String, String>>>()
    val disconnected = CountDownLatch(1)

    private val worker = thread(isDaemon = true) {
        runCatching {
            server.accept().use { socket ->
                val input = socket.getInputStream().bufferedReader()
                val headers = generateSequence { input.readLine() }.drop(1).takeWhile { it.isNotEmpty() }
                    .map { line -> line.substringBefore(':').trim().lowercase() to line.substringAfter(':').trim() }
                    .toList()
                requestHeaders += headers
                val output = socket.getOutputStream()
                output.write("HTTP/1.1 200 OK\r\nContent-Length: ${1 shl 20}\r\n\r\n".toByteArray())
                output.write(ByteArray(SENT_BYTES))
                output.flush()
                runCatching { while (socket.getInputStream().read() >= 0) Unit }
            }
        }
        disconnected.countDown()
    }

    override fun close() {
        server.close()
        worker.join(1_000)
    }
}
