package com.theoriacodex.app.series

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SourceResults(
    val source: SeriesSourceListing,
    val kind: BrowseKind,
)

data class SeriesSourceResultsState(
    val results: SourceResults? = null,
    val supportsLatest: Boolean = false,
    val filterSheet: FilterSheetState? = null,
    val sourceGone: Boolean = false,
)

class SeriesSourceResultsViewModel(
    private val key: SourceKey,
    private val genre: String?,
    private val repository: SeriesRepository,
    loadSources: suspend () -> List<SeriesSource>,
    sourcesChanged: Flow<*> = flowOf(Unit),
    private val query: String = "",
    private val handover: SourceResultsHandover? = null,
) : ViewModel() {
    private val listing = PagedListing(viewModelScope)
    private val filters = SeriesFilters(viewModelScope)
    private val sources = MutableStateFlow<List<SeriesSource>?>(null)
    private var chosen: BrowseKind? = null

    val state: StateFlow<SeriesSourceResultsState> = combine(sources, listing.state, filters.sheet) { all, paged, sheet ->
        SeriesSourceResultsState(
            results = paged?.let { SourceResults(it.source.listed(all.orEmpty(), it), it.kind) },
            supportsLatest = paged?.source?.supportsLatest == true,
            filterSheet = sheet,
            sourceGone = all != null && all.none { it.key == key },
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, SeriesSourceResultsState())

    val followedIds: StateFlow<Set<SeriesId>> = repository.observeFollowedIds()
        .map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    init {
        viewModelScope.launch { sourcesChanged.collectLatest { show(loadSources()) } }
    }

    fun choose(kind: BrowseKind) {
        val source = listing.state.value?.source ?: return
        chosen = kind
        listing.start(source, kind)
    }

    fun search(text: String) {
        choose((listing.state.value ?: return).kind.searching(text))
    }

    fun retry() = listing.retry()

    fun more() = listing.more()

    fun openFilters() {
        val open = listing.state.value ?: return
        filters.open(open.source, open.kind)
    }

    fun editFilters(edit: (FilterSheetState) -> FilterSheetState) = filters.edit(edit)

    fun closeFilters() = filters.close()

    fun applyFilters() {
        choose(filters.apply(listing.state.value?.kind) ?: return)
    }

    fun open(series: Series, opened: (SeriesId) -> Unit) {
        viewModelScope.launch {
            repository.store(series)
            opened(series.id)
        }
    }

    private fun show(loaded: List<SeriesSource>) {
        sources.value = loaded
        val source = loaded.firstOrNull { it.key == key }
        if (source != null && listing.state.value?.source === source) return
        filters.close()
        if (source == null) return listing.close()
        chosen?.let { return listing.start(source, it) }
        if (genre != null) return listing.start(source) { source.genreKind(genre) }
        listing.start(source, BrowseKind.Popular.searching(query), handover?.take(key, query))
    }
}
