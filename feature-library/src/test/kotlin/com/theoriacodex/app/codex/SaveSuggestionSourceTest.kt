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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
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
        val source = suggestions(codices, backgroundScope)

        backgroundScope.launch { source.observe(held, null, 2).collect(shown::send) }

        val suggestions = shown.receive()
        assertEquals("Cats", suggestions.savedIn?.name)
        assertEquals(listOf("Dogs"), suggestions.targets.map { it.name })
    }

    @Test fun `saved-in and last-saved match a scan of every Codex's items under random saves and removals (ADR 0296)`() = runTest {
        val codices = InMemoryCodexRepository()
        val ids = (1..4).map { "codex-$it" }.onEach { codices.ensureCodex(it, it) } + ProfileLibraryIds.codex("other", "theirs")
        codices.ensureCodex(ids.last(), "theirs")
        val profileId = InMemorySettingsRepository().observeSettings().first().activeProfileId
        val posts = (1..6).map { testPost(sourcePostId = "p$it") }
        val source = suggestions(codices, backgroundScope)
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

    @Test fun `a warmed source answers the first open from memory, with no Library read left to wait for (ADR 0301)`() = runTest {
        val stored = InMemoryCodexRepository()
        var closed = false
        fun <T> gated(flow: Flow<T>): Flow<T> = flow {
            if (closed) awaitCancellation()
            emitAll(flow)
        }
        val codices = object : CodexRepository by stored {
            override fun observeCodices() = gated(stored.observeCodices())
            override fun observeLibrarySnapshot(scope: LibraryScope) = gated(stored.observeLibrarySnapshot(scope))
        }
        stored.ensureCodex("cats", "Cats")
        stored.addItem("cats", testPost(sourcePostId = "cat", canonicalTags = listOf("cat")))
        val source = suggestions(codices, backgroundScope)

        source.warm()
        advanceTimeBy(10_000)
        runCurrent()
        closed = true
        val first = withContext(Dispatchers.Default) {
            withTimeoutOrNull(5_000) { source.observe(testPost(sourcePostId = "incoming", canonicalTags = listOf("cat")), null, 2).first() }
        }

        assertEquals(listOf("Cats"), first?.targets?.map { it.name })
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

    private fun suggestions(codices: CodexRepository, scope: CoroutineScope): SaveSuggestionSource {
        val collection = CodexCollectionSource(codices, folder.root, InMemoryCacheRepository())
        val relevance = CodexSaveRelevanceLoader(codices, scope, observeLibrary = collection::observeSavedLibrary)
        return SaveSuggestionSource(codices, InMemorySettingsRepository(), collection, relevance, SearchSaveMemory(), scope)
    }

    private data class Shown(val savedIn: String?, val targets: List<String>)
}
