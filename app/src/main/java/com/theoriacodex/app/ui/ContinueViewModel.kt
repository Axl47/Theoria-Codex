package com.theoriacodex.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.app.resume.ContinueItem
import com.theoriacodex.app.resume.continueItem
import com.theoriacodex.data.repository.ReadingPositionRepository
import com.theoriacodex.data.repository.ResumableSeries
import com.theoriacodex.data.repository.RecentsRepository
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.continueChapter
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

@OptIn(ExperimentalCoroutinesApi::class)
internal class ContinueViewModel(
    recents: RecentsRepository,
    readingPositions: ReadingPositionRepository,
    series: SeriesRepository?,
    onDevice: (SeriesId) -> Flow<Set<String>> = { flowOf(emptySet()) },
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val refreshes = MutableStateFlow(0)

    private val resumable = series?.observeResumable()?.flatMapLatest { found ->
        val id = found?.series?.id ?: return@flatMapLatest flowOf(found)
        combine(onDevice(id), series.observeEntries(id), ::Pair).mapLatest { (present, entries) ->
            val stored = series.series(id) ?: return@mapLatest found
            continueChapter(stored, entries, present)?.takeIf { !it.done }?.let { found.copy(entry = it.entry) } ?: found
        }
    }

    private val seriesActivity = combine(
        resumable ?: flowOf(null), series?.observeLastReadAt() ?: flowOf(null), ::SeriesActivity,
    )

    val item: StateFlow<ContinueItem?> = combine(
        recents.observeWatchedPosts(), readingPositions.observe(), seriesActivity, recents.observeSearches(), refreshes,
    ) { watched, positions, activity, searches, _ ->
        continueItem(watched, positions, activity.resumable, activity.lastReadAtEpochMs, searches, clock())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L, replayExpirationMillis = 0L), null)

    private class SeriesActivity(val resumable: ResumableSeries?, val lastReadAtEpochMs: Long?)

    fun refresh() {
        refreshes.update { it + 1 }
    }
}
