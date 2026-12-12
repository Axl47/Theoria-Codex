package com.theoriacodex.app.viewer

import android.content.res.AssetManager
import java.io.BufferedReader
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

private const val CONNECTION_TIMEOUT_MS = 5_000

val STREAM_FIXTURE_HEADERS = mapOf("X-Fixture-Token" to "episode-secret")

sealed interface FixtureRoute {
    class Body(val bytes: ByteArray, val contentType: String? = null) : FixtureRoute
    class NoRanges(val bytes: ByteArray, val contentType: String? = null) : FixtureRoute
    class Gated(val bytes: ByteArray, val gate: CountDownLatch) : FixtureRoute
    class GatedTail(
        val bytes: ByteArray,
        val prefixBytes: Int,
        val prefixSent: CountDownLatch,
        val tailGate: CountDownLatch,
    ) : FixtureRoute
    class ShortPartial(val bytes: ByteArray, val sliceBytes: Int) : FixtureRoute
    class CompressedPartial(val bytes: ByteArray) : FixtureRoute
    class Trickled(val bytes: ByteArray, val stepBytes: Int) : FixtureRoute
    class UnknownTotalFirstRange(val bytes: ByteArray, val sliceBytes: Int) : FixtureRoute {
        val served = AtomicInteger()
    }
    class Redirect(val location: String) : FixtureRoute
    class HeadRangesOnly(val bytes: ByteArray, val tail: TailAnswer = TailAnswer.WHOLE_FILE) : FixtureRoute
    data object Stall : FixtureRoute
    class StallAfter(val bytes: ByteArray, val servedBytes: Int) : FixtureRoute
    class FailFirst(val bytes: ByteArray) : FixtureRoute {
        val failed = AtomicInteger()
    }
    class StallFirstTail(val bytes: ByteArray, val servedBytes: Int) : FixtureRoute {
        val stalled = AtomicInteger()
    }

    enum class TailAnswer { WHOLE_FILE, HEAD_BYTES, WRONG_TOTAL, STALL }
}

fun streamFixtureRoutes(assets: AssetManager): Map<String, FixtureRoute> {
    val files = requireNotNull(assets.list("stream-fixture")).associate { name ->
        "/hls/$name" to FixtureRoute.Body(assets.open("stream-fixture/$name").use { it.readBytes() })
    }
    return files + mapOf(
        "/episode" to FixtureRoute.Redirect("/hls/master.m3u8"),
        "/hls/audio" to files.getValue("/hls/audio.m3u8"),
        "/subtitles/en.vtt" to files.getValue("/hls/subtitles.vtt"),
        "/subtitles/signs.vtt" to files.getValue("/hls/subtitles-ass"),
    )
}

