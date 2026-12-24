package com.theoriacodex.app.network

import com.sun.net.httpserver.HttpServer
import com.theoriacodex.sources.http.HostOutageTracker
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppHttpClientsTest {
    private val agents = CopyOnWriteArrayList<String?>()
    private val authorizations = CopyOnWriteArrayList<String?>()
    @Volatile private var refuseWithoutKey = false
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            agents += exchange.requestHeaders.getFirst("User-Agent")
            val authorization = exchange.requestHeaders.getFirst("Authorization")
            authorizations += authorization
            if (exchange.requestURI.path == "/moved.jpg" && authorization != null) {
                exchange.responseHeaders.add("Location", "/elsewhere.jpg")
                exchange.sendResponseHeaders(302, -1)
            } else if (exchange.requestURI.path == "/limited.jpg") {
                exchange.sendResponseHeaders(429, -1)
            } else {
                exchange.sendResponseHeaders(if (refuseWithoutKey && authorization == null) 403 else 200, -1)
            }
            exchange.close()
        }
        start()
    }

    @After
    fun stop() = server.stop(0)

    private fun get(client: OkHttpClient, path: String) {
        val request = Request.Builder().url("http://127.0.0.1:${server.address.port}/$path").header("User-Agent", "catalog").build()
        client.newCall(request).execute().close()
    }

    @Test
    fun `media sends a verified site's browser agent while provider requests keep their own (ADR 0102)`() {
        val clients = AppHttpClients(CookieJar.NO_COOKIES, verifiedUserAgent = { url -> "browser".takeIf { "verified" in url } })

        listOf(clients.images, clients.downloads, clients.video).forEach { client ->
            get(client, "verified.jpg")
            get(client, "other.jpg")
        }
        get(clients.sources, "verified.json")

        assertEquals(listOf("browser", "catalog", "browser", "catalog", "browser", "catalog", "catalog"), agents.toList())
    }

    @Test
    fun `a picture host that answers 429 is marked rate limited for background work, and pictures the user opens still load (ADR 0102)`() {
        val outages = HostOutageTracker()
        val clients = AppHttpClients(CookieJar.NO_COOKIES, outages = outages)

        assertEquals(200, status(clients.images, "fine.jpg"))
        assertEquals(false, outages.isRateLimited("http://127.0.0.1/"))
        assertEquals(429, status(clients.images, "limited.jpg"))
        assertEquals(true, outages.isRateLimited("http://127.0.0.1/"))
        assertEquals(200, status(clients.images, "fine.jpg"))
    }

    @Test
    fun `asking again for a refused picture or video leaves its site's hold to end on time, and a new one still marks it (ADR 0301)`() {
        var now = 0L
        val outages = HostOutageTracker(clock = { now })
        val clients = AppHttpClients(CookieJar.NO_COOKIES, outages = outages)
        val askAgain = { listOf(clients.images, clients.video).forEach { assertEquals(429, status(it, "limited.jpg")) } }
        askAgain()

        repeat(12) {
            assertEquals("$now", now < HostOutageTracker.DEFAULT_OUTAGE_MS, outages.isRateLimited("http://127.0.0.1/"))
            askAgain()
            now += 60_000L
        }

        assertEquals(429, status(clients.images, "limited.jpg?next"))
        assertEquals(true, outages.isRateLimited("http://127.0.0.1/"))
    }

    @Test
    fun `a refused media request retries once with the key, and the host then gets it straight away`() {
        refuseWithoutKey = true
        val clients = AppHttpClients(CookieJar.NO_COOKIES, siteAuthorization = { "Basic key" })

        assertEquals(200, status(clients.images, "first.jpg"))
        assertEquals(200, status(clients.images, "second.jpg"))

        assertEquals(listOf(null, "Basic key", "Basic key"), authorizations.toList())
    }

    @Test
    fun `media a site serves normally never carries the key, and other clients never offer it`() {
        val clients = AppHttpClients(CookieJar.NO_COOKIES, siteAuthorization = { "Basic key" })

        assertEquals(200, status(clients.images, "open.jpg"))
        refuseWithoutKey = true
        assertEquals(403, status(clients.sources, "api.json"))

        assertEquals(listOf<String?>(null, null), authorizations.toList())
    }

    @Test
    fun `a url with no key allowed is left refused`() {
        refuseWithoutKey = true
        val clients = AppHttpClients(CookieJar.NO_COOKIES, siteAuthorization = { null })

        assertEquals(403, status(clients.images, "other.jpg"))

        assertEquals(listOf<String?>(null), authorizations.toList())
    }

    @Test
    fun `a redirect to an address the key isn't for loses the key`() {
        refuseWithoutKey = true
        val clients = AppHttpClients(CookieJar.NO_COOKIES, siteAuthorization = { url -> "Basic key".takeIf { "moved" in url } })

        assertEquals(403, status(clients.images, "moved.jpg"))

        assertEquals(listOf(null, "Basic key", null), authorizations.toList())
    }

    private fun status(client: OkHttpClient, path: String): Int {
        val request = Request.Builder().url("http://127.0.0.1:${server.address.port}/$path").build()
        return client.newCall(request).execute().use { it.code }
    }

    @Test
    fun `every app client turns a blocked lookup into an ordinary failure (ADR 0051)`() {
        val clients = AppHttpClients(CookieJar.NO_COOKIES)
        val exposed = AppHttpClients::class.java.methods
            .filter { it.parameterCount == 0 && it.returnType == OkHttpClient::class.java }
            .associate { it.name to it.invoke(clients) as OkHttpClient }

        assertTrue(exposed.keys.toString(), exposed.values.any { it === clients.stalledPageRescue })
        for ((name, client) in exposed) {
            val blocked = client.newBuilder().dns { throw SecurityException("blocked") }.build()
            val failure = runCatching { blocked.newCall(Request.Builder().url("https://example.test/").build()).execute() }.exceptionOrNull()
            assertTrue("$name: $failure", failure is IOException)
        }
    }
}
