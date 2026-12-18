package com.theoriacodex.app.series

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.app.ui.sourceFailureDetail
import com.theoriacodex.data.repository.CheckProgress
import com.theoriacodex.data.repository.DownloadChoice
import com.theoriacodex.data.repository.FollowedCheck
import com.theoriacodex.data.repository.FollowedSeries
import com.theoriacodex.data.repository.RemovedShelf
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.SeriesShelf
import com.theoriacodex.data.repository.SeriesShelfRepository
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Inclusion
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesFilter
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.SeriesSource
import com.theoriacodex.domain.series.UnsupportedEntriesException
import com.theoriacodex.domain.series.changedFrom
import com.theoriacodex.domain.series.seriesKind
import com.theoriacodex.domain.series.withChoices
import com.theoriacodex.domain.series.languageName
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface SeriesListing {
    data object Loading : SeriesListing

    data class Failed(val message: String) : SeriesListing

    data class Loaded(
        val series: List<Series>,
        val nextPage: Int?,
        val loadingMore: Boolean = false,
        val moreFailed: Boolean = false,
    ) : SeriesListing
}

data class SeriesSourceListing(
    val key: SourceKey,
    val name: String,
    val listing: SeriesListing,
    val sourceName: String = name,
    val language: String = "",
    val generation: Int = 0,
)

internal val SeriesSourceListing.languageSubtitle: String?
    get() = language.takeIf(String::isNotBlank)?.let(::languageName)

sealed interface BrowseKind {
    data object Popular : BrowseKind

    data object Latest : BrowseKind

    data class Filtered(val text: String, val filters: List<SeriesFilter>, val changed: Int) : BrowseKind {
        val active: Int get() = changed + if (text.isEmpty()) 0 else 1
    }
}

data class FilterSheetState(
    val text: String,
    val defaults: List<SeriesFilter>? = null,
    val draft: List<SeriesFilter>? = null,
    val expanded: Set<String> = emptySet(),
)

data class DedicatedSourceState(
    val source: SeriesSourceListing,
    val kind: BrowseKind,
)

data class SeriesTabState(
    val sources: List<SeriesSource>? = null,
    val browse: SeriesSourceListing? = null,
    val browseKind: BrowseKind = BrowseKind.Popular,
    val filterSheet: FilterSheetState? = null,
    val search: List<SeriesSourceListing>? = null,
    val searchQuery: String = "",
    val dedicated: DedicatedSourceState? = null,
    val checking: CheckProgress? = null,
    val finished: FollowedCheck? = null,
    val failedCheck: FollowedCheck? = null,
    val checkRun: Int = 0,
    val kind: SeriesKind? = null,
    val view: SeriesView? = null,
    val library: LibraryOptions = LibraryOptions(),
    val libraryLoaded: Boolean = false,
    val followingQuery: String = "",
)

data class SeriesTabContent(
    val kinds: Set<SeriesKind>,
    val filter: SeriesKind?,
    val view: SeriesView,
    val following: List<FollowedSeries>?,
    val followsAny: Boolean,
    val followed: Map<SeriesId, FollowedSeries>,
    val library: LibraryOptions,
    val followingQuery: String,
    val sources: List<SeriesSource>?,
    val browse: SeriesSourceListing?,
    val search: List<SeriesSourceListing>?,
    val downloads: Map<SeriesId, Int> = emptyMap(),
    val shelves: List<SeriesShelf> = emptyList(),
    val shelf: Long? = null,
) {
    val followedIds: Set<SeriesId> get() = followed.keys
    val offersFilter: Boolean get() = kinds.size > 1
    val marked: Boolean get() = offersFilter && filter == null
    val words: EntryWords get() = (filter ?: kinds.singleOrNull() ?: SeriesKind.MANGA).words
    val checkWords: EntryWords? get() = filter?.words ?: followedIds.mapTo(HashSet()) { it.source.seriesKind }.singleOrNull()?.words
    val checkScope: Set<SeriesId>? get() = filter?.let { kind -> followedIds.filterTo(HashSet()) { kind.admits(it.source) } }
}

