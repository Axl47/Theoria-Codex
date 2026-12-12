package com.theoriacodex.app.viewer

import android.os.SystemClock
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

internal enum class VideoHost(val compareCache: Boolean = true) {
    CAPPED, IGNORED, SHIFTED, CHANGED(false), UNTAGGED, ROTATING(false), DISAPPEARING(false), NONE_ENCODING,
}

internal class BenchMediaServer(
    private val root: File,
    bytesPerSecond: Long,
    private val ttfbMs: Long,
    private val connectMs: Long = 0L,
    private val connectionBytesPerSecond: Long = 0L,
    private val ranges: Boolean = true,
    holdUntilReleased: Boolean = false,
    val videoHost: VideoHost? = null,
    private val etags: Boolean = true,
    private val largeClips: Boolean = false,
    private val bodyHoldMs: Long = 0L,
) : AutoCloseable {
    private val held = CountDownLatch(if (holdUntilReleased) 1 else 0)
    private val server = ServerSocket(0, BACKLOG, InetAddress.getByName("127.0.0.1"))
    private val bucket = TokenBucket(bytesPerSecond)
    private val connections = AtomicLong()
    private val affected = ConcurrentHashMap.newKeySet<String>()
    val affectedCards get() = affected.size
    private val responses = ConcurrentHashMap<String, CopyOnWriteArrayList<Response>>()
    private val workers = Executors.newCachedThreadPool()
    private val acceptor = thread(name = "media-bench-accept", isDaemon = true) {
        while (!server.isClosed) {
            val socket = try {
                server.accept()
            } catch (_: SocketException) {
                break
            }
            workers.execute { serve(socket) }
        }
    }

    val baseUrl = "http://127.0.0.1:${server.localPort}"

    fun reset() {
        responses.clear()
        connections.set(0)
    }

    fun release() = held.countDown()

    fun connectionCount(): Long = connections.get()

    fun firstResponseAt(): Long? = responses.values.flatten().minOfOrNull { it.openedAtMs }

    fun timeline(path: String, sinceMs: Long): JSONArray = JSONArray().apply {
        responses[path].orEmpty().filter { it.openedAtMs >= sinceMs }.forEach { response ->
            put(JSONObject().put("at", response.openedAtMs - sinceMs).put("offset", response.start)
                .put("bytes", response.sent.get()).put("endedAt", response.endedAtMs.let { if (it < 0) -1 else it - sinceMs }))
        }
    }

    fun timelines(sinceMs: Long): JSONObject = JSONObject().apply {
        responses.keys.sorted().forEach { path -> put(path, timeline(path, sinceMs)) }
    }

    fun snapshot(): JSONObject = JSONObject().apply {
        responses.forEach { (path, list) ->
            val sent = list.sumOf { it.sent.get() }
            val unique = unionLength(list.map { it.start to it.start + it.sent.get() })
            put(path, JSONObject()
                .put("requests", list.size)
                .put("notModified", list.count { it.notModified })
                .put("bytes", sent)
                .put("uniqueBytes", unique)
                .put("duplicateBytes", sent - unique))
        }
    }

    override fun close() {
        server.close()
        workers.shutdownNow()
        acceptor.join(CLOSE_TIMEOUT_MS)
    }

    private fun serve(socket: Socket) {
        socket.use {
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            val connectionBucket = connectionBytesPerSecond.takeIf { it > 0 }?.let(::TokenBucket)
            try {
                connections.incrementAndGet()
                if (connectMs > 0) Thread.sleep(connectMs)
                while (true) {
                    val request = readRequest(input) ?: return
                    if (!respond(request, output, connectionBucket)) return
                }
            } catch (_: IOException) {
            } catch (_: InterruptedException) {
            }
        }
    }

    private fun respond(request: Request, output: OutputStream, connectionBucket: TokenBucket?): Boolean {
        val path = request.target.substringBefore('?')
        val keepAlive = !request.headers["connection"].equals("close", ignoreCase = true)
        val requested = request.headers["range"]?.takeIf { ranges }
        if (videoHost == VideoHost.CHANGED && requested != null && !requested.startsWith("bytes=0-")) affected += path
        val changed = videoHost == VideoHost.CHANGED && path in affected
        val file = File(root, if (changed) "clip_7.mp4" else fixtureName(path)).canonicalFile
        Thread.sleep(ttfbMs)
        held.await()
        if (!file.path.startsWith(root.canonicalPath) || !file.isFile) {
            output.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
            output.flush()
            return keepAlive
        }
        val size = file.length()
        val etag = responseTag(path, file)
        if (etag != null && request.headers["if-none-match"] == etag) {
            responses.getOrPut(path) { CopyOnWriteArrayList() } += Response(0L, notModified = true)
            output.write("HTTP/1.1 304 Not Modified\r\nETag: $etag\r\nContent-Length: 0\r\n\r\n".toByteArray())
            output.flush()
            return keepAlive
        }
        val range = requested?.let { parseRange(it, size) }?.let { serveRange(path, it, size) }
        val start = range?.first ?: 0L
        val end = range?.second ?: (size - 1)
        val length = end - start + 1
        val status = if (range != null) "206 Partial Content" else "200 OK"
        val header = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: ${contentType(file.name)}\r\n")
            append("Content-Length: $length\r\n")
            if (ranges) append("Accept-Ranges: bytes\r\n")
            if (etag != null) append("ETag: $etag\r\n")
            if (videoHost != VideoHost.UNTAGGED) append("Last-Modified: ${httpDate(file.lastModified())}\r\n")
            if (videoHost == VideoHost.NONE_ENCODING) append("Content-Encoding: none\r\n")
            if (range != null) append("Content-Range: bytes $start-$end/$size\r\n")
            append("\r\n")
        }
        output.write(header.toByteArray())
        val response = Response(start).also { responses.getOrPut(path) { CopyOnWriteArrayList() } += it }
        if (request.method.equals("HEAD", ignoreCase = true)) {
            output.flush()
            response.endedAtMs = SystemClock.elapsedRealtime()
            return keepAlive
        }
        try {
            if (bodyHoldMs > 0) {
                output.flush()
                Thread.sleep(bodyHoldMs)
            }
            RandomAccessFile(file, "r").use { handle ->
                handle.seek(start)
                val buffer = ByteArray(CHUNK_BYTES)
                var remaining = length
                while (remaining > 0) {
                    val read = handle.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (read < 0) break
                    connectionBucket?.take(read)
                    bucket.take(read)
                    output.write(buffer, 0, read)
                    response.sent.addAndGet(read.toLong())
                    remaining -= read
                }
            }
            output.flush()
        } finally {
            response.endedAtMs = SystemClock.elapsedRealtime()
        }
        return keepAlive
    }

    private fun responseTag(path: String, file: File): String? {
        if (videoHost == VideoHost.UNTAGGED || videoHost == VideoHost.NONE_ENCODING) affected += path
        if (!etags || videoHost == VideoHost.UNTAGGED) return null
        val count = responses[path]?.size ?: 0
        if (count > 0 && (videoHost == VideoHost.ROTATING || videoHost == VideoHost.DISAPPEARING)) affected += path
        if (videoHost == VideoHost.DISAPPEARING && count > 0) return null
        val suffix = if (videoHost == VideoHost.ROTATING) "-$count" else ""
        return "\"${file.length()}-${file.lastModified()}$suffix\""
    }

    private fun fixtureName(path: String): String {
        val name = path.removePrefix("/")
        if (!largeClips) return name
        val index = name.removePrefix("clip_").removeSuffix(".mp4").toIntOrNull() ?: return name
        return "long_${(index - 1) % LONG_FIXTURES + 1}.mp4"
    }

    private fun serveRange(path: String, requested: Pair<Long, Long>, size: Long): Pair<Long, Long>? {
        val (first, last) = requested
        val range = when (videoHost) {
            VideoHost.CAPPED -> first to minOf(first + CAP_BYTES - 1L, last)
            VideoHost.IGNORED -> null
            VideoHost.SHIFTED -> first + 1L to minOf(last + 1L, size - 1L)
            else -> requested
        }
        if (range != requested) affected += path
        return range
    }

    private class Request(val method: String, val target: String, val headers: Map<String, String>)

    private class Response(val start: Long, val notModified: Boolean = false) {
        val sent = AtomicLong()
        val openedAtMs = SystemClock.elapsedRealtime()
        @Volatile var endedAtMs = -1L
    }

    private class TokenBucket(private val bytesPerSecond: Long) {
        private val capacity = maxOf(CHUNK_BYTES * 4L, bytesPerSecond / BURST_DIVISOR)
        private var tokens = capacity.toDouble()
        private var updatedNs = System.nanoTime()

        fun take(count: Int) {
            while (true) {
                val waitMs = synchronized(this) {
                    val now = System.nanoTime()
                    tokens = minOf(capacity.toDouble(), tokens + (now - updatedNs) / 1e9 * bytesPerSecond)
                    updatedNs = now
                    if (tokens >= count) {
                        tokens -= count
                        return
                    }
                    ((count - tokens) * 1_000 / bytesPerSecond).toLong().coerceIn(1L, MAX_WAIT_MS)
                }
                Thread.sleep(waitMs)
            }
        }
    }

    companion object {
        private const val LONG_FIXTURES = 3
        private const val CAP_BYTES = 256 * 1024L

        fun fromArguments(
            root: File,
            arguments: android.os.Bundle,
            extraTtfbMs: Long = 0L,
            videoHost: VideoHost? = null,
        ): BenchMediaServer {
            val conditions = BenchConditions.of(arguments)
            return BenchMediaServer(
                root = root,
                bytesPerSecond = (conditions.rateMbps * BITS_TO_BYTES).toLong(),
                ttfbMs = conditions.ttfbMs + extraTtfbMs,
                connectMs = conditions.connectMs,
                connectionBytesPerSecond = (conditions.connectionMbps * BITS_TO_BYTES).toLong(),
                ranges = conditions.ranges,
                videoHost = videoHost,
                etags = conditions.etags,
                largeClips = conditions.largeClips,
                bodyHoldMs = conditions.bodyHoldMs,
            )
        }

        private const val BITS_TO_BYTES = 1_000_000 / 8.0
        private const val BACKLOG = 64
        private const val CHUNK_BYTES = 16 * 1024
        private const val BURST_DIVISOR = 20L
        private const val MAX_WAIT_MS = 50L
        private const val CLOSE_TIMEOUT_MS = 5_000L

        private fun readRequest(input: InputStream): Request? {
            val requestLine = readLine(input) ?: return null
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLine(input) ?: return null
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
            val parts = requestLine.split(' ')
            return Request(parts.getOrElse(0) { "GET" }, parts.getOrElse(1) { "/" }, headers)
        }

        private fun readLine(input: InputStream): String? {
            val line = StringBuilder()
            while (true) {
                val byte = input.read()
                if (byte < 0) return if (line.isEmpty()) null else line.toString()
                if (byte == '\n'.code) return line.toString().trimEnd('\r')
                line.append(byte.toChar())
            }
        }

        private fun parseRange(header: String, size: Long): Pair<Long, Long>? {
            val spec = header.removePrefix("bytes=").takeIf { it != header } ?: return null
            val (first, last) = spec.split('-', limit = 2).let { it[0].trim() to it.getOrElse(1) { "" }.trim() }
            val range = when {
                first.isNotEmpty() -> first.toLong() to (last.toLongOrNull() ?: (size - 1)).coerceAtMost(size - 1)
                last.isNotEmpty() -> (size - last.toLong()).coerceAtLeast(0L) to size - 1
                else -> return null
            }
            return range.takeIf { it.first <= it.second }
        }

        private fun unionLength(intervals: List<Pair<Long, Long>>): Long {
            var total = 0L
            var currentStart = -1L
            var currentEnd = -1L
            intervals.filter { it.second > it.first }.sortedBy { it.first }.forEach { (start, end) ->
                if (start > currentEnd) {
                    if (currentEnd > currentStart) total += currentEnd - currentStart
                    currentStart = start
                    currentEnd = end
                } else {
                    currentEnd = maxOf(currentEnd, end)
                }
            }
            if (currentEnd > currentStart) total += currentEnd - currentStart
            return total
        }

        private fun contentType(name: String): String = when (name.substringAfterLast('.').lowercase()) {
            "mp4" -> "video/mp4"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "m3u8" -> "application/vnd.apple.mpegurl"
            "ts" -> "video/mp2t"
            else -> "application/octet-stream"
        }

        private fun httpDate(epochMs: Long): String = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("GMT") }
            .format(Date(epochMs))
    }
}

