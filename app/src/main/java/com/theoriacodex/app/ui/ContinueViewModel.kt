package com.theoriacodex.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.app.resume.ContinueItem
import com.theoriacodex.app.resume.continueItem
import com.theoriacodex.data.repository.ReadingPositionRepository
import com.theoriacodex.data.repository.RecentsRepository
import com.theoriacodex.data.repository.SeriesRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

internal class ContinueViewModel(
    recents: RecentsRepository,
    readingPositions: ReadingPositionRepository,
    series: SeriesRepository?,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val refreshes = MutableStateFlow(0)

    val item: StateFlow<ContinueItem?> = combine(
        recents.observeWatchedPosts(), readingPositions.observe(), series?.observeResumable() ?: flowOf(null),
        recents.observeSearches(), refreshes,
    ) { watched, positions, resumable, searches, _ -> continueItem(watched, positions, resumable, searches, clock()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L, replayExpirationMillis = 0L), null)

    fun refresh() {
        refreshes.update { it + 1 }
    }
}