class StreamFixtureServer(
    private val routes: Map<String, FixtureRoute>,
    private val keepAlive: Boolean = false,
    private val acceptDelayMs: Long = 0L,
) : Closeable {
    data class Request(val path: String, val authorised: Boolean)

    val requests = CopyOnWriteArrayList<Request>()
    val ranges = CopyOnWriteArrayList<String?>()
    val connections = AtomicInteger()
    private val socket = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
    val base = "http://127.0.0.1:${socket.localPort}"

    init {
        thread(isDaemon = true, name = "StreamFixtureServer") {
            while (!socket.isClosed) {
                val connection = runCatching { socket.accept() }.getOrNull() ?: break
                connection.soTimeout = CONNECTION_TIMEOUT_MS
                connections.incrementAndGet()
                thread(isDaemon = true) {
                    try {
                        Thread.sleep(acceptDelayMs)
                        connection.use { client ->
                            val input = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                            while (answer(client, input) && keepAlive) Unit
                        }
                    } catch (expected: IOException) {
                    }
                }
            }
        }
    }

    fun paths(): List<String> = requests.map { it.path }

    private fun answer(connection: Socket, input: BufferedReader): Boolean {
        val target = input.readLine()?.split(' ')?.getOrNull(1) ?: return false
        val headers = generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }
            .associate { line -> line.substringBefore(':').trim().lowercase() to line.substringAfter(':').trim() }
        val path = target.substringBefore('?')
        val authorised = STREAM_FIXTURE_HEADERS.all { (name, value) -> headers[name.lowercase()] == value }
        ranges += headers["range"]
        requests += Request(path, authorised)
        val output = connection.getOutputStream()
        fun respond(status: String, extra: String = "", body: ByteArray = ByteArray(0)) {
            val connectionHeader = if (keepAlive) "" else "Connection: close\r\n"
            output.write("HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\n$connectionHeader$extra\r\n".toByteArray())
            output.write(body)
            output.flush()
        }
        when (val route = routes[path].takeIf { authorised }) {
            null -> respond(if (authorised) "404 Not Found" else "403 Forbidden")
            is FixtureRoute.Redirect -> respond("302 Found", "Location: ${route.location}\r\n")
            FixtureRoute.Stall -> {
                Thread.sleep(CONNECTION_TIMEOUT_MS.toLong())
                return false
            }
            is FixtureRoute.HeadRangesOnly -> {
                val range = headers["range"]?.removePrefix("bytes=")?.split('-')
                val end = range?.getOrNull(1)?.toIntOrNull()?.plus(1)?.coerceAtMost(route.bytes.size)
                val start = range?.getOrNull(0)?.toIntOrNull()
                val size = route.bytes.size
                if (start != 0 && route.tail == FixtureRoute.TailAnswer.STALL) {
                    Thread.sleep(CONNECTION_TIMEOUT_MS.toLong())
                    return false
                }
                if (start != null && end != null && (start == 0 || route.tail != FixtureRoute.TailAnswer.WHOLE_FILE)) {
                    val length = end - start
                    if (start != 0 && route.tail == FixtureRoute.TailAnswer.WRONG_TOTAL) {
                        respond("206 Partial Content", "Content-Range: bytes $start-${end - 1}/${size * 2}\r\n", route.bytes.copyOfRange(start, end))
                    } else {
                        respond("206 Partial Content", "Content-Range: bytes 0-${length - 1}/$size\r\n", route.bytes.copyOf(length))
                    }
                } else {
                    respond("200 OK", body = route.bytes)
                }
            }
            is FixtureRoute.Body -> serveRange(route.bytes, headers["range"], ::respond, route.contentType)
            is FixtureRoute.NoRanges -> respond("200 OK", route.contentType?.let { "Content-Type: $it\r\n" }.orEmpty(), route.bytes)
            is FixtureRoute.Gated -> {
                if (!route.gate.await(CONNECTION_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)) return false
                serveRange(route.bytes, headers["range"], ::respond)
            }
            is FixtureRoute.GatedTail -> {
                val range = headers["range"]?.removePrefix("bytes=")?.split('-')
                val start = range?.getOrNull(0)?.toIntOrNull() ?: 0
                val end = range?.getOrNull(1)?.toIntOrNull()?.plus(1)?.coerceAtMost(route.bytes.size) ?: route.bytes.size
                val length = end - start
                val prefix = minOf(route.prefixBytes, length)
                val connectionHeader = if (keepAlive) "" else "Connection: close\r\n"
                output.write(
                    ("HTTP/1.1 206 Partial Content\r\nContent-Length: $length\r\n$connectionHeader" +
                        "Content-Range: bytes $start-${end - 1}/${route.bytes.size}\r\n\r\n").toByteArray(),
                )
                output.write(route.bytes, start, prefix)
                output.flush()
                route.prefixSent.countDown()
                if (!route.tailGate.await(CONNECTION_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)) return false
                output.write(route.bytes, start + prefix, length - prefix)
                output.flush()
            }
            is FixtureRoute.ShortPartial -> {
                val range = headers["range"]?.removePrefix("bytes=")?.split('-')
                val start = range?.getOrNull(0)?.toIntOrNull() ?: 0
                val end = minOf(start + route.sliceBytes, route.bytes.size)
                val body = route.bytes.copyOfRange(start, end)
                respond("206 Partial Content", "Content-Range: bytes $start-${end - 1}/${route.bytes.size}\r\n", body)
            }
            is FixtureRoute.CompressedPartial -> {
                val range = headers["range"]?.removePrefix("bytes=")?.split('-')
                val start = range?.getOrNull(0)?.toIntOrNull() ?: 0
                val end = range?.getOrNull(1)?.toIntOrNull()?.plus(1)?.coerceAtMost(route.bytes.size) ?: route.bytes.size
                val body = route.bytes.copyOfRange(start, end)
                respond(
                    "206 Partial Content",
                    "Content-Encoding: gzip\r\nContent-Range: bytes $start-${end - 1}/${route.bytes.size}\r\n",
                    body,
                )
            }
            is FixtureRoute.Trickled -> {
                val range = headers["range"]?.removePrefix("bytes=")?.split('-')
                val start = range?.getOrNull(0)?.toIntOrNull() ?: 0
                val end = range?.getOrNull(1)?.toIntOrNull()?.plus(1)?.coerceAtMost(route.bytes.size) ?: route.bytes.size
                val length = end - start
                output.write(
                    "HTTP/1.1 206 Partial Content\r\nContent-Length: $length\r\nContent-Range: bytes $start-${end - 1}/${route.bytes.size}\r\n\r\n"
                        .toByteArray(),
                )
                var pos = start
                while (pos < end) {
                    val take = minOf(route.stepBytes, end - pos)
                    output.write(route.bytes, pos, take)
                    output.flush()
                    pos += take
                }
            }
            is FixtureRoute.UnknownTotalFirstRange -> {
                if (route.served.getAndIncrement() == 0) {
                    val take = minOf(route.sliceBytes, route.bytes.size)
                    respond("206 Partial Content", "Content-Range: bytes 0-${take - 1}/*\r\n", route.bytes.copyOf(take))
                } else {
                    serveRange(route.bytes, headers["range"], ::respond)
                }
            }
            is FixtureRoute.FailFirst -> if (route.failed.getAndIncrement() == 0) {
                respond("503 Service Unavailable")
            } else {
                serveRange(route.bytes, headers["range"], ::respond)
            }
            is FixtureRoute.StallFirstTail -> {
                val range = headers["range"]?.removePrefix("bytes=")?.split('-')
                val start = range?.getOrNull(0)?.toIntOrNull() ?: 0
                if (start == 0 || route.stalled.getAndIncrement() > 0) {
                    serveRange(route.bytes, headers["range"], ::respond)
                } else {
                    val end = range?.getOrNull(1)?.toIntOrNull()?.plus(1)?.coerceAtMost(route.bytes.size) ?: route.bytes.size
                    output.write("HTTP/1.1 206 Partial Content\r\nContent-Length: ${end - start}\r\n".toByteArray())
                    output.write("Content-Range: bytes $start-${end - 1}/${route.bytes.size}\r\n\r\n".toByteArray())
                    output.write(route.bytes, start, route.servedBytes)
                    output.flush()
                    Thread.sleep(CONNECTION_TIMEOUT_MS.toLong())
                    return false
                }
            }
            is FixtureRoute.StallAfter -> {
                if (headers["range"]?.startsWith("bytes=0-") != true) {
                    serveRange(route.bytes, headers["range"], ::respond)
                } else {
                    val end = headers.getValue("range").substringAfter('-').toIntOrNull()?.plus(1)?.coerceAtMost(route.bytes.size) ?: route.bytes.size
                    val connectionHeader = if (keepAlive) "" else "Connection: close\r\n"
                    output.write("HTTP/1.1 206 Partial Content\r\nContent-Length: $end\r\n$connectionHeader".toByteArray())
                    output.write("Content-Range: bytes 0-${end - 1}/${route.bytes.size}\r\n\r\n".toByteArray())
                    output.write(route.bytes, 0, route.servedBytes)
                    output.flush()
                    Thread.sleep(CONNECTION_TIMEOUT_MS.toLong())
                    return false
                }
            }
        }
        return true
    }

    private fun serveRange(
        bytes: ByteArray,
        rangeHeader: String?,
        respond: (String, String, ByteArray) -> Unit,
        contentType: String? = null,
    ) {
        val type = contentType?.let { "Content-Type: $it\r\n" }.orEmpty()
        val range = rangeHeader?.removePrefix("bytes=")?.split('-')
        val start = range?.getOrNull(0)?.toIntOrNull() ?: 0
        val end = range?.getOrNull(1)?.toIntOrNull()?.plus(1)?.coerceAtMost(bytes.size) ?: bytes.size
        if (start >= bytes.size) return respond("416 Range Not Satisfiable", "Content-Range: bytes */${bytes.size}\r\n", ByteArray(0))
        val body = bytes.copyOfRange(start, end)
        if (range == null) {
            respond("200 OK", type, body)
        } else {
            respond("206 Partial Content", "${type}Content-Range: bytes $start-${end - 1}/${bytes.size}\r\n", body)
        }
    }

    override fun close() = socket.close()
}