internal data class BenchConditions(
    val rateMbps: Double,
    val ttfbMs: Long,
    val connectMs: Long,
    val connectionMbps: Double,
    val ranges: Boolean,
    val etags: Boolean,
    val largeClips: Boolean,
    val bodyHoldMs: Long,
) {
    fun toJson(): JSONObject = JSONObject().put("rateMbps", rateMbps).put("ttfbMs", ttfbMs)
        .put("connectMs", connectMs).put("connectionMbps", connectionMbps).put("ranges", ranges)
        .put("etags", etags).put("largeClips", largeClips).put("bodyHoldMs", bodyHoldMs)

    companion object {
        fun of(arguments: android.os.Bundle) = BenchConditions(
            rateMbps = arguments.getString("mediaBenchRateMbps")?.toDouble() ?: DEFAULT_RATE_MBPS,
            ttfbMs = arguments.getString("mediaBenchTtfbMs")?.toLong() ?: DEFAULT_TTFB_MS,
            connectMs = arguments.getString("mediaBenchConnectMs")?.toLong() ?: 0L,
            connectionMbps = arguments.getString("mediaBenchConnectionMbps")?.toDouble() ?: 0.0,
            ranges = arguments.getString("mediaBenchRanges") != "false",
            etags = arguments.getString("mediaBenchETag") != "false",
            largeClips = arguments.getString("mediaBenchLargeClips") == "true",
            bodyHoldMs = arguments.getString("mediaBenchBodyHoldMs")?.toLong() ?: 0L,
        )

        private const val DEFAULT_RATE_MBPS = 16.0
        private const val DEFAULT_TTFB_MS = 100L
    }
}
