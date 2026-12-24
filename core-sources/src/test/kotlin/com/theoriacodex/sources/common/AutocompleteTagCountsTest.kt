package com.theoriacodex.sources.common

import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.testing.FakeHttpClient
import com.theoriacodex.sources.rule34.KvsVideoSite
import com.theoriacodex.sources.rule34.KvsVideoSourceAdapter
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutocompleteTagCountsTest {
    @Test fun `video providers retain their authoritative counts through the shared capability`() = runTest {
        val http = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(200,
                """{"items":[{"title":"cat_neighbor","total":"999"},{"title":"cat","total":"21"}]}""")
        }
        for (source in KvsVideoSite.entries.map { KvsVideoSourceAdapter(it, http) }) {
            assertEquals(mapOf("cat" to 21), source.fetchTagCounts(listOf("cat")))
        }
    }

    @Test fun `exact lookup is normalized deduplicated and bounded while neighbors and missing counts stay absent`() = runTest {
        var active = 0
        var maximum = 0
        val requested = mutableListOf<String>()
        val result = autocompleteTagCounts(SourceKey.HITOMI, listOf(" cat ", "CAT", "dog", "zero", "missing")) { tag, limit ->
            requested += tag
            assertEquals(30, limit)
            active++
            maximum = maxOf(maximum, active)
            delay(10)
            active--
            listOf(TagSuggestion("${tag}_neighbor", "tag", 999),
                TagSuggestion(tag.uppercase(), "tag", when (tag) { "missing" -> null; "zero" -> 0; else -> 7 }))
        }
        assertEquals(mapOf("cat" to 7, "dog" to 7, "zero" to 0), result)
        assertEquals(listOf("cat", "dog", "zero", "missing"), requested)
        assertEquals(2, maximum)
    }

    @Test fun `counts found before a slow tag runs out of time are kept (ADR 0008)`() = runTest {
        val slow = object : SourceHttpClient by FakeHttpClient() {
            override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse {
                if ("slow" in url) awaitCancellation()
                return SourceHttpResponse(200, """{"items":[{"title":"cat","total":"21"},{"title":"dog","total":"5"}]}""")
            }
        }
        val counts = mutableMapOf<String, Int>()

        KvsVideoSite.entries.forEach { site ->
            counts.clear()
            withTimeoutOrNull(4_000) {
                KvsVideoSourceAdapter(site, slow, EmptyCoroutineContext).fetchTagCountsIncrementally(listOf("slow", "cat", "dog")) { counts += it }
            }
            assertEquals(mapOf("cat" to 21, "dog" to 5), counts)
        }
    }

    @Test fun `provider cancellation remains cancellation`() = runTest {
        val result = runCatching {
            autocompleteTagCounts(SourceKey.AIBOORU, listOf("cat")) { _, _ -> throw CancellationException("left") }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
    }
}
