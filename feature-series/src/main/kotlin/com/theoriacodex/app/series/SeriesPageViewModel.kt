package com.theoriacodex.app.series

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.data.repository.ChapterDownload
import com.theoriacodex.data.repository.DownloadChoice
import com.theoriacodex.data.repository.EntryProgressRestore
import com.theoriacodex.data.repository.SeriesDownloads
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.SeriesShelfRepository
import com.theoriacodex.data.repository.SeriesUpdate
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.data.repository.continueEntry
import com.theoriacodex.data.repository.refresh
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.SeriesSource
import com.theoriacodex.domain.series.UnsupportedEntriesException
import com.theoriacodex.domain.series.seriesKind
import com.theoriacodex.domain.series.seriesWebUrl
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ChapterSort { SOURCE_ORDER, CHAPTER_NUMBER, UPLOAD_DATE }

enum class ChapterFilter { ALL, UNREAD, DOWNLOADED }

private data class ChapterViewOptions(
    val sort: ChapterSort = ChapterSort.SOURCE_ORDER,
    val descending: Boolean = true,
    val filter: ChapterFilter = ChapterFilter.ALL,
    val query: String = "",
)

data class BulkReadUndo(
    val label: String,
    val restore: EntryProgressRestore,
)

class DownloadRemoval(val label: String, val entries: Set<String>)

data class SeriesPageState(
    val kind: SeriesKind = SeriesKind.MANGA,
    val stored: StoredSeries? = null,
    val entries: List<StoredSeriesEntry> = emptyList(),
    val visibleEntries: List<StoredSeriesEntry> = emptyList(),
    val source: SeriesSource? = null,
    val sourceName: String = "",
    val refreshing: Boolean = true,
    val userRefreshing: Boolean = false,
    val failure: RefreshFailure? = null,
    val sourceMissing: Boolean = false,
    val downloads: Map<String, ChapterDownload> = emptyMap(),
    val chapterSort: ChapterSort = ChapterSort.SOURCE_ORDER,
    val sortDescending: Boolean = true,
    val chapterFilter: ChapterFilter = ChapterFilter.ALL,
    val chapterQuery: String = "",
    val sharedWebUrl: String? = null,
    val addressRefused: Boolean = false,
    val fromLink: Boolean = false,
    val positions: ChapterPositions = ChapterPositions(),
    val seasons: SeriesSeasons = SeriesSeasons(),
) {
    fun canOpen(entry: String): Boolean = !sourceMissing || downloads[entry] == ChapterDownload.OnDevice

    val continueWith: StoredSeriesEntry? by lazy { stored?.let { continueEntry(it, entries, downloads.onDevice()) } }

    val started: Boolean get() = entries.any { it.read || it.position > 0 }

    val canFollow: Boolean
        get() = !addressRefused && (!fromLink || source != null || isKnown(stored, entries))

    val hasActiveChapterOptions: Boolean
        get() = chapterFilter != ChapterFilter.ALL || chapterSort != ChapterSort.SOURCE_ORDER || !sortDescending

    val webUrl: String?
        get() = if (addressRefused) sharedWebUrl else stored?.series?.let { seriesWebUrl(source, it) } ?: sharedWebUrl
}

data class RefreshFailure(val message: String, val retryable: Boolean) {
    constructor(error: Throwable) : this(failureLine(error), error !is UnsupportedEntriesException)
}

