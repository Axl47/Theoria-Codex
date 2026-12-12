package com.theoriacodex.app.viewer

import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import org.json.JSONObject

object BenchMediaServerMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val options = parseArgs(args)
        val root = File(requireNotNull(options["--root"]) { "Missing --root" })
        val rateMbps = options["--rate-mbps"]?.toDouble() ?: DEFAULT_RATE_MBPS
        val ttfbMs = options["--ttfb-ms"]?.toLong() ?: DEFAULT_TTFB_MS
        val connectMs = options["--connect-ms"]?.toLong() ?: 0L
        val connectionMbps = options["--connection-mbps"]?.toDouble() ?: 0.0
        val ranges = options["--ranges"] != "false"
        val shutdown = CountDownLatch(1)
        val media = BenchMediaServer(
            root = root,
            bytesPerSecond = (rateMbps * BITS_TO_BYTES).toLong(),
            ttfbMs = ttfbMs,
            bodyHoldMs = options["--body-hold-ms"]?.toLong() ?: 0L,
            connectMs = connectMs,
            connectionBytesPerSecond = (connectionMbps * BITS_TO_BYTES).toLong(),
            ranges = ranges,
            etags = options["--etag"] != "false",
            largeClips = options["--large-clips"] == "true",
        )
        val control = ServerSocket(0, CONTROL_BACKLOG, InetAddress.getByName("127.0.0.1"))
        println("READY ${media.baseUrl} http://127.0.0.1:${control.localPort}")
        System.out.flush()
        try {
            while (shutdown.count > 0) {
                val socket = try {
                    control.accept()
                } catch (_: SocketException) {
                    break
                }
                serveControl(socket, media, control, shutdown)
            }
        } finally {
            runCatching { control.close() }
            media.close()
        }
    }

    private fun serveControl(socket: Socket, media: BenchMediaServer, control: ServerSocket, shutdown: CountDownLatch) {
        socket.use {
            val input = BufferedInputStream(socket.getInputStream())
            val requestLine = readLine(input) ?: return
            while (true) {
                val header = readLine(input) ?: break
                if (header.isEmpty()) break
            }
            val target = requestLine.split(' ').getOrElse(1) { "/" }
            val path = target.substringBefore('?')
            val body = when (path) {
                "/page-two" -> {
                    val start = android.os.SystemClock.elapsedRealtime()
                    Thread.sleep(4_000L)
                    JSONObject().put("start", start).put("end", android.os.SystemClock.elapsedRealtime()).toString()
                }
                "/stats" -> {
                    val since = target.substringAfter("since=", "0").substringBefore('&').toLongOrNull() ?: 0L
                    JSONObject()
                        .put("connections", media.connectionCount())
                        .put("snapshot", media.snapshot())
                        .put("timelines", media.timelines(since))
                        .toString()
                }
                "/reset" -> {
                    media.reset()
                    "{}"
                }
                "/shutdown" -> {
                    shutdown.countDown()
                    "{}"
                }
                else -> "{}"
            }
            val bytes = body.toByteArray()
            val response = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
            try {
                socket.getOutputStream().apply {
                    write(response.toByteArray())
                    write(bytes)
                    flush()
                }
            } catch (_: IOException) {
            }
            if (path == "/shutdown") runCatching { control.close() }
        }
    }

    private fun parseArgs(args: Array<String>): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        var index = 0
        while (index + 1 < args.size) {
            result[args[index]] = args[index + 1]
            index += 2
        }
        return result
    }

    private fun readLine(input: BufferedInputStream): String? {
        val line = StringBuilder()
        while (true) {
            val byte = input.read()
            if (byte < 0) return if (line.isEmpty()) null else line.toString()
            if (byte == '\n'.code) return line.toString().trimEnd('\r')
            line.append(byte.toChar())
        }
    }

    private const val BITS_TO_BYTES = 1_000_000 / 8.0
    private const val DEFAULT_RATE_MBPS = 16.0
    private const val DEFAULT_TTFB_MS = 100L
    private const val CONTROL_BACKLOG = 8
}
