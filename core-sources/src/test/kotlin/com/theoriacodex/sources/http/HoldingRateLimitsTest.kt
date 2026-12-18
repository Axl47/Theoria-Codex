package com.theoriacodex.sources.http

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HoldingRateLimitsTest {
    @Test fun `a client holding rate limits records its first 429 and sends nothing more to that host (ADR 0050)`() {
        val hits = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                hits.incrementAndGet()
                exchange.sendResponseHeaders(429, -1)
                exchange.close()
            }
            start()
        }
        try {
            val outages = HostOutageTracker()
            val client = OkHttpClient().holdingRateLimits(outages)
            val failures = List(2) {
                runCatching { client.newCall(Request.Builder().url("http://127.0.0.1:${server.address.port}/probe").build()).execute().close() }
                    .exceptionOrNull()
            }

            assertTrue(failures.all { it is HostUnavailableException && it.kind == HostOutageKind.RATE_LIMITED })
            assertEquals(1, hits.get())
            assertTrue(outages.isRateLimited("http://127.0.0.1/"))
        } finally {
            server.stop(0)
        }
    }
}