internal fun SeriesTabState.content(
    followed: List<FollowedSeries>?,
    downloads: Map<SeriesId, Int>? = emptyMap(),
    shelves: List<SeriesShelf> = emptyList(),
    members: Map<SeriesId, Set<Long>> = emptyMap(),
): SeriesTabContent {
    val all = followed.orEmpty()
    val shelf = library.shelf?.takeIf { id -> shelves.any { it.id == id } }
    val kinds = (sources.orEmpty().map { it.key.seriesKind } + all.map { it.series.id.source.seriesKind }).toSet()
    val filter = kind.takeIf { kinds.size > 1 }
    return SeriesTabContent(
        kinds = kinds,
        filter = filter,
        view = view ?: SeriesView.FOLLOWING,
        following = followed?.takeIf { downloads != null || library.show != LibraryShow.DOWNLOADED }
            ?.filter { filter.admits(it.series.id.source) && (shelf == null || shelf in members[it.series.id].orEmpty()) }?.arranged(library, followingQuery, downloads.orEmpty()),
        followsAny = all.isNotEmpty(),
        followed = all.associateBy { it.series.id },
        library = library,
        followingQuery = followingQuery,
        sources = sources,
        browse = browse,
        search = search?.filter { filter.admits(it.key) },
        downloads = downloads.orEmpty(),
        shelves = shelves,
        shelf = shelf,
    )
}

