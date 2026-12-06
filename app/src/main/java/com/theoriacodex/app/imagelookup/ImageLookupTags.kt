package com.theoriacodex.app.imagelookup

import com.theoriacodex.app.search.state.emptySearchQuery
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SearchTermGroup
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.query.SearchTermLimit
import com.theoriacodex.domain.tags.normalizeMatchToken
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagUse

internal data class LookupTag(val tag: PredictedTag, val selected: Boolean) {
    val label: String get() = tag.tag.replace('_', ' ')
}

internal fun lookupTags(predicted: List<PredictedTag>, baseRates: Map<String, Double>): List<LookupTag> {
    val evidence = predicted.filter { it.counts(PredictedTagUse.EVIDENCE) }
    val (characters, general) = evidence.partition { it.kind == PredictedTag.Kind.CHARACTER }
    fun distinctiveness(tag: PredictedTag): Double =
        tag.score / maxOf(baseRates[normalizeMatchToken(tag.tag)] ?: 1.0, MIN_BASE_RATE)
    val ordered = (characters.sortedByDescending(PredictedTag::score) + general.sortedByDescending(::distinctiveness)).take(MAX_TAGS)
    val preselected = characters.ifEmpty { listOfNotNull(general.maxByOrNull(::distinctiveness)) }.toSet()
    return ordered.map { LookupTag(it, it in preselected) }
}

internal fun List<LookupTag>.toggled(tag: PredictedTag): List<LookupTag> =
    map { if (it.tag == tag) it.copy(selected = !it.selected) else it }

internal fun List<LookupTag>.searchGroups(): List<SearchTermGroup> =
    filter(LookupTag::selected).map { SearchTermGroup.single(SearchTerm(value = it.tag.tag)) }

internal fun sourcesFitting(termCount: Int, sources: List<SourceKey>, limit: (SourceKey) -> SearchTermLimit?): List<SourceKey> {
    val sort = emptySearchQuery().sort
    return sources.filter { source -> limit(source)?.let { it.budgetFor(sort) >= termCount } ?: true }
}

private const val MAX_TAGS = 12

private const val MIN_BASE_RATE = 0.01