class SeriesPageViewModel(
    private val id: SeriesId,
    private val repository: SeriesRepository,
    private val loadSource: suspend (SourceKey) -> SeriesSource?,
    sourcesChanged: Flow<*> = flowOf(Unit),
    private val downloads: SeriesDownloads? = null,
    downloadStates: Flow<Map<String, ChapterDownload>> = downloads?.states(id) ?: flowOf(emptyMap()),
    private val chapterPreferences: SeriesChapterPreferences = NoOpSeriesChapterPreferences,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val link: SeriesPageLink? = null,
    val shelves: SeriesShelfRepository = NoSeriesShelves,
    private val savedState: SavedStateHandle = SavedStateHandle(),
    private val loadedSources: () -> List<SeriesSource> = { emptyList() },
) : ViewModel() {
    private val kind = id.source.seriesKind
    private val refresh = MutableStateFlow(SeriesPageState(kind = kind, sharedWebUrl = link?.webUrl, fromLink = link != null))
    private val chapterOptions = MutableStateFlow(ChapterViewOptions())
    private var optionsTouched = false
    private val removing = MutableStateFlow<Map<String, DownloadRemoval>>(emptyMap())

    val canDownload: Boolean = this.downloads != null

    var chapterSearchOpen: Boolean by mutableStateOf(false)
        private set
    var chapterSearchInput: String by mutableStateOf("")
        private set
    var shelvesOpen: Boolean by mutableStateOf(false)
        private set

    val state: StateFlow<SeriesPageState> = combine(
        repository.observeSeries(id),
        repository.observeEntries(id),
        refresh,
        combine(downloadStates, removing) { downloads, removing -> downloads - removing.keys },
        combine(chapterOptions, savedState.getStateFlow<String?>(SEASON_KEY, null), ::Pair),
    ) { stored, entries, refresh, downloads, (options, season) ->
        val positions = chapterPositions(stored, entries, downloads)
        val seasons = seriesSeasons(entries, stored?.let { continueEntry(it, entries, downloads.onDevice()) }, season)
        refresh.copy(
            stored = stored,
            entries = entries,
            positions = positions,
            seasons = seasons,
            visibleEntries = applyChapterOptions(entries.filter(seasons::holds), downloads, options, positions),
            downloads = downloads,
            chapterSort = options.sort,
            sortDescending = options.descending,
            chapterFilter = options.filter,
            chapterQuery = options.query,
        )
    }.flowOn(ioDispatcher).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), refresh.value)

    private var refreshJob: Job? = null

    private var moving = false

    init {
        viewModelScope.launch {
            val saved = withContext(ioDispatcher) { chapterPreferences.read(id) }
            if (!optionsTouched && !saved.isDefault) {
                val filter = if (!canDownload && saved.filter == ChapterFilter.DOWNLOADED) ChapterFilter.ALL else saved.filter
                chapterOptions.update { it.copy(sort = saved.sort, descending = saved.descending, filter = filter) }
            }
        }
        viewModelScope.launch { sourcesChanged.collect { refresh() } }
    }

    fun refresh(userInitiated: Boolean = false) {
        if (moving) return
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch { refreshNow(userInitiated) }
    }

    suspend fun whileMoving(move: suspend () -> Boolean): Boolean {
        moving = true
        refreshJob?.cancelAndJoin()
        refresh.update { it.copy(refreshing = false, userRefreshing = false) }
        var moved = false
        try {
            moved = move()
        } finally {
            moving = moved
        }
        return moved
    }

    private suspend fun refreshNow(userInitiated: Boolean) {
        refresh.update { it.copy(refreshing = true, userRefreshing = userInitiated, failure = null) }
        val source = loadSource(id.source)
        if (source == null) {
            refresh.update {
                it.copy(refreshing = false, userRefreshing = false, source = null, sourceName = "", sourceMissing = true, addressRefused = false)
            }
            return
        }
        val sourceName = source.label(loadedSources())
        if (link != null && !isKnown(repository.series(id), repository.entries(id)) && !source.acceptsAddress(id.address)) {
            refresh.update {
                it.copy(
                    refreshing = false,
                    userRefreshing = false,
                    source = null,
                    sourceName = sourceName,
                    sourceMissing = false,
                    addressRefused = true,
                    failure = RefreshFailure(LINK_ADDRESS_MISMATCH, retryable = false),
                )
            }
            return
        }
        refresh.update { it.copy(source = source, sourceName = sourceName, sourceMissing = false, addressRefused = false) }
        val failure = runCatchingExceptionsPreservingCancellation {
            repository.series(id)?.let { stored ->
                repository.refresh(source, stored.series) { added -> downloads?.downloadNew(SeriesUpdate(stored.series, added)) }
            }
        }.exceptionOrNull()
        refresh.update { it.copy(refreshing = false, userRefreshing = false, failure = failure?.let(::RefreshFailure)) }
    }

    fun setChapterSort(sort: ChapterSort) {
        updateDisplayOptions { current ->
            if (current.sort == sort) current.copy(descending = !current.descending)
            else current.copy(sort = sort, descending = true)
        }
    }

    fun resetChapterSort() {
        updateDisplayOptions { it.copy(sort = ChapterSort.SOURCE_ORDER, descending = true) }
    }

    fun setChapterFilter(filter: ChapterFilter) {
        updateDisplayOptions { it.copy(filter = filter) }
    }

    fun resetChapterOptions() {
        updateDisplayOptions { it.copy(sort = ChapterSort.SOURCE_ORDER, descending = true, filter = ChapterFilter.ALL) }
    }

    private fun updateDisplayOptions(transform: (ChapterViewOptions) -> ChapterViewOptions) {
        optionsTouched = true
        val next = chapterOptions.updateAndGet(transform)
        chapterPreferences.write(id, ChapterDisplayPreferences(next.sort, next.descending, next.filter))
    }

    fun openShelves() {
        shelvesOpen = true
    }

    fun closeShelves() {
        shelvesOpen = false
    }

    fun openChapterSearch() {
        chapterSearchOpen = true
    }

    fun closeChapterSearch() {
        chapterSearchOpen = false
        setChapterQuery("")
    }

    fun setChapterQuery(query: String) {
        chapterSearchInput = query
        chapterOptions.update { it.copy(query = query) }
    }

    fun setEntryRead(entryAddress: String, read: Boolean) {
        val addresses = if (read) listOf(entryAddress) else state.value.positions.copiesOf(entryAddress)
        viewModelScope.launch { repository.setEntriesRead(id, addresses, read) }
    }

    fun setPreferredGroup(group: String?) {
        viewModelScope.launch { repository.setPreferredGroup(id, group) }
    }

    fun markPreviousRead(entryAddress: String, onUndo: (BulkReadUndo) -> Unit) {
        val previous = state.value.positions.previousUnread(entryAddress)
        if (previous.isEmpty()) return
        viewModelScope.launch {
            val restore = repository.setEntriesRead(id, previous.flatMap { it.addresses }, read = true)
            if (!restore.isEmpty) onUndo(BulkReadUndo("Marked ${kind.words.count(previous.size)} as ${kind.words.done}", restore))
        }
    }

    fun markAllRead(read: Boolean, onUndo: (BulkReadUndo) -> Unit) {
        viewModelScope.launch { repository.markAllRead(id, read)?.let(onUndo) }
    }

    fun undoBulkRead(undo: BulkReadUndo) {
        viewModelScope.launch { repository.restoreProgress(id, undo.restore) }
    }

    fun toggleDownload(entry: String, onUndo: (DownloadRemoval) -> Unit) {
        when (state.value.downloads[entry]) {
            null -> if (entry in removing.value) removing.update { it - entry } else changeDownloads { download(id, listOf(entry)) }
            is ChapterDownload.Queued -> changeDownloads { delete(id, entry) }
            ChapterDownload.OnDevice -> removeDownloads(setOf(entry), onUndo)
        }
    }

    fun download(choice: DownloadChoice, season: Set<String>?) {
        removing.value = emptyMap()
        changeDownloads { download(id, choice, season) }
    }

    fun deleteDownloads(season: Set<String>?, onUndo: (DownloadRemoval) -> Unit) =
        removeDownloads(state.value.downloads.keys.filterTo(HashSet()) { season == null || it in season }, onUndo)

    private fun removeDownloads(entries: Set<String>, onUndo: (DownloadRemoval) -> Unit) {
        if (entries.isEmpty()) return
        val removal = DownloadRemoval(if (entries.size == 1) "Deleted download" else "Deleted ${entries.size} downloads", entries)
        removing.update { it + entries.associateWith { removal } }
        onUndo(removal)
    }

    fun undoRemoval(removal: DownloadRemoval) = removing.update { current -> current.filterValues { it !== removal } }

    suspend fun commitRemoval(removal: DownloadRemoval) {
        val entries = removing.value.filterValues { it === removal }.keys
        if (entries.isNotEmpty()) reportingFailure { downloads?.delete(id, entries) }
        undoRemoval(removal)
    }

    fun selectSeason(title: String) {
        savedState[SEASON_KEY] = title
    }

    private fun changeDownloads(change: suspend SeriesDownloads.() -> Unit) {
        val downloads = downloads ?: return
        viewModelScope.changeDownloads { downloads.change() }
    }

    fun setDownloadNewChapters(on: Boolean) {
        viewModelScope.launch { repository.setDownloadNewChapters(id, on) }
    }

    fun toggleFollowed() {
        if (!state.value.canFollow) return
        val followed = state.value.stored?.followed ?: return
        viewModelScope.launch { repository.setFollowed(id, !followed) }
    }
}

