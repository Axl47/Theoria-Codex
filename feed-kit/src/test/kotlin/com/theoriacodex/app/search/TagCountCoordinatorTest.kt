package com.theoriacodex.app.search

import com.theoriacodex.domain.adapter.TagKind
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.TagCount
import com.theoriacodex.domain.adapter.TagCountLookupSourceAdapter
import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.adapter.TypedTagCountLookupSourceAdapter
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.theoriacodex.domain.testing.FakeRegistry

@OptIn(ExperimentalCoroutinesApi::class)
class TagCountCoordinatorTest {
    @Test fun `a timed out lookup keeps what it found and asks only for the rest next time (ADR 0128)`() = runTest {
        val delegate = TestAdapter(SourceKey.NHENTAI)
        val asked = mutableListOf<List<String>>()
        val adapter = object : SourceAdapter by delegate, TagCountLookupSourceAdapter {
            override suspend fun fetchTagCounts(tags: List<String>): Map<String, Int> = error("Use incremental lookup")
            override suspend fun fetchTagCountsIncrementally(tags: List<String>, onCounts: (Map<String, Int>) -> Unit) {
                asked += tags
                delay(1_000)
                if ("known" in tags) onCounts(mapOf("known" to 7))
                delay(10_000)
                onCounts(mapOf("slow" to 9))
            }
        }
        val store = RecordingTagStore()
        val owner = TagCountCoordinator(FakeRegistry(listOf(adapter)), store,
            dispatcher = StandardTestDispatcher(testScheduler))
        val result = owner.fetch(SourceKey.NHENTAI, listOf("known", "slow"))

        assertEquals(4_000L, testScheduler.currentTime)
        assertEquals(mapOf("known" to 7, "slow" to null), result)
        assertEquals(7, store.getCount(SourceKey.NHENTAI, "known"))
        assertEquals(result, owner.fetch(SourceKey.NHENTAI, listOf("known", "slow")))
        assertEquals(listOf(listOf("known", "slow"), listOf("slow")), asked)
    }

    @Test fun `the tag sheet asks once more for a cached count whose type is unknown, and the answer's type is kept (ADR 0326)`() = runTest {
        val asked = mutableListOf<List<String>>()
        val delegate = TestAdapter(SourceKey.GELBOORU)
        val adapter = object : SourceAdapter by delegate, TypedTagCountLookupSourceAdapter {
            override suspend fun fetchTagCounts(tags: List<String>): Map<String, Int> = error("Use the typed lookup")
            override suspend fun fetchTagCountsWithKinds(tags: List<String>, onCounts: (Map<String, TagCount>) -> Unit) {
                asked += tags
                onCounts(mapOf("touhou" to TagCount(822584, kind = TagKind.SERIES), "sky" to TagCount(40)).filterKeys { it in tags })
            }
        }
        val store = RecordingTagStore().apply {
            put(SourceKey.GELBOORU, listOf(TagSuggestion("touhou", "tag_count_lookup", 800000), TagSuggestion("sky", "tag_count_lookup", 39)))
        }
        val owner = TagCountCoordinator(FakeRegistry(listOf(adapter)), store, dispatcher = StandardTestDispatcher(testScheduler))
        val tags = listOf("touhou", "sky")

        assertEquals(mapOf("touhou" to 800000, "sky" to 39), owner.fetch(SourceKey.GELBOORU, tags))
        assertEquals(mapOf("touhou" to 822584, "sky" to 40), owner.fetch(SourceKey.GELBOORU, tags, withKinds = true))
        owner.fetch(SourceKey.GELBOORU, tags, withKinds = true)

        assertEquals(listOf(tags), asked)
        assertEquals(TagKind.SERIES, store.kind(SourceKey.GELBOORU, "touhou"))
        assertEquals(TagKind.GENERAL, store.kind(SourceKey.GELBOORU, "sky"))
    }

    @Test fun `a source whose counts carry no type is not asked again for a count it has cached (ADR 0326)`() = runTest {
        var calls = 0
        val delegate = TestAdapter(SourceKey.NHENTAI)
        val adapter = object : SourceAdapter by delegate, TagCountLookupSourceAdapter {
            override suspend fun fetchTagCounts(tags: List<String>): Map<String, Int> = mapOf("sky" to ++calls)
        }
        val store = RecordingTagStore().apply { put(SourceKey.NHENTAI, listOf(TagSuggestion("sky", "tag_count_lookup", 39))) }
        val owner = TagCountCoordinator(FakeRegistry(listOf(adapter)), store, dispatcher = StandardTestDispatcher(testScheduler))

        assertEquals(mapOf("sky" to 39), owner.fetch(SourceKey.NHENTAI, listOf("sky"), withKinds = true))
        assertEquals(0, calls)
    }

