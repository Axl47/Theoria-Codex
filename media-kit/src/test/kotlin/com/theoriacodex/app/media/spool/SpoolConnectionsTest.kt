package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import java.io.BufferedReader
import java.io.Closeable
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpoolConnectionsTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val certificate = HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
    private val certificates = HandshakeCertificates.Builder().heldCertificate(certificate).addTrustedCertificate(certificate.certificate).build()
    private val bytes = ByteArray(FILE_BYTES) { it.toByte() }.also { "GIF89a".toByteArray().copyInto(it) }

    @Test
    fun `on a host that offers HTTP 2, a card's stalled download and the open page's stream and ranges each have a connection of their own (ADR 0351)`() = runBlocking {
        Http2OfferingHost(certificates, bytes).use { host ->
            val client = OkHttpClient.Builder().sslSocketFactory(certificates.sslSocketFactory(), certificates.trustManager).build()
            val spool = MediaSpool(temporary.newFolder(), client, admission = MediaAdmission(), accepts = {})
            withTimeout(LIMIT_MS) {
                val card = launch { spool.open(SpoolRequest("${host.base}/stalled.gif", emptyMap()), AdmissionRole.VISIBLE_CARD) { it.awaitComplete() } }
                while (host.protocols.isEmpty()) delay(POLL_MS)
                assertEquals("http/1.1", host.protocols.first())
                spool.open(SpoolRequest("${host.base}/open.gif", emptyMap()), AdmissionRole.ACTIVE) { lease ->
                    while (host.held.get() < 1 + SpoolBudget().maxConnections) delay(POLL_MS)
                    host.release.countDown()
                    assertArrayEquals(bytes, lease.awaitComplete().readBytes())
                }
                card.join()
            }
            client.connectionPool.evictAll()
        }
    }

    private class Http2OfferingHost(certificates: HandshakeCertificates, private val bytes: ByteArray) : Closeable {
        val protocols = CopyOnWriteArrayList<String>()
        val held = AtomicInteger()
        private val sockets = CopyOnWriteArrayList<SSLSocket>()
        val release = CountDownLatch(1)
        private val server = certificates.sslContext().serverSocketFactory.createServerSocket(0, BACKLOG, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
        val base = "https://127.0.0.1:${server.localPort}"

        init {
            server.sslParameters = server.sslParameters.apply { applicationProtocols = arrayOf("h2", "http/1.1") }
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val socket = runCatching { server.accept() as SSLSocket }.getOrNull() ?: break
                    thread(isDaemon = true) { runCatching { socket.use(::serve) } }
                }
            }
        }

        private fun serve(socket: SSLSocket) {
            sockets += socket
            socket.startHandshake()
            protocols += socket.applicationProtocol
            val input = socket.inputStream.bufferedReader(Charsets.ISO_8859_1)
            var open = true
            while (open) open = answer(socket, input)
        }

        private fun answer(socket: SSLSocket, input: BufferedReader): Boolean {
            val lines = generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }.toList()
            if (lines.isEmpty()) return false
            val range = lines.firstOrNull { it.startsWith("Range: bytes=") }?.substringAfter('=')?.split('-')?.map(String::toInt)
            val (start, last) = range ?: listOf(0, bytes.lastIndex)
            val span = if (range == null) "200 OK\r\n" else "206 Partial Content\r\nContent-Range: bytes $start-$last/${bytes.size}\r\n"
            val output = socket.outputStream
            output.write("HTTP/1.1 ${span}Content-Length: ${last - start + 1}\r\nAccept-Ranges: bytes\r\nETag: \"v1\"\r\n\r\n".toByteArray())
            output.write(bytes, start, SENT_BEFORE_STALL)
            output.flush()
            held.incrementAndGet()
            release.await()
            output.write(bytes, start + SENT_BEFORE_STALL, last - start + 1 - SENT_BEFORE_STALL)
            output.flush()
            return true
        }

        override fun close() {
            server.close()
            release.countDown()
            sockets.forEach(SSLSocket::close)
        }
    }

    private companion object {
        const val FILE_BYTES = 4 * 1024 * 1024
        const val SENT_BEFORE_STALL = 1024
        const val BACKLOG = 16
        const val LIMIT_MS = 20_000L
        const val POLL_MS = 5L
    }
}
