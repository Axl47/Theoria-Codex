package com.theoriacodex.sources.http

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RedirectRateLimitTest {
    private val hits = ConcurrentHashMap<String, AtomicInteger>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            val path = exchange.requestURI.path
            hits.getOrPut(path, ::AtomicInteger).incrementAndGet()
            if (path == "/moved") {
                exchange.responseHeaders.add("Location", "http://localhost:${address.port}/limited")
                exchange.sendResponseHeaders(302, -1)
            } else {
                exchange.sendResponseHeaders(429, -1)
            }
            exchange.close()
        }
        start()
    }
    private val moved = "http://127.0.0.1:${server.address.port}/moved"
    private val tracker = HostOutageTracker()

    @After fun stop() = server.stop(0)

    private fun hitsOn(path: String) = hits[path]?.get() ?: 0

    @Test fun `a 429 met after a source call's redirect holds the host that answered, and the next redirect there is refused before it is sent (ADR 0050)`() = runBlocking {
        val client = DefaultSourceHttpClient(maxRetries = 2, retryBaseDelayMs = 1L, outages = tracker)

        val failures = List(2) { runCatching { client.get(moved) }.exceptionOrNull() }

        assertTrue(failures.all { it?.isRateLimitHold == true })
        assertEquals(setOf("localhost"), tracker.rateLimits().keys)
        assertEquals(2, hitsOn("/moved"))
        assertEquals(1, hitsOn("/limited"))
    }

    @Test fun `the startup site check holds the host a redirect reached when it answers 429, not the site it asked, and a challenge check there is not cleared (ADR 0050)`() = runBlocking {
        val check = SiteHealthCheck(tracker)
        check.check(moved, emptyMap(), countChallenges = true)

        assertFalse(check.clearsChallenge(moved, emptyMap()))
        assertEquals(setOf("localhost"), tracker.rateLimits().keys)
        assertEquals(1, hitsOn("/limited"))
    }
}