class SeriesTabViewModel(
    private val repository: SeriesRepository,
    private val loadSources: suspend () -> List<SeriesSource>,
    sourcesChanged: Flow<*> = flowOf(Unit),
    private val saved: SavedStateHandle = SavedStateHandle(),
    private val library: SeriesLibraryPreferences = NoOpSeriesLibraryPreferences,
    downloads: Flow<Map<SeriesId, Int>> = flowOf(emptyMap()),
    private val download: (suspend (SeriesId, DownloadChoice) -> Unit)? = null,
    val shelves: SeriesShelfRepository = NoSeriesShelves,
    private val checkFollowed: suspend (only: Set<SeriesId>?, onProgress: (CheckProgress) -> Unit) -> FollowedCheck,
) : ViewModel() {
    private var finishedShown: Job? = null

    private var pendingGenre: Pair<SourceKey, String>? = null

    private var filterLoad: Job? = null

    private var shownWatch: Job? = null
    private val fields = MutableStateFlow(
        SeriesTabState(
            searchQuery = saved.get<String>(SAVED_SEARCH).orEmpty(),
            view = saved.get<String>(SAVED_VIEW)?.let { name -> SeriesView.entries.firstOrNull { it.name == name } },
        ),
    )
    private val browseListing = PagedListing(viewModelScope)
    private val dedicatedListing = PagedListing(viewModelScope)
    private val searchListings = MutableStateFlow<Map<SourceKey, PagedListing>>(emptyMap())

    @OptIn(ExperimentalCoroutinesApi::class)
    private val searches = searchListings.flatMapLatest { listings ->
        if (listings.isEmpty()) flowOf(Unit) else combine(listings.values.map { it.state }) {}
    }

    val state: StateFlow<SeriesTabState> = combine(fields, browseListing.state, dedicatedListing.state, searches) { _, _, _, _ -> snapshot() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, snapshot())

    val content: StateFlow<SeriesTabContent> = combine(
        state,
        repository.observeFollowed().map<List<FollowedSeries>, List<FollowedSeries>?> { it }.onStart { emit(null) },
        downloads.map<Map<SeriesId, Int>, Map<SeriesId, Int>?> { it }.onStart { emit(null) },
        shelves.observeShelves(),
        shelves.observeMembers(),
    ) { state, followed, downloaded, shelfList, members ->
        state.content(followed.takeIf { state.libraryLoaded }, downloaded, shelfList, members)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), state.value.content(null))

    init {
        viewModelScope.launch { sourcesChanged.collectLatest { showSources(loadSources()) } }
        viewModelScope.launch {
            combine(fields, browseListing.state) { _, _ ->
                val now = fields.value
                now.sources?.takeIf { now.view == SeriesView.BROWSE && now.searchQuery.isEmpty() && browseListing.state.value == null }
            }
                .distinctUntilChanged()
                .filterNotNull()
                .collect { sources ->
                    val browsed = saved.get<String>(SAVED_BROWSE)
                    (sources.firstOrNull { it.key.id == browsed } ?: sources.firstOrNull())?.let { browse(it.key) }
                }
        }
        viewModelScope.launch {
            val options = library.read()
            val following = repository.observeHasFollowed().first()
            val opening = fields.value.view ?: if (following) SeriesView.FOLLOWING else SeriesView.BROWSE
            saved[SAVED_VIEW] = opening.name
            fields.update { it.copy(view = it.view ?: opening, library = options, libraryLoaded = true) }
        }
    }

    fun chooseView(view: SeriesView) {
        saved[SAVED_VIEW] = view.name
        fields.update { it.copy(view = view) }
    }

    fun chooseLibrary(options: LibraryOptions) {
        fields.update { it.copy(library = options) }
        library.write(options)
    }

    fun showAllFollowing() {
        chooseLibrary(fields.value.library.copy(show = LibraryShow.ALL, shelf = null))
        fields.update { it.copy(kind = null, followingQuery = "") }
    }

    fun filterFollowing(query: String) {
        fields.update { it.copy(followingQuery = query) }
    }

    fun searchAllSources() {
        val query = fields.value.followingQuery
        fields.update { it.copy(followingQuery = "", kind = null) }
        search(query)
        chooseView(SeriesView.BROWSE)
    }

    fun refresh() = check(only = content.value.checkScope, retrying = false)

    fun retry(series: Set<SeriesId>) = check(only = series, retrying = true)

    fun dismissFailures() {
        fields.update { it.copy(failedCheck = null) }
    }

    fun canDownload(item: FollowedSeries): Boolean {
        val id = item.series.id
        return download != null && fields.value.sources.orEmpty().any { it.key == id.source }
    }

    fun download(id: SeriesId, choice: DownloadChoice) {
        val download = download ?: return
        viewModelScope.changeDownloads { download(id, choice) }
    }

    fun markAllRead(id: SeriesId, read: Boolean, onUndo: (BulkReadUndo) -> Unit) {
        viewModelScope.launch { repository.markAllRead(id, read)?.let(onUndo) }
    }

    fun undoBulkRead(id: SeriesId, undo: BulkReadUndo) {
        viewModelScope.launch { repository.restoreProgress(id, undo.restore) }
    }

    fun chooseShelf(id: Long?) = chooseLibrary(fields.value.library.copy(shelf = id))

    fun renameShelf(id: Long, name: String, onDone: (Boolean) -> Unit) {
        viewModelScope.launch { onDone(shelves.rename(id, name)) }
    }

    fun removeShelf(id: Long, onRemoved: (RemovedShelf) -> Unit) {
        viewModelScope.launch { shelves.remove(id)?.let(onRemoved) }
    }

    fun unfollow(id: SeriesId) {
        viewModelScope.launch { repository.setFollowed(id, false) }
    }

    private fun check(only: Set<SeriesId>?, retrying: Boolean) {
        if (fields.value.checking != null) return
        finishedShown?.cancel()
        fields.update { it.copy(checking = CheckProgress(0, 0), finished = null, failedCheck = it.failedCheck.takeIf { retrying }) }
        finishedShown = viewModelScope.launch {
            var check: FollowedCheck? = null
            try {
                check = checkFollowed(only) { progress -> fields.update { it.copy(checking = progress) } }
            } finally {
                fields.update { state ->
                    val failed = check?.let { done -> state.failedCheck?.retried(only.orEmpty(), done) ?: done } ?: state.failedCheck
                    state.copy(checking = null, finished = check?.takeIf { it.refreshed > 0 }, failedCheck = failed?.takeIf { it.failed > 0 }, checkRun = state.checkRun + if (check?.failures.isNullOrEmpty()) 0 else 1)
                }
            }
            if (fields.value.finished != null) {
                delay(FINISHED_SHOWN)
                fields.update { it.copy(finished = null) }
            }
        }
    }

    private fun showSources(sources: List<SeriesSource>) {
        val before = fields.value.sources.orEmpty()
        val fresh = sources.filter { source -> before.none { it === source } }
        val query = fields.value.searchQuery
        fields.update { it.copy(sources = sources) }
        if (sources.none { it === browseListing.state.value?.source }) browseListing.close()
        dedicatedListing.state.value?.let { open ->
            val current = sources.firstOrNull { it.key == open.source.key }
            if (current == null) {
                closeDedicatedSearch()
            } else if (current in fresh) {
                closeFilters()
                dedicatedListing.start(current, open.kind)
            }
        }
        if (query.isNotEmpty()) {
            val kept = searchListings.value
            showSearches(sources.associate { source -> source.key to (kept[source.key]?.takeIf { source !in fresh } ?: searching(source, query)) })
        }
        pendingGenre?.let { (genreSource, genre) ->
            pendingGenre = null
            openGenreSearch(genreSource, genre)
        }
    }

    fun browse(key: SourceKey) {
        val source = source(key) ?: return
        saved[SAVED_BROWSE] = key.id
        closeFilters()
        browseListing.start(source, BrowseKind.Popular)
    }

    fun chooseKind(kind: SeriesKind?) {
        fields.update { it.copy(kind = kind) }
    }

    fun choose(kind: BrowseKind) {
        browseListing.start(browseListing.state.value?.source ?: return, kind)
    }

    fun retryBrowse() {
        browseListing.state.value?.let { choose(it.kind) }
    }

    fun openDedicatedSearch(key: SourceKey) {
        val source = source(key) ?: return
        val query = fields.value.searchQuery
        closeFilters()
        val kind = if (query.isNotEmpty()) BrowseKind.Filtered(query, emptyList(), changed = 0) else BrowseKind.Popular
        val existing = searchListings.value[key]?.state?.value?.listing as? SeriesListing.Loaded
        dedicatedListing.start(source, kind, existing?.takeIf { query.isNotEmpty() }?.copy(loadingMore = false, moreFailed = false))
    }

    fun openGenreSearch(key: SourceKey, genre: String) {
        val needle = genre.trim()
        if (needle.isEmpty()) return
        if (fields.value.sources == null) {
            pendingGenre = key to needle
            return
        }
        val source = source(key) ?: return
        closeFilters()
        dedicatedListing.start(source) {
            val defaults = runCatchingExceptionsPreservingCancellation { source.filters() }.getOrElse { emptyList() }
            val matched = defaults.selectingGenre(needle)
            if (matched != null) {
                BrowseKind.Filtered("", matched, matched.changedFrom(defaults))
            } else {
                BrowseKind.Filtered(needle, emptyList(), changed = 0)
            }
        }
    }

    fun closeDedicatedSearch() {
        pendingGenre = null
        if (dedicatedListing.state.value == null) return
        closeFilters()
        dedicatedListing.close()
    }

    fun searchDedicated(text: String) {
        val open = dedicatedListing.state.value ?: return
        val query = text.trim()
        val applied = open.kind as? BrowseKind.Filtered
        val nextKind = if (query.isEmpty() && (applied == null || applied.changed == 0)) {
            BrowseKind.Popular
        } else {
            BrowseKind.Filtered(query, applied?.filters.orEmpty(), applied?.changed ?: 0)
        }
        dedicatedListing.start(open.source, nextKind)
    }

    fun chooseDedicated(kind: BrowseKind) {
        dedicatedListing.start(dedicatedListing.state.value?.source ?: return, kind)
    }

    fun retryDedicated() {
        dedicatedListing.state.value?.let { chooseDedicated(it.kind) }
    }

    fun dedicatedMore() = dedicatedListing.more()

    fun searchSource() {
        val sheet = fields.value.filterSheet ?: return
        val inDedicated = dedicatedListing.state.value != null
        val applied = (dedicatedListing.state.value ?: browseListing.state.value)?.kind as? BrowseKind.Filtered
        val query = sheet.text.trim()
        closeFilters()
        val nextKind = when {
            sheet.draft != null -> BrowseKind.Filtered(query, sheet.draft, sheet.draft.changedFrom(sheet.defaults.orEmpty()))
            else -> BrowseKind.Filtered(query, applied?.filters.orEmpty(), applied?.changed ?: 0)
        }
        if (inDedicated) chooseDedicated(nextKind) else choose(nextKind)
    }

    fun followShown(shown: Flow<Boolean>) {
        shownWatch?.cancel()
        shownWatch = viewModelScope.launch {
            shown.distinctUntilChanged().drop(1).collect { if (!it) dropFilters() }
        }
    }

    private fun dropFilters() {
        closeFilters()
        if (browseListing.state.value?.kind is BrowseKind.Filtered) choose(BrowseKind.Popular)
    }

    fun openFilters() {
        val open = (dedicatedListing.state.value ?: browseListing.state.value) ?: return
        val source = open.source
        val applied = open.kind as? BrowseKind.Filtered
        filterLoad?.cancel()
        fields.update { it.copy(filterSheet = FilterSheetState(text = applied?.text.orEmpty())) }
        val load = viewModelScope.launch {
            val defaults = runCatchingExceptionsPreservingCancellation {
                source.filters()
            }.getOrElse {
                emptyList()
            }
            ensureActive()
            fields.update { state ->
                state.copy(filterSheet = state.filterSheet?.copy(defaults = defaults, draft = defaults.withChoices(applied?.filters.orEmpty())))
            }
        }
        filterLoad = load
    }

    fun editFilters(edit: (FilterSheetState) -> FilterSheetState) {
        fields.update { it.copy(filterSheet = it.filterSheet?.let(edit)) }
    }

    fun closeFilters() {
        filterLoad?.cancel()
        filterLoad = null
        fields.update { it.copy(filterSheet = null) }
    }

    fun browseMore() = browseListing.more()

    fun searchMore(key: SourceKey) {
        searchListings.value[key]?.more()
    }

    fun search(text: String) {
        val query = text.trim().ifEmpty { return clearSearch() }
        saved[SAVED_SEARCH] = query
        closeDedicatedSearch()
        showSearches(fields.value.sources.orEmpty().associate { it.key to searching(it, query) })
        fields.update { it.copy(searchQuery = query) }
    }

    fun retrySearch(key: SourceKey) {
        val listing = searchListings.value[key] ?: return
        listing.state.value?.let { listing.start(it.source, it.kind) }
    }

    fun clearSearch() {
        saved.remove<String>(SAVED_SEARCH)
        closeDedicatedSearch()
        showSearches(emptyMap())
        fields.update { it.copy(searchQuery = "") }
    }

    fun open(series: Series, opened: (SeriesId) -> Unit) {
        viewModelScope.launch {
            repository.store(series)
            opened(series.id)
        }
    }

    private fun snapshot() = fields.value.showing(
        browseListing.state.value,
        dedicatedListing.state.value,
        searchListings.value.mapValues { (_, listing) -> listing.state.value },
    )

    private fun searching(source: SeriesSource, query: String) =
        PagedListing(viewModelScope).apply { start(source, BrowseKind.Filtered(query, emptyList(), changed = 0)) }

    private fun showSearches(next: Map<SourceKey, PagedListing>) {
        val dropped = searchListings.value.values - next.values.toSet()
        searchListings.value = next
        dropped.forEach(PagedListing::close)
    }

    private fun source(key: SourceKey) = fields.value.sources?.firstOrNull { it.key == key }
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

