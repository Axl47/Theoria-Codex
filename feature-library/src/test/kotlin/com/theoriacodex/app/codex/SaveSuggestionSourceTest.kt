package com.theoriacodex.app.codex

import com.theoriacodex.app.search.state.emptySearchQuery
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.InMemoryCacheRepository
import com.theoriacodex.data.repository.InMemoryCodexRepository
import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.domain.model.SearchTerm
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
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
}
