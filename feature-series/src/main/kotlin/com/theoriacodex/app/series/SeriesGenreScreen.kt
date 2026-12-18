package com.theoriacodex.app.series

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.domain.series.SeriesId

@Composable
fun SeriesGenreScreen(
    viewModel: SeriesGenreViewModel,
    onBack: () -> Unit,
    onOpenSeries: (SeriesId) -> Unit,
    modifier: Modifier = Modifier,
    oldSearchBar: Boolean = false,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val followedIds by viewModel.followedIds.collectAsStateWithLifecycle()
    LaunchedEffect(state.sourceGone) { if (state.sourceGone) onBack() }
    val results = state.results ?: return
    DedicatedSourceSearchView(
        dedicated = results,
        followedIds = followedIds,
        supportsLatest = state.supportsLatest,
        oldSearchBar = oldSearchBar,
        onBack = onBack,
        onSearch = viewModel::search,
        onChoose = viewModel::choose,
        onFilter = viewModel::openFilters,
        onRetry = viewModel::retry,
        onMore = viewModel::more,
        onOpenSeries = { series -> viewModel.open(series, onOpenSeries) },
        modifier = modifier,
    )
    state.filterSheet?.let { sheet ->
        SeriesFilterSheet(results.source.name, sheet, viewModel::editFilters, onDismiss = viewModel::closeFilters, onSearch = viewModel::applyFilters)
    }
}
