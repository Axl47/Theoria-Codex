package com.theoriacodex.data.repository

import com.theoriacodex.data.checks.UnitAlert
import com.theoriacodex.data.checks.searchUnitId
import com.theoriacodex.data.storage.StateCell
import com.theoriacodex.data.storage.update
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal class CellUiRestoreRepository(private val cell: StateCell<PersistedUiRestoreState>) : UiRestoreRepository {
    override suspend fun setLastTab(route: String) {
        mutateState { current -> current.copy(lastTab = route) }
    }

    override suspend fun getLastTab(): String? = cell.value().lastTab

    override suspend fun setLibrarySection(section: String) {
        mutateState { current -> current.copy(librarySection = section) }
    }

    override suspend fun getLibrarySection(): String? = cell.value().librarySection

    override suspend fun setNotificationsAsked() {
        mutateState { current -> current.copy(notificationsAsked = true) }
    }

    override suspend fun wereNotificationsAsked(): Boolean = cell.value().notificationsAsked

    override fun observeSavedSearchNewPosts(): Flow<SavedSearchNewPosts> = observe { it.savedSearchNewPosts }

    override suspend fun updateSavedSearchNewPosts(transform: (SavedSearchNewPosts) -> SavedSearchNewPosts) {
        mutateState { current -> current.copy(savedSearchNewPosts = transform(current.savedSearchNewPosts)) }
    }

    override suspend fun followSavedSearches(queries: Map<String, String>) {
        mutateState { current ->
            val news = current.savedSearchNewPosts
            val changed = news.changedQueries(queries).mapTo(mutableSetOf()) { searchUnitId(it).value }
            current.copy(
                savedSearchNewPosts = news.following(queries),
                unitAlerts = current.unitAlerts.mapValues { (id, alert) -> if (id in changed) alert.reset() else alert },
            )
        }
    }

    override fun observeUnitAlerts(): Flow<Map<String, UnitAlert>> = observe { it.unitAlerts }

    override suspend fun updateUnitAlerts(transform: (Map<String, UnitAlert>) -> Map<String, UnitAlert>) {
        mutateState { current -> current.copy(unitAlerts = transform(current.unitAlerts)) }
    }

    override suspend fun setSearchScrollState(queryHash: String, state: SearchScrollState) {
        val normalizedHash = queryHash.trim()
        if (normalizedHash.isBlank()) return
        mutateState { current -> current.copy(scrollStates = current.scrollStates.movedToEnd(normalizedHash, state)) }
    }

    override suspend fun getSearchScrollState(queryHash: String): SearchScrollState? =
        cell.value().scrollStates[queryHash.trim()]

    override suspend fun setFeedFabRestoreState(contextKey: String, state: FeedFabRestoreState) {
        val normalizedKey = contextKey.trim()
        if (normalizedKey.isBlank()) return
        mutateState { current ->
            current.copy(feedFabRestoreStates = current.feedFabRestoreStates.movedToEnd(normalizedKey, state))
        }
    }

    override suspend fun getFeedFabRestoreStates(): Map<String, FeedFabRestoreState> = cell.value().feedFabRestoreStates

    override fun observeViewerLaunchContext(): Flow<ViewerLaunchContext?> = observe { it.viewerLaunchContext }

    override suspend fun setViewerLaunchContext(context: ViewerLaunchContext?) {
        mutateState { current -> current.copy(viewerLaunchContext = context) }
    }

    override fun observeSwitchSourceSkipped(): Flow<Set<SourceKey>> = observe { it.switchSourceSkipped }

    override suspend fun updateSwitchSourceSkipped(transform: (Set<SourceKey>) -> Set<SourceKey>) {
        mutateState { current -> current.copy(switchSourceSkipped = transform(current.switchSourceSkipped)) }
    }

    override fun observeInProgressHidden(): Flow<Map<String, String>> = observe { it.inProgressHidden }

    override suspend fun updateInProgressHidden(transform: (Map<String, String>) -> Map<String, String>) {
        mutateState { current -> current.copy(inProgressHidden = transform(current.inProgressHidden)) }
    }

    override fun observeLeftUnfiled(): Flow<Set<String>> = observe { it.leftUnfiled }

    override suspend fun updateLeftUnfiled(transform: (Set<String>) -> Set<String>) {
        mutateState { current -> current.copy(leftUnfiled = transform(current.leftUnfiled)) }
    }

    override fun observeInboxSectionsOpen(): Flow<Map<String, Boolean>> = observe { it.inboxSectionsOpen }

    override suspend fun setInboxSectionOpen(section: String, open: Boolean) {
        mutateState { current -> current.copy(inboxSectionsOpen = current.inboxSectionsOpen + (section to open)) }
    }

    private fun <T> observe(part: (PersistedUiRestoreState) -> T): Flow<T> = cell.data.map(part).distinctUntilChanged()

    private suspend fun mutateState(transform: (PersistedUiRestoreState) -> PersistedUiRestoreState) {
        cell.update { current -> normalizeUiRestoreState(transform(current)) }
    }

    private fun <V> Map<String, V>.movedToEnd(key: String, value: V): Map<String, V> =
        LinkedHashMap(this).apply {
            remove(key)
            put(key, value)
        }
}
