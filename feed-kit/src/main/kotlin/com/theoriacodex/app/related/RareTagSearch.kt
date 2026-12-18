package com.theoriacodex.app.related

import com.theoriacodex.app.search.TagCountCoordinator
import com.theoriacodex.domain.adapter.SourceAdapter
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
import com.theoriacodex.domain.query.withinTermLimit
import com.theoriacodex.domain.tags.isFileTag
import com.theoriacodex.domain.tags.isImageTextTag
import com.theoriacodex.domain.tags.normalizeMatchToken
import com.theoriacodex.domain.tags.postTagTerms
import com.theoriacodex.domain.vision.PictureLook
import com.theoriacodex.domain.vision.PictureTags
import com.theoriacodex.domain.vision.PredictedTagUse

internal class RareTagSearch(
    private val tagCounts: TagCountCoordinator?,
    private val pictures: PictureTags,
) {
    suspend fun posts(adapter: SourceAdapter, seed: Post): List<Post> {
        val tags = rarest(seed)
        val queries = listOf(tags, tags.take(1), tags.drop(1))
            .filter(List<SearchTerm>::isNotEmpty)
            .map { terms -> query(adapter, terms) }
            .distinct()
        val found = LinkedHashMap<PostId, Post>()
        for (query in queries) {
            if (found.size >= ENOUGH) break
            val page = runCatchingPreservingCancellation { adapter.search(query, null) }
                .getOrElse { error -> if (found.isEmpty()) throw error else null }
            page?.items.orEmpty().forEach { post -> if (post.id != seed.id) found.putIfAbsent(post.id, post) }
        }
        return found.values.toList()
    }

    private fun query(adapter: SourceAdapter, terms: List<SearchTerm>): Query = Query(
        mode = QueryMode.Source(adapter.sourceKey),
        includeTermGroups = terms.map(SearchTermGroup::single),
        excludeTerms = emptyList(),
        sort = SortMode.NEWEST,
        dateRange = null,
        minScore = null,
        media = MediaFilter.ANY,
    ).withinTermLimit(adapter.capabilities.searchTermLimit)

    private suspend fun rarest(seed: Post): List<SearchTerm> {
        val own = postTagTerms(seed).filter { it.facet in TELLING_FACETS }.telling(seed)
        val predicted = pictures.known(seed.id)
            ?: if (own.size < TAGS) (pictures.look(seed) as? PictureLook.Seen)?.tags else null
        val terms = (own + predicted.orEmpty().filter { it.counts(PredictedTagUse.EVIDENCE) }.map { SearchTerm(it.tag) }.telling(seed))
            .distinctBy { normalizeMatchToken(it.value) }
        if (terms.size <= 1) return terms
        val known = seed.taxonomy.mapNotNull { term -> term.count?.let { normalizeMatchToken(term.value) to it } }.toMap()
        val unknown = terms.filter { normalizeMatchToken(it.value) !in known }.take(MAX_COUNT_LOOKUPS).map(SearchTerm::value)
        val looked = if (unknown.isEmpty()) emptyMap() else tagCounts?.fetch(seed.id.source, unknown).orEmpty()
        val counted = terms.map { term -> term to (known[normalizeMatchToken(term.value)] ?: looked[term.value.trim()]) }
            .filter { (_, count) -> count == null || count > 1 }
        val (tiny, usable) = counted.partition { (_, count) -> count != null && count < FILLING_COUNT }
        val ordered = usable.sortedWith(compareBy({ (_, count) -> count ?: Int.MAX_VALUE }, { (term, _) -> term.facet == SearchFacet.TAG })) +
            tiny.sortedByDescending { (_, count) -> count }
        return ordered.take(TAGS).map { (term, _) -> term }
    }

    private fun List<SearchTerm>.telling(seed: Post): List<SearchTerm> {
        val creators = (seed.creatorProfiles.map { it.displayName } + listOfNotNull(seed.authorName)).mapTo(HashSet(), ::normalizeMatchToken)
        return filter { term ->
            val token = normalizeMatchToken(term.value)
            token.isNotEmpty() && !token.startsWith("-") && token !in creators && !isFileTag(token) && !isImageTextTag(token)
        }
    }

    private companion object {
        const val TAGS = 2
        const val ENOUGH = 6
        const val FILLING_COUNT = 10
        const val MAX_COUNT_LOOKUPS = 24
        val TELLING_FACETS = setOf(SearchFacet.TAG, SearchFacet.CHARACTER, SearchFacet.SERIES)
    }
}
