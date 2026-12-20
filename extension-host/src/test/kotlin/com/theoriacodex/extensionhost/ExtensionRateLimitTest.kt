package com.theoriacodex.extensionhost

import com.theoriacodex.sources.http.RateLimitInterceptor.Companion.standingDownWhileHeld
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.sources.http.ChallengeBrowsers
import com.theoriacodex.sources.http.HostOutage
import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.HostUnavailableException
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionRateLimitTest {
    private val hits = AtomicInteger()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            hits.incrementAndGet()
            if (exchange.requestURI.path == "/hop") {
                exchange.responseHeaders.add("Location", "/later/list")
                exchange.sendResponseHeaders(302, -1)
                exchange.close()
                return@createContext
            }
            if (exchange.requestURI.path.startsWith("/later")) exchange.responseHeaders.add("Retry-After", "1800")
            exchange.sendResponseHeaders(429, -1)
            exchange.close()
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"
    private var now = 1_000L
    private val outages = HostOutageTracker(clock = { now })
    private val client = ExtensionHost.extensionClient(::OkHttpClient, NoCookies, ChallengeBrowsers(NoCookies, NoBrowser), outages)

    @After fun stop() = server.stop(0)

    private fun OkHttpClient.get(path: String) = newCall(Request.Builder().url(base + path).build()).execute()

    @Test fun `an extension's first 429, even after a redirect, holds the host for its Retry-After or the default and the next request never connects (ADR 0050)`() {
        val connections = AtomicInteger()
        val counted = client.newBuilder().eventListener(object : EventListener() {
            override fun connectionAcquired(call: Call, connection: Connection) {
                connections.incrementAndGet()
            }
        }).build()
        val first = assertFailsWith<HostUnavailableException> { counted.get("/hop").close() }
        val connected = connections.get()
        val second = assertFailsWith<HostUnavailableException> { counted.get("/other").close() }

        assertEquals(listOf(HostOutageKind.RATE_LIMITED, HostOutageKind.RATE_LIMITED), listOf(first.kind, second.kind))
        assertEquals(2, hits.get())
        assertEquals(connected, connections.get())
        assertEquals(HostOutage(HostOutageKind.RATE_LIMITED, 1_000L + 1_800_000L), outages.outages.value["127.0.0.1"])
        now += 1_800_000L
        assertFailsWith<HostUnavailableException> { client.get("/again").close() }
        assertEquals(3, hits.get())
        assertEquals(HostOutage(HostOutageKind.RATE_LIMITED, now + HostOutageTracker.DEFAULT_OUTAGE_MS), outages.outages.value["127.0.0.1"])
    }

    @Test fun `an extension that retries a 429 or the failure it becomes sends nothing more (ADR 0050)`() {
        val retryingOn429 = Interceptor { chain ->
            var response = chain.proceed(chain.request())
            repeat(3) {
                if (response.code != 429) return@Interceptor response
                response.close()
                response = chain.proceed(chain.request())
            }
            response
        }
        val retryingOnFailure = Interceptor { chain ->
            try {
                chain.proceed(chain.request())
            } catch (_: IOException) {
                chain.proceed(chain.request())
            }
        }
        val extension = client.newBuilder().addInterceptor(retryingOnFailure).addInterceptor(retryingOn429).build()

        val failure = assertFailsWith<HostUnavailableException> { extension.get("/list").close() }

        assertEquals(HostOutageKind.RATE_LIMITED, failure.kind)
        assertEquals(1, hits.get())
    }

    @Test fun `an outage other than a rate limit still lets an extension's request out (ADR 0050)`() {
        outages.record("$base/", HostOutageKind.MAINTENANCE)

        assertFailsWith<HostUnavailableException> { client.get("/list").close() }

        assertEquals(1, hits.get())
    }

    @Test fun `a picture call to a held host still goes out, and its 429 is returned and recorded (ADR 0050)`() {
        outages.recordResponse("$base/api", 429, emptyMap())
        val caller = OkHttpClient().newCall(Request.Builder().url("$base/caller").build())

        val answer = client.newCall(Request.Builder().url("$base/later/page.jpg").build()).fetchPictureFor(caller)

        assertEquals(429, answer.use { it.code })
        assertEquals(1, hits.get())
        assertEquals(HostOutage(HostOutageKind.RATE_LIMITED, 1_000L + 1_800_000L), outages.outages.value["127.0.0.1"])
    }

    @Test fun `a picture call made for a download, which stands down, is refused before connecting to a held host (ADR 0050)`() {
        outages.recordResponse("$base/api", 429, emptyMap())
        val caller = OkHttpClient().newCall(Request.Builder().url("$base/caller").standingDownWhileHeld().build())

        val refused = runCatching { client.newCall(Request.Builder().url("$base/later/page.jpg").build()).fetchPictureFor(caller) }.exceptionOrNull()

        assertTrue(refused.toString(), refused is HostUnavailableException && refused.kind == HostOutageKind.RATE_LIMITED)
        assertEquals(0, hits.get())
    }

    @Test fun `a rate limit wrapped by an extension still reads as rate limited (ADR 0050)`() {
        val calls = ExtensionCalls("Ext", HostServices(ExtensionImages(), fatal = {})) {}
        val wrapped = RuntimeException("list failed", IOException(HostUnavailableException("site.test", HostOutageKind.RATE_LIMITED)))

        assertEquals(SourceFailureReason.RATE_LIMITED, calls.failure(wrapped).reason)
        assertEquals(wrapped, listOf(IOException("other"), wrapped).mostUseful())
    }
}
