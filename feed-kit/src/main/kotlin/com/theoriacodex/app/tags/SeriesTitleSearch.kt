package com.theoriacodex.app.tags

import androidx.compose.runtime.staticCompositionLocalOf
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.tags.normalizedPostTermOrNull

val LocalSeriesTitleSearch = staticCompositionLocalOf<((String) -> Unit)?> { null }

private const val NO_SERIES_PLACEHOLDER = "original"

internal fun Post.seriesTitleTerms(): Set<SearchTerm> = taxonomy
    .filter { term -> (term.facet == SearchFacet.SERIES || term.namesSeries) && !term.value.trim().equals(NO_SERIES_PLACEHOLDER, ignoreCase = true) }
    .mapNotNullTo(HashSet()) { term -> term.toSearchTerm().normalizedPostTermOrNull() }

internal fun seriesTitleActions(term: SearchTerm, seriesTerms: Set<SearchTerm>, find: ((String) -> Unit)?): List<TagChipAction> {
    if (find == null || term !in seriesTerms) return emptyList()
    val title = term.value.replace('_', ' ')
    return listOf(TagChipAction("Find $title in Series") { find(title) })
}
