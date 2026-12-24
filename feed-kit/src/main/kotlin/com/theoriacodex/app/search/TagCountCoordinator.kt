package com.theoriacodex.app.search

import java.util.concurrent.ConcurrentHashMap
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.adapter.TagCount
import com.theoriacodex.domain.adapter.TagCountLookupSourceAdapter
import com.theoriacodex.domain.adapter.TagKind
import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.adapter.TypedTagCountLookupSourceAdapter
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.sourceAutocompletePrefix
import com.theoriacodex.domain.tags.sourceTagKey
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class TagCountCoordinator(
    private val registry: SourceAdapterRegistry,
    private val store: TagSuggestionStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val timeoutMs: Long = 4_000L,
) {
    private val sourceLocks = ConcurrentHashMap<SourceKey, Mutex>()
    private val missingUntil = LinkedHashMap<Pair<SourceKey, String>, Long>()
    private val terms = SearchTermCountCoordinator(registry, clock, dispatcher, timeoutMs)

    fun kind(source: SourceKey, tag: String): TagKind? = store.kind(source, tag)

    suspend fun fetchTerms(source: SourceKey, requested: List<SearchTerm>): Map<SearchTerm, Int?> = terms.fetch(source, requested)

    suspend fun fetch(source: SourceKey, tags: List<String>, withKinds: Boolean = false): Map<String, Int?> =
        withContext(dispatcher) {
            val requested = tags.map(String::trim).filter(String::isNotBlank).distinct()
            val resolved = requested.associateWith { store.getCount(source, it) }.toMutableMap()
            val adapter = registry.adapterFor(source) as? TagCountLookupSourceAdapter ?: return@withContext resolved
            val asksKinds = withKinds && adapter is TypedTagCountLookupSourceAdapter
            val unanswered = { tag: String -> resolved[tag] == null || asksKinds && store.kind(source, tag) == null }
            sourceLocks.computeIfAbsent(source) { Mutex() }.withLock {
                withTimeoutOrNull(timeoutMs) { enrichCounts(source, requested, resolved, adapter, unanswered) }
            }
            resolved
        }

    private suspend fun enrichCounts(
        source: SourceKey,
        requested: List<String>,
        resolved: MutableMap<String, Int?>,
        adapter: TagCountLookupSourceAdapter,
        unanswered: (String) -> Boolean,
    ) {
        val missing = requested.filter { tag ->
            resolved[tag] = store.getCount(source, tag) ?: resolved[tag]
            unanswered(tag) && synchronized(missingUntil) {
                (missingUntil[source to sourceTagKey(source, tag)] ?: 0L) <= clock()
            }
        }
        if (missing.isEmpty()) return
        runCatchingPreservingCancellation {
            lookUp(adapter, missing.map { sourceAutocompletePrefix(source, it) }) { counts ->
                val indexed = counts.mapKeys { sourceTagKey(source, it.key) }
                if (counts.isNotEmpty()) store.put(source, counts.map { (tag, answer) ->
                    val kind = answer.kind ?: store.kind(source, tag)
                    TagSuggestion(tag, "tag_count_lookup", answer.count,
                        kind = kind ?: TagKind.GENERAL.takeIf { adapter is TypedTagCountLookupSourceAdapter })
                }, TagSuggestionOrigin.COUNT_LOOKUP)
                missing.forEach { tag ->
                    indexed[sourceTagKey(source, tag)]?.let { resolved[tag] = it.count }
                }
            }
        }.onSuccess { markMissing(source, missing.filter(unanswered)) }
    }

    private suspend fun lookUp(adapter: TagCountLookupSourceAdapter, tags: List<String>, onCounts: (Map<String, TagCount>) -> Unit) =
        if (adapter is TypedTagCountLookupSourceAdapter) adapter.fetchTagCountsWithKinds(tags, onCounts)
        else adapter.fetchTagCountsIncrementally(tags) { counts -> onCounts(counts.mapValues { TagCount(it.value) }) }

    private fun markMissing(source: SourceKey, tags: List<String>) = synchronized(missingUntil) {
        tags.forEach { missingUntil[source to sourceTagKey(source, it)] = clock() + 60_000L }
        while (missingUntil.size > 2_000) missingUntil.remove(missingUntil.keys.first())
    }
}
