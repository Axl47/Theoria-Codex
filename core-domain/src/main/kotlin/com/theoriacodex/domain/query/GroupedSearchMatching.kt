package com.theoriacodex.domain.query

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.tags.TagDialect
import com.theoriacodex.domain.tags.dialectTagKey
import com.theoriacodex.domain.tags.tagDialect

class IncludeTermMatcher(query: Query) {
    private val groups = query.effectiveIncludeTermGroups
    private val termsByKey: Map<TagDialect, Map<String, List<SearchTerm>>> = TagDialect.entries.associateWith { dialect ->
        groups.flatMap { it.terms }.distinct()
            .mapNotNull { term -> dialectTagKey(dialect, term.value).takeIf(String::isNotBlank)?.let { it to term } }
            .groupBy({ it.first }, { it.second })
    }

    val groupCount: Int get() = groups.size

    fun matches(post: Post): Boolean = matchedGroups(post) == groups.size

    fun matchedGroups(post: Post): Int {
        val matched = matchedTerms(post)
        return groups.count { group -> group.terms.any(matched::contains) }
    }

    private fun matchedTerms(post: Post): Set<SearchTerm> {
        val dialect = post.id.source.tagDialect
        val byKey = termsByKey.getValue(dialect)
        if (byKey.isEmpty()) return emptySet()
        val matched = HashSet<SearchTerm>()
        for (candidate in post.taxonomy) {
            byKey[dialectTagKey(dialect, candidate.value)]?.forEach { term ->
                if (term.facet == candidate.facet && term.sourceNamespace == candidate.sourceNamespace) matched += term
            }
        }
        fun addPlainTags(tags: List<String>) = tags.forEach { tag ->
            byKey[dialectTagKey(dialect, tag)]?.forEach { term -> if (term.isPlainTag) matched += term }
        }
        addPlainTags(post.canonicalTags)
        addPlainTags(post.rawTags)
        return matched
    }
}

private val SearchTerm.isPlainTag: Boolean get() = facet == SearchFacet.TAG && sourceNamespace == null
