package com.theoriacodex.app.search

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.theoriacodex.app.media.reconnections
import com.theoriacodex.app.related.RelatedPostsDiagnostics
import com.theoriacodex.app.related.RelatedPostsLoading
import com.theoriacodex.app.related.UnsupportedRelatedPostsLoader
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first

fun searchViewModelFactory(
    coordinator: SearchCoordinator,
    relatedPostsLoader: RelatedPostsLoading = UnsupportedRelatedPostsLoader,
    networkOnline: Flow<Boolean> = emptyFlow(),
    initial: SearchAction? = null,
): ViewModelProvider.Factory = viewModelFactory {
    initializer {
        val savedStateHandle = createSavedStateHandle()
        val persistence = if (initial == null) {
            HomeSearchPersistence(coordinator, savedStateHandle)
        } else {
            BranchSearchPersistence(coordinator, savedStateHandle)
        }
        SearchViewModel(
            coordinator = coordinator,
            persistence = persistence,
            relatedPostsLoader = relatedPostsLoader,
            reconnections = networkOnline.reconnections(),
            relatedPostsLog = RelatedPostsDiagnostics.logcat,
        ).also { if (initial != null) it.startBranch(initial) }
    }
}

internal suspend fun retrySearchAfterReconnect(
    state: StateFlow<SearchUiState>,
    retry: () -> Unit,
    retrySource: (SourceKey) -> Job?,
) {
    val settled = state.first { it.execution.activeRequestId == null }
    if (settled.content.error != null) {
        retry()
        return
    }
    settled.content.statuses.filter { it.retriesOnReconnect() }.forEach { status ->
        state.first { it.execution.activeRequestId == null }
        retrySource(status.source)?.join()
    }
}
