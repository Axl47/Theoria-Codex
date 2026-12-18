package com.theoriacodex.app.codex

import com.theoriacodex.app.search.state.emptySearchQuery
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.InMemoryCacheRepository
import com.theoriacodex.data.repository.InMemoryCodexRepository
import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.data.repository.LibrarySnapshot
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.vision.LibraryScope
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SaveSuggestionSourceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun `a search save remembered after the library has re-ranked still moves that Codex to the top (ADR 0146)`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val codices = InMemoryCodexRepository()
        val settings = InMemorySettingsRepository()
        val profileId = settings.observeSettings().first().activeProfileId
        val cats = profileScopedCodexId(profileId, "cats")
        val dogs = profileScopedCodexId(profileId, "dogs")
        codices.ensureCodex(cats, "Cats")
        codices.ensureCodex(dogs, "Dogs")
        codices.addItem(cats, testPost(sourcePostId = "cat", canonicalTags = listOf("cat")))
        codices.addItem(dogs, testPost(sourcePostId = "dog", canonicalTags = listOf("dog")))
        val collection = CodexCollectionSource(codices, folder.root, InMemoryCacheRepository(), dispatcher)
        val relevance = CodexSaveRelevanceLoader(codices, backgroundScope, dispatcher, observeLibrary = collection::observeSavedLibrary)
        val searchSaves = SearchSaveMemory()
        val source = SaveSuggestionSource(codices, settings, collection, relevance, searchSaves, backgroundScope)
        val query = emptySearchQuery().withIncludeTermsAsRequired(listOf(SearchTerm("pet")))
        val top = Channel<String>(Channel.UNLIMITED)
        backgroundScope.launch {
            source.observe(testPost(sourcePostId = "incoming", canonicalTags = listOf("cat")), query, 2)
                .collect { found -> found.targets.firstOrNull()?.let { top.send(it.name) } }
        }
        assertEquals("Cats", top.receive())

        searchSaves.record(query, dogs)

        assertEquals("Dogs", top.receive())
    }

    @Test fun `the Codices holding a post come from the Library snapshot, with no item read per Codex (ADR 0296)`() = runTest {
        val stored = InMemoryCodexRepository()
        val codices = object : CodexRepository by stored {
            override fun observeCodexItems(codexId: String): Flow<List<CodexItem>> = flow { error("read the items of $codexId") }
            override fun observeLibrarySnapshot(scope: LibraryScope): Flow<LibrarySnapshot> = stored.observeLibrarySnapshot(scope)
        }
        val held = testPost(sourcePostId = "held")
        codices.ensureCodex("cats", "Cats")
        codices.ensureCodex("dogs", "Dogs")
        codices.addItem("cats", held)
        val shown = Channel<SaveSuggestions>(Channel.UNLIMITED)
        val source = suggestions(codices)

        backgroundScope.launch { source.observe(held, null, 2).collect(shown::send) }

        val suggestions = shown.receive()
        assertEquals("Cats", suggestions.savedIn?.name)
        assertEquals(listOf("Dogs"), suggestions.targets.map { it.name })
    }

    @Test fun `a Library read that failed is read again, and the post's Codex is named once it succeeds (ADR 0296)`() = runTest {
        val stored = InMemoryCodexRepository()
        var failures = 2
        val codices = object : CodexRepository by stored {
            override fun observeLibrarySnapshot(scope: LibraryScope): Flow<LibrarySnapshot> = flow {
                check(failures-- <= 0) { "disk" }
                emitAll(stored.observeLibrarySnapshot(scope))
            }
        }
        val held = testPost(sourcePostId = "held")
        codices.ensureCodex("cats", "Cats")
        codices.addItem("cats", held)
        val shown = Channel<SaveSuggestions>(Channel.UNLIMITED)

        backgroundScope.launch { suggestions(codices).observe(held, null, 2).collect(shown::send) }

        while (shown.receive().savedIn?.name != "Cats") Unit
    }

    @Test fun `a Codex being deleted is neither offered nor named as holding the post`() = runTest {
        val codices = InMemoryCodexRepository()
        val held = testPost(sourcePostId = "held")
        listOf("cats", "dogs", "owls").forEach { codices.ensureCodex(it, it) }
        codices.addItem("cats", held)
        val shown = Channel<SaveSuggestions>(Channel.UNLIMITED)
        val source = suggestions(codices)

        backgroundScope.launch { source.observe(held, null, 2, hidden = setOf("cats", "dogs")).collect(shown::send) }

        val suggestions = shown.receive()
        assertNull(suggestions.savedIn)
        assertEquals(listOf("owls"), suggestions.targets.map { it.name })
    }

    @Test fun `saved-in and last-saved match a scan of every Codex's items under random saves and removals (ADR 0296)`() = runTest {
        val codices = InMemoryCodexRepository()
        val ids = (1..4).map { "codex-$it" }.onEach { codices.ensureCodex(it, it) } + ProfileLibraryIds.codex("other", "theirs")
        codices.ensureCodex(ids.last(), "theirs")
        val profileId = InMemorySettingsRepository().observeSettings().first().activeProfileId
        val posts = (1..6).map { testPost(sourcePostId = "p$it") }
        val source = suggestions(codices)
        val shown = posts.associateWith { post ->
            MutableStateFlow<Shown?>(null).also { latest ->
                backgroundScope.launch {
                    source.observe(post, null, ids.size).collect { found -> latest.value = Shown(found.savedIn?.name, found.targets.map { it.name }) }
                }
            }
        }
        val random = Random(741)
        val now = System.currentTimeMillis()
        repeat(120) { step ->
            val codex = ids.random(random)
            val post = posts.random(random)
            if (random.nextInt(3) == 0) codices.removeItems(codex, setOf(post.id))
            else codices.restoreItems(listOf(CodexItem(codex, post.id, now - random.nextInt(1_000) * 1_000L)), listOf(post))

            val expected = scanned(codices, ids, profileId, posts)
            val settled = withContext(Dispatchers.Default) {
                withTimeoutOrNull(5_000) { shown.forEach { (shownPost, latest) -> latest.first { it == expected.getValue(shownPost) } } }
            }
            if (settled == null) assertEquals("step $step", expected, shown.mapValues { (_, latest) -> latest.value })
        }
    }

    @Test fun `a warmed source answers the first open from memory, with no Library read left to wait for (ADR 0309)`() = runTest {
        val stored = InMemoryCodexRepository()
        var closed = false
        val reading = MutableStateFlow(0)
        fun <T> gated(flow: Flow<T>): Flow<T> = flow {
            if (closed) awaitCancellation()
            reading.update { it + 1 }
            try {
                emitAll(flow)
            } finally {
                reading.update { it - 1 }
            }
        }
        val codices = object : CodexRepository by stored {
            override fun observeCodices() = gated(stored.observeCodices())
            override fun observeLibrarySnapshot(scope: LibraryScope) = gated(stored.observeLibrarySnapshot(scope))
        }
        stored.ensureCodex("cats", "Cats")
        stored.addItem("cats", testPost(sourcePostId = "cat", canonicalTags = listOf("cat")))
        val source = suggestions(codices)

        source.warm()
        advanceTimeBy(10_000)
        runCurrent()
        awaitIdle(reading)
        closed = true
        val first = withContext(Dispatchers.Default) {
            withTimeoutOrNull(5_000) { source.observe(testPost(sourcePostId = "incoming", canonicalTags = listOf("cat")), null, 2).first() }
        }

        assertEquals(listOf("Cats"), first?.targets?.map { it.name })
    }

    @Test fun `a warmed source never suggests the Codices of a profile that is no longer active (ADR 0309)`() = runTest {
        val stored = InMemoryCodexRepository()
        val settings = InMemorySettingsRepository()
        val first = settings.observeSettings().first().activeProfileId
        val second = settings.addRecommendationProfile("Second").profileId
        settings.setActiveProfile(first)
        val released = CompletableDeferred<Unit>()
        var holding = false
        val reading = MutableStateFlow(0)
        val codices = object : CodexRepository by stored {
            override fun observeLibrarySnapshot(scope: LibraryScope): Flow<LibrarySnapshot> = flow {
                if (holding) released.await()
                reading.update { it + 1 }
                try {
                    emitAll(stored.observeLibrarySnapshot(scope))
                } finally {
                    reading.update { it - 1 }
                }
            }
        }
        val mine = ProfileLibraryIds.codex(first, "mine")
        val theirs = ProfileLibraryIds.codex(second, "theirs")
        stored.ensureCodex(mine, "Mine")
        stored.ensureCodex(theirs, "Theirs")
        val dispatcher = StandardTestDispatcher(testScheduler)
        val collection = CodexCollectionSource(codices, folder.root, InMemoryCacheRepository(), dispatcher)
        val activeProfile = settings.observeSettings().map { it.activeProfileId }
        val relevance = CodexSaveRelevanceLoader(codices, backgroundScope, dispatcher, observeLibrary = { collection.observeSavedLibrary(activeProfile, it) })
        val source = SaveSuggestionSource(codices, settings, collection, relevance, SearchSaveMemory(), backgroundScope, dispatcher)

        source.warm()
        advanceTimeBy(10_000)
        runCurrent()
        awaitIdle(reading)
        holding = true
        settings.setActiveProfile(second)
        val shown = Channel<List<String>>(Channel.UNLIMITED)
        backgroundScope.launch {
            source.observe(testPost(sourcePostId = "incoming"), null, 2).collect { found -> shown.send(found.targets.map { it.name }) }
        }

        assertEquals(null, withContext(Dispatchers.Default) { withTimeoutOrNull(1_000) { shown.receive() } })
        released.complete(Unit)
        assertEquals(listOf("Theirs"), withContext(Dispatchers.Default) { withTimeoutOrNull(5_000) { shown.receive() } })
    }

    @Test fun `opens settle on a scan of the Library however warm-ups, edits and idle time interleave (ADR 0309)`() = runTest {
        val codices = InMemoryCodexRepository()
        val ids = (1..3).map { "codex-$it" }.onEach { codices.ensureCodex(it, it) }
        val profileId = InMemorySettingsRepository().observeSettings().first().activeProfileId
        val posts = (1..4).map { testPost(sourcePostId = "p$it") }
        val source = suggestions(codices)
        val random = Random(301)
        val now = System.currentTimeMillis()
        var warming: Job? = null
        repeat(150) { step ->
            when (random.nextInt(5)) {
                0 -> warming = backgroundScope.launch { source.warm() }
                1 -> warming?.cancel()
                2 -> advanceTimeBy(random.nextLong(10_000))
                3 -> {
                    val codex = ids.random(random)
                    val post = posts.random(random)
                    if (random.nextBoolean()) codices.removeItems(codex, setOf(post.id))
                    else codices.restoreItems(listOf(CodexItem(codex, post.id, now - random.nextInt(1_000) * 1_000L)), listOf(post))
                }
                else -> {
                    val post = posts.random(random)
                    val expected = scanned(codices, ids, profileId, posts).getValue(post)
                    val shown = withContext(Dispatchers.Default) {
                        withTimeoutOrNull(5_000) {
                            source.observe(post, null, ids.size)
                                .map { found -> Shown(found.savedIn?.name, found.targets.map { it.name }) }
                                .first { it == expected }
                        }
                    }
                    assertEquals("step $step", expected, shown)
                }
            }
            runCurrent()
        }
    }

    private suspend fun scanned(codices: CodexRepository, ids: List<String>, profileId: String, posts: List<Post>): Map<Post, Shown> {
        val targets = codices.observeCodices().first().filter { codexTakesSaves(it.codexId, profileId) }
        val items = ids.filter { codexTakesSaves(it, profileId) }.associateWith { codices.observeCodexItems(it).first() }
        return posts.associateWith { post ->
            val containing = items.filterValues { held -> held.any { it.postId == post.id } }.keys
            val ranked = rankSaveTargets(targets, profileId, containing, lastSavedAt = latestSaveTimes(items))
            Shown(ranked.savedIn?.name, ranked.suggestions.map { it.name })
        }
    }

    private fun TestScope.suggestions(codices: CodexRepository): SaveSuggestionSource {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val collection = CodexCollectionSource(codices, folder.root, InMemoryCacheRepository(), dispatcher)
        val relevance = CodexSaveRelevanceLoader(codices, backgroundScope, dispatcher, observeLibrary = collection::observeSavedLibrary)
        return SaveSuggestionSource(codices, InMemorySettingsRepository(), collection, relevance, SearchSaveMemory(), backgroundScope, dispatcher)
    }

    private suspend fun awaitIdle(reading: Flow<Int>) {
        withContext(Dispatchers.Default) { withTimeoutOrNull(5_000) { reading.first { it == 0 } } }
            ?: error("the warm-up's reads never stopped")
    }

    private data class Shown(val savedIn: String?, val targets: List<String>)
}
