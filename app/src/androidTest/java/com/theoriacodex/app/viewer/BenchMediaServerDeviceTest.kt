package com.theoriacodex.app.viewer

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.InputStream
import java.net.Socket
import java.net.URI
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BenchMediaServerDeviceTest {
    private val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "bench-server-test").apply {
        mkdirs()
        resolve(FILE).writeBytes(ByteArray(FILE_BYTES))
    }
    private val servers = mutableListOf<BenchMediaServer>()

    @After
    fun cleanUp() {
        servers.forEach(BenchMediaServer::close)
        root.deleteRecursively()
    }

    @Test
    fun aNewConnectionWaitsOutTheConnectCostOnceAndKeepAliveRequestsSkipIt_adr_0227() {
        val server = server(linkBytesPerSecond = UNCAPPED, connectMs = CONNECT_MS)
        val uri = URI(server.baseUrl)
        Socket(uri.host, uri.port).use { socket ->
            val first = timedGet(socket)
            val second = timedGet(socket)
            assertTrue("first $first ms", first >= CONNECT_MS)
            assertTrue("second $second ms", second < CONNECT_MS)
        }
        assertEquals(1L, server.connectionCount())
    }

    @Test
    fun thePerConnectionCapLimitsEachConnectionOnItsOwnWhileTheLinkCapIsShared_adr_0227() {
        val perConnection = parallelDownloadMs(server(linkBytesPerSecond = UNCAPPED, connectionBytesPerSecond = CAP_BYTES_PER_SECOND))
        val shared = parallelDownloadMs(server(linkBytesPerSecond = CAP_BYTES_PER_SECOND))
        val oneAtCap = (FILE_BYTES - BURST_BYTES) * 1_000L / CAP_BYTES_PER_SECOND

        assertTrue("per connection $perConnection ms", perConnection in oneAtCap * 8 / 10..oneAtCap * 2)
        assertTrue("shared $shared ms, per connection $perConnection ms", shared >= perConnection * 3 / 2)
    }

    @Test
    fun headAndNotFoundPayTtfbAndKeepAliveReusesAcrossHeadAndGet() {
        val server = BenchMediaServer(root, UNCAPPED, ttfbMs = TTFB_MS, connectMs = CONNECT_MS)
        servers += server
        val uri = URI(server.baseUrl)
        Socket(uri.host, uri.port).use { socket ->
            val headNotFound = timedRequest(socket, "HEAD /missing.mp4")
            val headFile = timedRequest(socket, "HEAD /$FILE")
            val getFile = timedGet(socket)
            assertTrue("first HEAD 404 $headNotFound ms", headNotFound >= CONNECT_MS + TTFB_MS)
            assertTrue("second HEAD $headFile ms", headFile in TTFB_MS until CONNECT_MS)
            assertTrue("third GET $getFile ms", getFile in TTFB_MS until CONNECT_MS)
        }
        assertEquals(1L, server.connectionCount())
    }

    private fun server(linkBytesPerSecond: Long, connectMs: Long = 0L, connectionBytesPerSecond: Long = 0L) =
        BenchMediaServer(root, linkBytesPerSecond, ttfbMs = 0L, connectMs, connectionBytesPerSecond).also(servers::add)

    private fun parallelDownloadMs(server: BenchMediaServer): Long {
        val uri = URI(server.baseUrl)
        val started = SystemClock.elapsedRealtime()
        List(2) { thread { Socket(uri.host, uri.port).use(::timedGet) } }.forEach(Thread::join)
        return SystemClock.elapsedRealtime() - started
    }

    private fun timedRequest(socket: Socket, requestLine: String): Long {
        val started = SystemClock.elapsedRealtime()
        socket.getOutputStream().apply { write("$requestLine HTTP/1.1\r\nHost: bench\r\n\r\n".toByteArray()); flush() }
        val input = socket.getInputStream()
        generateSequence { input.readLine() }.takeWhile(String::isNotEmpty).toList()
        return SystemClock.elapsedRealtime() - started
    }

    private fun timedGet(socket: Socket): Long {
        val started = SystemClock.elapsedRealtime()
        socket.getOutputStream().apply { write("GET /$FILE HTTP/1.1\r\nHost: bench\r\n\r\n".toByteArray()); flush() }
        val input = socket.getInputStream()
        val length = generateSequence { input.readLine() }.takeWhile(String::isNotEmpty)
            .first { it.startsWith("Content-Length:", ignoreCase = true) }.substringAfter(':').trim().toInt()
        var remaining = length
        val buffer = ByteArray(BUFFER_BYTES)
        while (remaining > 0) remaining -= input.read(buffer, 0, minOf(buffer.size, remaining)).also { check(it > 0) }
        return SystemClock.elapsedRealtime() - started
    }

    private fun InputStream.readLine(): String =
        generateSequence { read().takeIf { it >= 0 } }.takeWhile { it != '\n'.code }.map(Int::toChar).joinToString("").trimEnd('\r')
}

private const val FILE = "payload.bin"
private const val FILE_BYTES = 256 * 1024
private const val BURST_BYTES = 64 * 1024
private const val CAP_BYTES_PER_SECOND = 250_000L
private const val UNCAPPED = 1_000_000_000L
private const val CONNECT_MS = 300L
private const val TTFB_MS = 80L
private const val BUFFER_BYTES = 16 * 1024
