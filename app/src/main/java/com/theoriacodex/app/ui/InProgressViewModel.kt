package com.theoriacodex.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.app.resume.InProgressItem
import com.theoriacodex.app.resume.IN_PROGRESS_WINDOW_MS
import com.theoriacodex.app.resume.inProgressItems
import com.theoriacodex.app.resume.seriesProgressMarker
import com.theoriacodex.data.repository.ReadingPositionRepository
import com.theoriacodex.data.repository.RecentsRepository
import com.theoriacodex.data.repository.ResumableSeries
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.continueChapter
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

@OptIn(ExperimentalCoroutinesApi::class)
internal class InProgressViewModel(
    recents: RecentsRepository,
    readingPositions: ReadingPositionRepository,
    series: SeriesRepository?,
    private val dismissals: InProgressDismissals,
    private val onDevice: (SeriesId) -> Flow<Set<String>> = { flowOf(emptySet()) },
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val refreshes = MutableStateFlow(0)

    private val chapters: Flow<List<InProgressItem.Chapter>> = series?.observeResumableSeries(clock() - IN_PROGRESS_WINDOW_MS)?.flatMapLatest { found ->
        if (found.isEmpty()) return@flatMapLatest flowOf(emptyList())
        combine(found.map(::chapter)) { it.toList() }
    } ?: flowOf(emptyList())

    val items: StateFlow<List<InProgressItem>> = combine(
        recents.observeWatchedPosts(), readingPositions.observe(), chapters, dismissals.hidden, refreshes,
    ) { watched, positions, chapters, hidden, _ ->
        inProgressItems(watched, positions, chapters, hidden, clock())
    }.onEach(dismissals::forgetChangedPositions)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L, replayExpirationMillis = 0L), emptyList())

    fun refresh() {
        refreshes.update { it + 1 }
    }

    fun hide(item: InProgressItem) = dismissals.hide(item)

    fun restore(item: InProgressItem) = dismissals.restore(item)

    private fun chapter(found: ResumableSeries): Flow<InProgressItem.Chapter> {
        val marker = seriesProgressMarker(found.entries)
        return onDevice(found.series.id).map { present ->
            val local = if (present.isEmpty()) null else continueChapter(found.stored, found.entries, present)?.takeUnless { it.done }
            InProgressItem.Chapter(local?.let { found.copy(entry = it.entry) } ?: found, marker)
        }
    }
}
