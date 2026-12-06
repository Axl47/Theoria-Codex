package com.theoriacodex.app.tags

import androidx.compose.runtime.staticCompositionLocalOf
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm

val LocalSeriesTitleSearch = staticCompositionLocalOf<((String) -> Unit)?> { null }

private const val NO_SERIES_PLACEHOLDER = "original"

internal fun seriesTitleActions(term: SearchTerm, find: ((String) -> Unit)?): List<TagChipAction> {
    if (find == null || term.facet != SearchFacet.SERIES || term.value.equals(NO_SERIES_PLACEHOLDER, ignoreCase = true)) return emptyList()
    val title = term.value.replace('_', ' ')
    return listOf(TagChipAction("Find $title in Series") { find(title) })
}