    @Test fun `unsupported count providers issue no autocomplete requests`() = runTest {
        for (source in listOf(SourceKey.PIXIV, SourceKey.IWARA)) {
            val adapter = TestAdapter(source)
            val owner = TagCountCoordinator(FakeRegistry(listOf(adapter)), RecordingTagStore(),
                dispatcher = StandardTestDispatcher(testScheduler))
            assertEquals(mapOf("unknown" to null), owner.fetch(source, listOf("unknown")))
            assertTrue(adapter.autocompletePrefixes.isEmpty())
        }
    }

    @Test fun `supported lookup is batched and missing decisions expire without repeating immediate requests`() = runTest {
        var calls = 0
        var now = 0L
        val delegate = TestAdapter(SourceKey.GELBOORU)
        val adapter = object : SourceAdapter by delegate, TagCountLookupSourceAdapter {
            override suspend fun fetchTagCounts(tags: List<String>): Map<String, Int> {
                calls++
                assertEquals(if (calls == 1) listOf("known", "missing") else listOf("missing"), tags)
                return mapOf("known" to 7).filterKeys { it in tags }
            }
        }
        val owner = TagCountCoordinator(FakeRegistry(listOf(adapter)), RecordingTagStore(),
            clock = { now }, dispatcher = StandardTestDispatcher(testScheduler))
        val tags = listOf("known", "missing")
        assertEquals(mapOf("known" to 7, "missing" to null), owner.fetch(SourceKey.GELBOORU, tags))
        owner.fetch(SourceKey.GELBOORU, tags)
        assertEquals(1, calls)
        now = 60_001L
        owner.fetch(SourceKey.GELBOORU, tags)
        assertEquals(2, calls)
    }

    @Test fun `overall timeout is bounded and parent cancellation remains cancellation`() = runTest {
        var cancelParent = false
        val delegate = TestAdapter(SourceKey.GELBOORU)
        val adapter = object : SourceAdapter by delegate, TagCountLookupSourceAdapter {
            override suspend fun fetchTagCounts(tags: List<String>): Map<String, Int> {
                if (cancelParent) throw CancellationException("sheet departed")
                delay(20_000)
                return emptyMap()
            }
        }
        val owner = TagCountCoordinator(FakeRegistry(listOf(adapter)), RecordingTagStore(),
            dispatcher = StandardTestDispatcher(testScheduler))
        val start = testScheduler.currentTime
        owner.fetch(SourceKey.GELBOORU, listOf("slow"))
        assertEquals(4_000L, testScheduler.currentTime - start)
        cancelParent = true
        assertTrue(runCatching { owner.fetch(SourceKey.GELBOORU, listOf("new")) }
            .exceptionOrNull() is CancellationException)
    }

    @Test fun `a failed lookup does not make its tags missing for the next one (ADR 0128)`() = runTest {
        var online = false
        val delegate = TestAdapter(SourceKey.GELBOORU)
        val adapter = object : SourceAdapter by delegate, TagCountLookupSourceAdapter {
            override suspend fun fetchTagCounts(tags: List<String>): Map<String, Int> = if (online) tags.associateWith { 5 } else error("offline")
        }
        val owner = TagCountCoordinator(FakeRegistry(listOf(adapter)), RecordingTagStore(), dispatcher = StandardTestDispatcher(testScheduler))

        assertEquals(mapOf("sky" to null), owner.fetch(SourceKey.GELBOORU, listOf("sky")))
        online = true

        assertEquals(mapOf("sky" to 5), owner.fetch(SourceKey.GELBOORU, listOf("sky")))
    }

    @Test fun `a lookup that waited for another still gets its own time to answer (ADR 0128)`() = runTest {
        val delegate = TestAdapter(SourceKey.NHENTAI)
        val adapter = object : SourceAdapter by delegate, TagCountLookupSourceAdapter {
            override suspend fun fetchTagCounts(tags: List<String>): Map<String, Int> {
                delay(if (tags == listOf("slow")) 20_000 else 1_000)
                return tags.associateWith { 5 }
            }
        }
        val owner = TagCountCoordinator(FakeRegistry(listOf(adapter)), RecordingTagStore(), dispatcher = StandardTestDispatcher(testScheduler))

        launch { owner.fetch(SourceKey.NHENTAI, listOf("slow")) }
        delay(100)

        assertEquals(mapOf("quick" to 5), owner.fetch(SourceKey.NHENTAI, listOf("quick")))
    }
}
