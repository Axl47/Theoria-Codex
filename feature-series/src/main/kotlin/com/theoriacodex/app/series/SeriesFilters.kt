package com.theoriacodex.app.series

import com.theoriacodex.domain.coroutines.SoleJob
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.series.Inclusion
import com.theoriacodex.domain.series.SeriesFilter
import com.theoriacodex.domain.series.SeriesSource
import com.theoriacodex.domain.series.changedFrom
import com.theoriacodex.domain.series.withChoices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

internal class SeriesFilters(scope: CoroutineScope) {
    private val load = SoleJob(scope)
    private val mutableSheet = MutableStateFlow<FilterSheetState?>(null)
    val sheet: StateFlow<FilterSheetState?> = mutableSheet

    fun open(source: SeriesSource, showing: BrowseKind) {
        val applied = showing as? BrowseKind.Filtered
        load.cancel()
        mutableSheet.value = FilterSheetState(text = applied?.text.orEmpty())
        load.launchReplacing {
            val defaults = runCatchingExceptionsPreservingCancellation { source.filters() }.getOrElse { emptyList() }
            ensureActive()
            mutableSheet.update { it?.copy(defaults = defaults, draft = defaults.withChoices(applied?.filters.orEmpty())) }
        }
    }

    fun edit(edit: (FilterSheetState) -> FilterSheetState) {
        mutableSheet.update { it?.let(edit) }
    }

    fun close() {
        load.cancel()
        mutableSheet.value = null
    }

    fun apply(showing: BrowseKind?): BrowseKind? {
        val sheet = mutableSheet.value ?: return null
        close()
        val applied = showing as? BrowseKind.Filtered
        val query = sheet.text.trim()
        return if (sheet.draft != null) {
            BrowseKind.Filtered(query, sheet.draft, sheet.draft.changedFrom(sheet.defaults.orEmpty()))
        } else {
            BrowseKind.Filtered(query, applied?.filters.orEmpty(), applied?.changed ?: 0)
        }
    }
}

internal fun BrowseKind.searching(text: String): BrowseKind {
    val query = text.trim()
    val applied = this as? BrowseKind.Filtered
    return if (query.isEmpty() && (applied == null || applied.changed == 0)) {
        BrowseKind.Popular
    } else {
        BrowseKind.Filtered(query, applied?.filters.orEmpty(), applied?.changed ?: 0)
    }
}

internal suspend fun SeriesSource.genreKind(genre: String): BrowseKind {
    val defaults = runCatchingExceptionsPreservingCancellation { filters() }.getOrElse { emptyList() }
    val matched = defaults.selectingGenre(genre) ?: return BrowseKind.Filtered(genre.trim(), emptyList(), changed = 0)
    return BrowseKind.Filtered("", matched, matched.changedFrom(defaults))
}

internal fun List<SeriesFilter>.selectingGenre(genre: String): List<SeriesFilter>? {
    val needle = genre.trim()
    if (needle.isEmpty()) return null
    var matched = false
    fun apply(filters: List<SeriesFilter>): List<SeriesFilter> = filters.map { filter ->
        if (matched) filter else matchGenreFilter(filter, needle, ::apply)?.also { matched = true } ?: filter
    }
    return apply(this).takeIf { matched }
}

private fun matchGenreFilter(
    filter: SeriesFilter,
    needle: String,
    recurse: (List<SeriesFilter>) -> List<SeriesFilter>,
): SeriesFilter? = when (filter) {
    is SeriesFilter.Check -> filter.takeIf { it.name.equals(needle, ignoreCase = true) }?.copy(checked = true)
    is SeriesFilter.TriState -> filter.takeIf { it.name.equals(needle, ignoreCase = true) }?.copy(state = Inclusion.INCLUDE)
    is SeriesFilter.Select -> filter.options.indexOfFirst { it.equals(needle, ignoreCase = true) }
        .takeIf { it >= 0 }
        ?.let { filter.copy(selected = it) }
    is SeriesFilter.Group -> recurse(filter.filters).takeIf { it != filter.filters }?.let { filter.copy(filters = it) }
    else -> null
}
