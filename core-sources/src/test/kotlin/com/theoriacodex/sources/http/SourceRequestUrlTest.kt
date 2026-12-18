package com.theoriacodex.sources.http

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SourceRequestUrlTest {
    @Test
    fun `request addresses keep their exact bytes`() {
        val cases = listOf(
            Triple("https://example.test/posts", emptyMap(), "https://example.test/posts"),
            Triple("https://example.test/posts", mapOf("tags" to "a b"), "https://example.test/posts?tags=a%20b"),
            Triple("https://example.test/posts?page=2", mapOf("limit" to "20"), "https://example.test/posts?page=2&limit=20"),
            Triple(
                "https://example.test/index.php",
                linkedMapOf("page" to "dapi", "tags" to "rating:safe -tag_(x) ~a !b *c 'd'", "q" to "a+b&c=d/e"),
                "https://example.test/index.php?page=dapi&tags=rating%3Asafe%20-tag_%28x%29%20%7Ea%20%21b%20*c%20%27d%27&q=a%2Bb%26c%3Dd%2Fe",
            ),
            Triple("https://example.test/s", mapOf("k e y" to "猫 ünï"), "https://example.test/s?k%20e%20y=%E7%8C%AB%20%C3%BCn%C3%AF"),
            Triple("https://example.test/s", mapOf("empty" to "", "dots" to "a.b-c_d"), "https://example.test/s?empty=&dots=a.b-c_d"),
        )
        cases.forEach { (base, query, expected) -> assertEquals(expected, buildUrl(base, query)) }
    }

    @Test
    fun `form bodies keep their exact bytes`() = runBlocking {
        var body = ""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/form") { exchange ->
                body = exchange.requestBody.bufferedReader().use { it.readText() }
                exchange.sendResponseHeaders(200, -1)
                exchange.close()
            }
            start()
        }
        try {
            DefaultSourceHttpClient(maxRetries = 0).postForm(
                "http://127.0.0.1:${server.address.port}/form",
                linkedMapOf("grant_type" to "refresh_token", "token" to "a b+c/d~e*f'(g)!", "名" to "値"),
            )
        } finally {
            server.stop(0)
        }
        assertEquals("grant_type=refresh_token&token=a%20b%2Bc%2Fd%7Ee*f%27%28g%29%21&%E5%90%8D=%E5%80%A4", body)
    }
}
