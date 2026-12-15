package com.theoriacodex.app.network

import com.sun.net.httpserver.HttpServer
import com.theoriacodex.sources.http.HostOutageTracker
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.CookieJar
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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

    private val limitedExtension = Interceptor {
        Response.Builder()
            .request(Request.Builder().url("https://pictures.test/1.jpg#{\"tiles\":4}").build())
            .protocol(Protocol.HTTP_1_1)
            .code(429)
            .message("Too Many Requests")
            .body("".toResponseBody())
            .build()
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
    fun `a 429 an extension's client answers marks the picture's real host on every media client (ADR 0059, 0102)`() {
        for (client in listOf(AppHttpClients::images, AppHttpClients::downloads, AppHttpClients::video)) {
            val outages = HostOutageTracker()
            val clients = AppHttpClients(CookieJar.NO_COOKIES, extensionMedia = limitedExtension, outages = outages)

            client(clients).newCall(extensionPage().build()).execute().use { assertEquals(429, it.code) }

            assertEquals(client.name, true, outages.isRateLimited("https://pictures.test/2.jpg"))
            assertEquals(client.name, false, outages.isRateLimited("https://chapter.test/"))
        }
    }

    @Test
    fun `a request that opted out of rate-limit recording stays out when an extension's client answers it (ADR 0102)`() {
        val outages = HostOutageTracker()
        val clients = AppHttpClients(CookieJar.NO_COOKIES, extensionMedia = limitedExtension, outages = outages)

        clients.images.newCall(extensionPage().withoutRateLimitRecording().build()).execute().use { assertEquals(429, it.code) }

        assertEquals(false, outages.isRateLimited("https://pictures.test/"))
    }

    private fun extensionPage() = Request.Builder().url("https://chapter.test/1")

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
