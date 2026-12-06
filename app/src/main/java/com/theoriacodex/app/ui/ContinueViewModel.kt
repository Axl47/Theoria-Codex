package com.theoriacodex.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.app.resume.ContinueItem
import com.theoriacodex.app.resume.continueItem
import com.theoriacodex.data.repository.RecentsRepository
import com.theoriacodex.data.repository.SeriesRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

internal class ContinueViewModel(
    recents: RecentsRepository,
    series: SeriesRepository?,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val now = MutableStateFlow(clock())

    val item: StateFlow<ContinueItem?> = combine(
        recents.observeWatchedPosts(), series?.observeResumable() ?: flowOf(null), recents.observeSearches(), now,
    ) { watched, resumable, searches, at -> continueItem(watched, resumable, searches, at) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    fun refresh() {
        now.value = clock()
    }
}
