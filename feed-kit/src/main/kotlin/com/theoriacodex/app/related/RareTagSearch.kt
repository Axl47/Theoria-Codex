package com.theoriacodex.app.related

import com.theoriacodex.app.search.SearchTermCountCoordinator
import com.theoriacodex.app.search.TagCountCoordinator
import com.theoriacodex.app.source.PostResolutionFlights
import com.theoriacodex.domain.adapter.FacetedSearchSourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.adapter.TagCountLookupSourceAdapter
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.MediaFilter
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SearchTermGroup
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.query.withinTermLimit
import com.theoriacodex.domain.tags.isFileTag
import com.theoriacodex.domain.tags.isImageTextTag
import com.theoriacodex.domain.tags.isSeriesPlaceholder
import com.theoriacodex.domain.tags.normalizeMatchToken
import com.theoriacodex.domain.tags.postTagTerms
import com.theoriacodex.domain.tags.sourceTagKey
import com.theoriacodex.domain.tags.UNIVERSAL_WATCHED_SHARE
import com.theoriacodex.domain.vision.PictureLook
import com.theoriacodex.domain.vision.PictureTags
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagUse

internal class RareTagSearch(
    private val registry: SourceAdapterRegistry,
    private val tagCounts: TagCountCoordinator?,
    private val pictures: PictureTags,
    private val resolutions: PostResolutionFlights,
) {
    private val typedTerms = SearchTermCountCoordinator(registry)

    suspend fun posts(adapter: SourceAdapter, seed: Post): List<Post> {
        val tags = rarest(adapter, seed)
        val queries = listOf(tags, tags.take(1), tags.drop(1))
            .filter(List<SearchTerm>::isNotEmpty)
            .map { terms -> query(adapter, terms) }
            .distinct()
        val found = LinkedHashMap<PostId, Post>()
        var failure: Throwable? = null
        var answered = false
        for (query in queries) {
            if (found.size >= ENOUGH) break
            runCatchingPreservingCancellation { registry.unifiedOrchestrator().searchSource(adapter, query, null) }
                .onSuccess { page ->
                    answered = true
                    page.items.forEach { post -> found.putIfAbsent(post.id, post) }
                }
                .onFailure { error -> failure = failure ?: error }
        }
        if (!answered) failure?.let { throw it }
        return found.values.toList()
    }

    private fun query(adapter: SourceAdapter, terms: List<SearchTerm>): Query = Query(
        mode = QueryMode.Source(adapter.sourceKey),
        includeTermGroups = terms.map(SearchTermGroup::single),
        excludeTerms = emptyList(),
        sort = SortMode.NEWEST,
        dateRange = null,
        media = MediaFilter.ANY,
    ).withinTermLimit(adapter.capabilities.searchTermLimit)

    private suspend fun rarest(adapter: SourceAdapter, seed: Post): List<SearchTerm> {
        val read = if (postTagTerms(seed).isEmpty()) {
            runCatchingPreservingCancellation { resolutions.resolve(seed.id) { adapter.resolvePost(seed.id) } }
        } else null
        val post = read?.getOrNull() ?: seed
        val rates = pictures.library.value.baseRates
        val own = postTagTerms(post).filter { it.facet in TELLING_FACETS }.telling(post)
        val predicted = pictures.known(post.id)
            ?: if (own.size < TAGS) (pictures.look(post) as? PictureLook.Seen)?.tags else null
        val borrowed = predicted.orEmpty()
            .filter { it.counts(PredictedTagUse.EVIDENCE) && (rates[normalizeMatchToken(it.tag)] ?: 0.0) < UNIVERSAL_WATCHED_SHARE }
            .map { it.term(post.id.source) }
            .telling(post)
        val ownKeys = own.mapTo(HashSet()) { it.key() }
        val ownValues = own.mapTo(HashSet()) { normalizeMatchToken(it.value) }
        val terms = (own + borrowed.filter { normalizeMatchToken(it.value) !in ownValues }).distinctBy { it.key() }
        if (terms.isEmpty()) read?.exceptionOrNull()?.let { throw it }
        if (terms.size <= 1) return terms
        val counts = counts(adapter, post, terms)
        val (counted, uncounted) = terms.partition { counts[it.key()] != null }
        val (tiny, usable) = counted.filter { counts.getValue(it.key()) > 1 }.partition { counts.getValue(it.key()) < FILLING_COUNT }
        val ordered = usable.sortedBy { counts.getValue(it.key()) } +
            tiny.sortedByDescending { counts.getValue(it.key()) } +
            uncounted.sortedWith(
                compareBy(
                    { term -> term.key() !in ownKeys },
                    { term -> rates[normalizeMatchToken(term.value)] ?: 0.0 },
                    { term -> FACET_ORDER.indexOf(term.facet) },
                ),
            )
        return ordered.take(TAGS)
    }

    private suspend fun counts(adapter: SourceAdapter, post: Post, terms: List<SearchTerm>): Map<TermKey, Int> {
        val known = post.taxonomy.mapNotNull { term -> term.count?.let { term.toSearchTerm().key() to it } }.toMap()
        val unknown = terms.filter { it.key() !in known }
        val (general, typed) = unknown.partition { it.isGeneralTag || adapter !is FacetedSearchSourceAdapter }
        val generalCounts = if (general.isEmpty() || adapter !is TagCountLookupSourceAdapter) emptyMap() else {
            tagCounts?.fetch(post.id.source, general.map(SearchTerm::value)).orEmpty()
        }
        val typedCounts = if (typed.isEmpty()) emptyMap() else typedTerms.fetch(post.id.source, typed)
        return known + general.mapNotNull { term -> generalCounts[term.value.trim()]?.let { term.key() to it } } +
            typed.mapNotNull { term -> typedCounts[term]?.let { term.key() to it } }
    }

    private fun PredictedTag.term(source: SourceKey): SearchTerm = SearchTerm(
        value = sourceTagKey(source, tag),
        facet = if (kind == PredictedTag.Kind.CHARACTER) SearchFacet.CHARACTER else SearchFacet.TAG,
    )

    private fun List<SearchTerm>.telling(seed: Post): List<SearchTerm> {
        val creators = (seed.creatorProfiles.map { it.displayName } + listOfNotNull(seed.authorName)).mapTo(HashSet(), ::normalizeMatchToken)
        return filter { term ->
            val token = normalizeMatchToken(term.value)
            token.isNotEmpty() && !token.startsWith("-") && token !in creators && !isFileTag(token) && !isImageTextTag(token) &&
                !isSeriesPlaceholder(token)
        }
    }

    private fun SearchTerm.key(): TermKey = TermKey(facet, sourceNamespace?.trim()?.lowercase(), normalizeMatchToken(value))

    private data class TermKey(val facet: SearchFacet, val namespace: String?, val value: String)

    private companion object {
        const val TAGS = 2
        const val ENOUGH = 6
        const val FILLING_COUNT = 10
        val FACET_ORDER = listOf(SearchFacet.CHARACTER, SearchFacet.TAG, SearchFacet.SERIES)
        val TELLING_FACETS = FACET_ORDER.toSet()
    }
}
