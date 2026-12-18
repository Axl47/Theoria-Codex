package com.theoriacodex.sources.nhentai

import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.sources.http.RequestPacer
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class NhentaiMirrorUrlTest {
    @Test
    fun `mirror search addresses keep their exact bytes`() = runBlocking {
        val mirror = "https://r.jina.ai/http://nhentai.net/"
        val cases = listOf(
            Triple("tag:\"big breasts\" -language:english", SortMode.POPULAR, "${mirror}search/?q=tag%3A%22big%20breasts%22%20-language%3Aenglish&page=1&sort=popular-today"),
            Triple("artist:abc+def ~x (y) !z *w 'v'", SortMode.NEWEST, "${mirror}search/?q=artist%3Aabc%2Bdef%20%7Ex%20%28y%29%20%21z%20*w%20%27v%27&page=3&sort=date"),
            Triple("猫", SortMode.TOP, "${mirror}search/?q=%E7%8C%AB&page=2&sort=popular-week"),
        )
        cases.forEachIndexed { index, (query, sort, expected) ->
            val page = listOf(1, 3, 2)[index]
            assertEquals(expected, requested { it.search(query, sort, page, useAllEndpoint = false) })
        }
        assertEquals("$mirror?page=4", requested { it.search("ignored", SortMode.NEWEST, 4, useAllEndpoint = true) })
    }

    private suspend fun requested(search: suspend (NhentaiMirror) -> Unit): String {
        val client = RecordingClient()
        runCatching { search(NhentaiMirror(client, RequestPacer(minIntervalMs = 0))) }
        return client.urls.single()
    }

    private class RecordingClient : SourceHttpClient {
        val urls = mutableListOf<String>()

        override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse {
            urls += url
            return SourceHttpResponse(statusCode = 200, body = "")
        }

        override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
            error("The mirror search sends no form")
    }
}