private fun isKnown(stored: StoredSeries?, entries: List<StoredSeriesEntry>): Boolean =
    stored?.checkedAtEpochMs != null || entries.isNotEmpty()

data class SeriesPageLink(val webUrl: String? = null)

internal const val LINK_ADDRESS_MISMATCH = "Link address doesn't match this source"

private const val SEASON_KEY = "season"

private inline fun <T> MutableStateFlow<T>.updateAndGet(transform: (T) -> T): T {
    while (true) {
        val prev = value
        val next = transform(prev)
        if (compareAndSet(prev, next)) return next
    }
}

private fun applyChapterOptions(
    entries: List<StoredSeriesEntry>,
    downloads: Map<String, ChapterDownload>,
    options: ChapterViewOptions,
    positions: ChapterPositions,
): List<StoredSeriesEntry> {
    val needle = options.query.trim()
    val filtered = positions.shown(entries).filter { entry ->
        matchesFilter(entry, downloads, options.filter, positions) && matchesQuery(entry, needle)
    }
    return filtered.sortedWith(chapterComparator(options.sort, options.descending, positions::newestFirst))
}

private fun matchesFilter(
    entry: StoredSeriesEntry,
    downloads: Map<String, ChapterDownload>,
    filter: ChapterFilter,
    positions: ChapterPositions,
): Boolean = when (filter) {
    ChapterFilter.ALL -> true
    ChapterFilter.UNREAD -> !positions.done(entry)
    ChapterFilter.DOWNLOADED -> downloads[entry.entry.address] == ChapterDownload.OnDevice
}

