package com.theoriacodex.app.tags

import androidx.compose.runtime.staticCompositionLocalOf
import com.theoriacodex.domain.model.SearchTerm

val LocalSeriesTitleSearch = staticCompositionLocalOf<((String) -> Unit)?> { null }

internal fun seriesTitleActions(term: SearchTerm, seriesTerms: Set<SearchTerm>, find: ((String) -> Unit)?): List<TagChipAction> {
    if (find == null || term !in seriesTerms) return emptyList()
    val title = term.value.replace('_', ' ')
    return listOf(TagChipAction("Find $title in Series") { find(title) })
}