private fun SeriesTabState.showing(browse: Paged?, dedicated: Paged?, search: Map<SourceKey, Paged?>): SeriesTabState {
    val all = sources.orEmpty()
    fun row(source: SeriesSource, paged: Paged?) = SeriesSourceListing(
        key = source.key,
        name = source.label(all),
        listing = paged?.listing ?: SeriesListing.Loading,
        sourceName = source.name,
        language = source.language,
        generation = paged?.generation ?: 0,
    )
    fun Paged.current() = takeIf { all.any { it === source } }
    val browsed = browse?.current()
    return copy(
        browse = browsed?.let { row(it.source, it) },
        browseKind = browsed?.kind ?: BrowseKind.Popular,
        search = searchQuery.takeIf(String::isNotEmpty)?.let {
            all.map { source ->
                row(source, search[source.key]?.takeIf { it.source === source && (it.kind as BrowseKind.Filtered).text == searchQuery })
            }
        },
        dedicated = dedicated?.current()?.let { DedicatedSourceState(row(it.source, it), it.kind) },
    )
}

internal fun failureLine(error: Throwable): String = when (error) {
    is UnsupportedEntriesException -> error.message
    else -> sourceFailureDetail((error as? SourceAdapterException)?.reason)
}

private fun FollowedCheck.retried(series: Set<SeriesId>, retry: FollowedCheck): FollowedCheck =
    copy(failures = failures.filter { it.series.id !in series } + retry.failures)

private const val SAVED_SEARCH = "search"
private val FINISHED_SHOWN = 3.seconds
private const val SAVED_BROWSE = "browse"
private const val SAVED_VIEW = "view"

internal const val LOAD_FAILED = "Couldn't load"