private fun matchesQuery(entry: StoredSeriesEntry, needle: String): Boolean =
    needle.isEmpty() ||
        entry.entry.name.contains(needle, ignoreCase = true) ||
        entry.entry.translatorGroup?.contains(needle, ignoreCase = true) == true

private fun chapterComparator(sort: ChapterSort, descending: Boolean, newestFirst: (StoredSeriesEntry) -> Int): Comparator<StoredSeriesEntry> = when (sort) {
    ChapterSort.SOURCE_ORDER -> if (descending) compareBy(newestFirst).thenBy { it.sourceOrder } else compareByDescending(newestFirst).thenByDescending { it.sourceOrder }
    ChapterSort.CHAPTER_NUMBER -> if (descending) {
        compareBy<StoredSeriesEntry>({ it.entry.number == null }, { -(it.entry.number ?: 0f) }, { it.sourceOrder })
    } else {
        compareBy<StoredSeriesEntry>({ it.entry.number == null }, { it.entry.number ?: 0f }, { -it.sourceOrder })
    }
    ChapterSort.UPLOAD_DATE -> if (descending) {
        compareBy<StoredSeriesEntry>({ it.entry.uploadedAtEpochMs == null }, { -(it.entry.uploadedAtEpochMs ?: 0L) }, { it.sourceOrder })
    } else {
        compareBy<StoredSeriesEntry>({ it.entry.uploadedAtEpochMs == null }, { it.entry.uploadedAtEpochMs ?: 0L }, { -it.sourceOrder })
    }
}
