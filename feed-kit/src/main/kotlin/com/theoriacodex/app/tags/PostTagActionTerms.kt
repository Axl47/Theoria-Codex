package com.theoriacodex.app.tags

import com.theoriacodex.app.search.searchScopeLabel
import com.theoriacodex.domain.adapter.FacetedSearchScope
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTagType
import com.theoriacodex.domain.model.GENERAL_TAG_NAMESPACE
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.tags.normalizedPostTermOrNull
import com.theoriacodex.domain.tags.postTagTerms

internal data class PostActionTermGroup(
    val label: String,
    val terms: List<SearchTerm>,
)

internal fun postActionSuppliedCounts(post: Post): Map<SearchTerm, Int> = buildMap {
    post.taxonomy.forEach { taxonomy ->
        val term = taxonomy.toSearchTerm().normalizedPostTermOrNull()
        val count = taxonomy.count?.takeIf { it >= 0 }
        if (term != null && count != null) put(term, count)
    }
}

internal fun Post.tagTranslations(): Map<String, String> =
    taxonomy.mapNotNull { term -> term.translation?.let { term.value to it } }.toMap()

internal fun postTagChipLabel(value: String, translation: String?): String =
    translation?.let { "$it · $value" } ?: value

fun postActionTerms(post: Post): List<SearchTerm> = postTagTerms(post)

internal fun postActionTermGroups(post: Post): List<PostActionTermGroup> =
    tagTypeSections(postActionTerms(post)) { it }.map { (label, terms) -> PostActionTermGroup(label, terms) }

fun <T> tagTypeSections(items: List<T>, term: (T) -> SearchTerm): List<Pair<String, List<T>>> =
    items.groupBy { term(it).tagType }
        .entries
        .sortedWith(
            compareBy<Map.Entry<SearchTagType, List<T>>> { postTagFacetOrder.indexOf(it.key.facet) }
                .thenBy { namespaceOrder(it.key.sourceNamespace) }
                .thenBy { it.key.sourceNamespace.orEmpty() },
        )
        .map { (type, members) -> searchScopeLabel(FacetedSearchScope(type.facet, type.sourceNamespace)) to members }

internal fun generalPostActionTags(post: Post): List<String> {
    return postActionTerms(post)
        .filter(SearchTerm::isGeneralTag)
        .map(SearchTerm::value)
        .distinct()
}

private fun namespaceOrder(namespace: String?): Int = when (namespace) {
    null, GENERAL_TAG_NAMESPACE -> 0
    "female" -> 1
    "male" -> 2
    else -> 3
}

val postTagFacetOrder = listOf(
    SearchFacet.ARTIST,
    SearchFacet.SERIES,
    SearchFacet.CHARACTER,
    SearchFacet.TAG,
    SearchFacet.GROUP,
    SearchFacet.TYPE,
    SearchFacet.LANGUAGE,
)
