package com.theoriacodex.app.codex

import com.theoriacodex.app.search.state.emptySearchQuery
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.InMemoryCodexRepository
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.vision.LibraryCopy
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.LikenessSearch
import com.theoriacodex.domain.vision.PictureLikeness
import com.theoriacodex.domain.vision.PredictedTag
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CodexSaveRelevanceLoaderTest {
    @Test fun `picker reuses hold menu lookup and its ready scores through the transition`() = runTest {
        val repository = InMemoryCodexRepository()
        repository.ensureCodex("target", "Target")
        val posts = listOf(testPost(canonicalTags = listOf("cat")))
        val query = emptySearchQuery()
        var lookups = 0
        val library = MutableStateFlow(mapOf("target" to saved("cat")))
        val loader = CodexSaveRelevanceLoader(repository, backgroundScope, StandardTestDispatcher(testScheduler)) { ids ->
            assertEquals(setOf("target"), ids)
            lookups++
            library
        }
        val menu = backgroundScope.launch { loader.observe(posts, query).collect() }
        runCurrent()
        assertEquals(mapOf("target" to match), loader.latest(posts, query))
        menu.cancel()
        advanceTimeBy(250)

        assertEquals(mapOf("target" to match), loader.latest(posts, query))
        val pickerScores = mutableListOf<Map<String, Double>>()
        val picker = backgroundScope.launch { loader.observe(posts, query).collect { pickerScores += it } }
        runCurrent()
        assertEquals(1, lookups)
        library.value = mapOf("target" to saved("dog"))
        runCurrent()
        assertEquals(listOf(mapOf("target" to match), mapOf("target" to 0.0)), pickerScores)

        picker.cancel()
        advanceTimeBy(10_001)
        runCurrent()
        assertEquals(0, library.subscriptionCount.value)
        assertEquals(emptyMap<String, Double>(), loader.latest(posts, query))
    }

    @Test fun `concurrent requests for different posts all stay live on one library lookup`() = runTest {
        val repository = InMemoryCodexRepository()
        repository.ensureCodex("target", "Target")
        val library = MutableStateFlow(mapOf("target" to saved("cat")))
        var lookups = 0
        val loader = CodexSaveRelevanceLoader(repository, backgroundScope, StandardTestDispatcher(testScheduler)) { _ ->
            lookups++
            library
        }
        val cat = mutableListOf<Map<String, Double>>()
        val dog = mutableListOf<Map<String, Double>>()
        backgroundScope.launch { loader.observe(listOf(post("one", "cat")), null).collect { cat += it } }
        backgroundScope.launch { loader.observe(listOf(post("two", "dog")), null).collect { dog += it } }
        runCurrent()
        library.value = mapOf("target" to saved("dog"))
        runCurrent()

        assertEquals(listOf(mapOf("target" to match), mapOf("target" to 0.0)), cat)
        assertEquals(listOf(mapOf("target" to 0.0), mapOf("target" to match)), dog)
        assertEquals(1, lookups)
        assertEquals(1, library.subscriptionCount.value)
    }

    @Test fun `a post's freshly read picture tags rank it before the library index holds them (ADR 0121)`() = runTest {
        val repository = InMemoryCodexRepository()
        repository.ensureCodex("target", "Target")
        val incoming = testPost(sourcePostId = "untagged", canonicalTags = emptyList())
        val loader = CodexSaveRelevanceLoader(
            repository, backgroundScope, StandardTestDispatcher(testScheduler),
            incoming = { listOf(PredictedTag("cat", 0.9f, PredictedTag.Kind.GENERAL)).takeIf { _ -> it == incoming.id } },
        ) { MutableStateFlow(mapOf("target" to saved("cat"))) }
        val scores = mutableListOf<Map<String, Double>>()

        backgroundScope.launch { loader.observe(listOf(incoming), null).collect { scores += it } }
        runCurrent()

        assertTrue(scores.single().getValue("target") > 0.0)
    }

    @Test fun `tag scores come first, the picture is analysed only once a Save entry asks, and a close look lifts its Codex (ADR 0245)`() = runTest {
        val repository = InMemoryCodexRepository()
        repository.ensureCodex("target", "Target")
        repository.ensureCodex("lookalikes", "Look-alikes")
        val asked = mutableListOf<Boolean>()
        val likeness = likeness { analyse ->
            asked += analyse
            if (analyse) mapOf("lookalikes" to listOf(0.97f)) else emptyMap()
        }
        val loader = CodexSaveRelevanceLoader(repository, backgroundScope, StandardTestDispatcher(testScheduler), likeness = likeness) {
            MutableStateFlow(mapOf("target" to saved("cat"), "lookalikes" to listOf(post("dog", "dog"), post("bird", "bird"))))
        }
        val posts = listOf(post("one", "cat"))
        val scores = mutableListOf<Map<String, Double>>()

        backgroundScope.launch { loader.observe(posts, null).collect { scores += it } }
        runCurrent()
        assertEquals(listOf(false), asked)
        assertEquals(mapOf("target" to match, "lookalikes" to 0.0), scores.last())

        backgroundScope.launch { loader.observe(posts, null, analyse = true).collect() }
        runCurrent()
        assertEquals(listOf(false, true), asked)
        assertTrue(scores.last().getValue("lookalikes") > scores.last().getValue("target"))
    }

    @Test fun `an open lookup reads the Codices' likeness again when picture signatures change, and scores follow (ADR 0278)`() = runTest {
        val repository = InMemoryCodexRepository()
        repository.ensureCodex("target", "Target")
        repository.ensureCodex("lookalikes", "Look-alikes")
        val revision = MutableStateFlow(0L)
        var close = false
        val asked = mutableListOf<Boolean>()
        val loader = CodexSaveRelevanceLoader(
            repository, backgroundScope, StandardTestDispatcher(testScheduler),
            likeness = likeness(revision = revision) { analyse -> asked += analyse; if (close) mapOf("lookalikes" to listOf(0.97f)) else emptyMap() },
        ) { MutableStateFlow(mapOf("target" to saved("cat"), "lookalikes" to listOf(post("dog", "dog")))) }
        val scores = mutableListOf<Map<String, Double>>()

        backgroundScope.launch { loader.observe(listOf(post("one", "cat")), null).collect { scores += it } }
        runCurrent()
        assertEquals(mapOf("target" to match, "lookalikes" to 0.0), scores.last())

        close = true
        revision.value++
        runCurrent()
        assertEquals(listOf(false, false), asked)
        assertTrue(scores.last().getValue("lookalikes") > scores.last().getValue("target"))
    }

    @Test fun `tags read by the Save entry's analysis rank the post even when no Codex has a vector (ADR 0245)`() = runTest {
        val repository = InMemoryCodexRepository()
        repository.ensureCodex("target", "Target")
        val incoming = testPost(sourcePostId = "untagged", canonicalTags = emptyList())
        var analysed = false
        val loader = CodexSaveRelevanceLoader(
            repository, backgroundScope, StandardTestDispatcher(testScheduler),
            incoming = { listOf(PredictedTag("cat", 0.9f, PredictedTag.Kind.GENERAL)).takeIf { analysed } },
            likeness = likeness { analyse -> analysed = analysed || analyse; emptyMap() },
        ) { MutableStateFlow(mapOf("target" to saved("cat"))) }
        val scores = mutableListOf<Map<String, Double>>()

        backgroundScope.launch { loader.observe(listOf(incoming), null).collect { scores += it } }
        runCurrent()
        assertEquals(emptyMap<String, Double>(), scores.last())

        backgroundScope.launch { loader.observe(listOf(incoming), null, analyse = true).collect() }
        runCurrent()
        assertTrue(scores.last().getValue("target") > 0.0)
    }

    @Test fun `the look follows Library changes and only analyses while a Save entry is open (ADR 0245)`() = runTest {
        val repository = InMemoryCodexRepository()
        repository.ensureCodex("target", "Target")
        val ready = MutableStateFlow(false)
        val asked = mutableListOf<Boolean>()
        val library = MutableStateFlow(mapOf("target" to saved("cat")))
        val loader = CodexSaveRelevanceLoader(
            repository, backgroundScope, StandardTestDispatcher(testScheduler), likeness = likeness(ready) { asked += it; emptyMap() },
        ) { library }
        val posts = listOf(post("one", "cat"))

        val entry = backgroundScope.launch { loader.observe(posts, null, analyse = true).collect() }
        backgroundScope.launch { loader.observe(posts, null).collect() }
        runCurrent()
        entry.cancel()
        runCurrent()
        ready.value = true
        runCurrent()
        assertEquals(listOf(false), asked)

        library.value = mapOf("target" to saved("cat") + post("new", "cat"))
        runCurrent()
        assertEquals(listOf(false, false), asked)
    }

    @Test fun `a Save entry handing over to the picker never restarts the picture's analysis (ADR 0245)`() = runTest {
        val repository = InMemoryCodexRepository()
        repository.ensureCodex("target", "Target")
        val analysed = CompletableDeferred<Unit>()
        val asked = mutableListOf<Boolean>()
        val loader = CodexSaveRelevanceLoader(
            repository, backgroundScope, StandardTestDispatcher(testScheduler),
            likeness = likeness { analyse -> asked += analyse; if (analyse) analysed.await(); emptyMap() },
        ) { MutableStateFlow(mapOf("target" to saved("cat"))) }
        val posts = listOf(post("one", "cat"))

        val sheet = backgroundScope.launch { loader.observe(posts, null, analyse = true).collect() }
        runCurrent()
        sheet.cancel()
        backgroundScope.launch { loader.observe(posts, null, analyse = true).collect() }
        runCurrent()
        analysed.complete(Unit)
        runCurrent()

        assertEquals(listOf(true), asked)
    }

    @Test fun `an analysis outlives its closed entry through Library changes, and the next entry asks again once it ends (ADR 0245)`() = runTest {
        val repository = InMemoryCodexRepository()
        repository.ensureCodex("target", "Target")
        val analysed = CompletableDeferred<Unit>()
        val asked = mutableListOf<Boolean>()
        val library = MutableStateFlow(mapOf("target" to saved("cat")))
        val loader = CodexSaveRelevanceLoader(
            repository, backgroundScope, StandardTestDispatcher(testScheduler),
            likeness = likeness { analyse -> asked += analyse; if (analyse) analysed.await(); emptyMap() },
        ) { library }
        val posts = listOf(post("one", "cat"))
        backgroundScope.launch { loader.observe(posts, null).collect() }

        val sheet = backgroundScope.launch { loader.observe(posts, null, analyse = true).collect() }
        runCurrent()
        sheet.cancel()
        library.value = mapOf("target" to saved("cat") + post("new", "cat"))
        runCurrent()
        analysed.complete(Unit)
        runCurrent()
        assertEquals(listOf(true, true), asked)

        backgroundScope.launch { loader.observe(posts, null, analyse = true).collect() }
        runCurrent()
        assertEquals(listOf(true, true, true), asked)
    }

    private fun likeness(
        ready: MutableStateFlow<Boolean> = MutableStateFlow(true),
        revision: MutableStateFlow<Long> = MutableStateFlow(0L),
        answer: suspend (Boolean) -> Map<String, List<Float>>,
    ) = object : PictureLikeness {
        override val ready = ready
        override val revision = revision
        override suspend fun similar(post: Post, scope: LibraryScope, limit: Int, analyse: Boolean, exclude: Set<PostId>) = LikenessSearch.Failed
        override suspend fun copies(hash: Long?, embedding: ByteArray?, embeddingModelId: String?) = emptyList<LibraryCopy>()
        override suspend fun codexLikeness(embedding: ByteArray, modelId: String, codexIds: Set<String>, perCodex: Int) = emptyMap<String, List<Float>>()
        override suspend fun copyCandidates(profileId: String, targetCodexId: String, comparisonCodexIds: Set<String>) = emptyMap<String, Set<PostId>>()
        override suspend fun saveLikeness(posts: List<Post>, analyse: Boolean, codexIds: Set<String>) = answer(analyse)
    }

    private fun post(id: String, tag: String): Post = testPost(sourcePostId = id, canonicalTags = listOf(tag))

    private fun saved(tag: String) = listOf(post("saved", tag), post("other", "bird"))

    private val match = saved("cat").let { library ->
        CodexSaveRelevance(listOf(post("one", "cat"))).score(library, TagRarity.of(library))
    }
}
