package com.theoriacodex.app.search

import com.theoriacodex.app.recents.recentSearchPresentation
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.data.repository.MAX_SAVED_SEARCH_NAME_LENGTH
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.RecentSearchKind
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.defaultRecentSearchSources
import com.theoriacodex.data.repository.newestFirst
import com.theoriacodex.data.repository.replaying
import com.theoriacodex.data.repository.replaysAs
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SourceKey

internal fun composerSavedSearches(
    state: SearchUiState,
    entries: List<SavedSearchEntry>,
    onSave: (String, RecentSearchEntry) -> Unit,
    onUpdate: (SavedSearchEntry, RecentSearchEntry) -> Unit,
    onManage: () -> Unit,
    onOpen: (SavedSearchEntry) -> Unit,
    onPlay: ((SavedSearchEntry) -> Unit)? = null,
    closeComposer: () -> Unit = {},
): ComposerSavedSearches {
    val applied = appliedSearchEntry(state)
    val saved = applied?.let { search ->
        entries.replaying(search).firstOrNull()
            ?: entries.firstOrNull { it.id in state.inboxOpenedSearches && it.newestFirst().search.replaysAs(search) }
    }
    val shown = saved?.search ?: applied
    val saveable = shown?.takeIf { it.query.includeTermGroups.isNotEmpty() }
    val editing = state.editingSavedSearchId?.let { id -> entries.firstOrNull { it.id == id } }
    val action = when {
        editing != null -> savedSearchUpdate(state, entries, editing, applied) { saved, search -> onUpdate(saved, search); closeComposer() }
        saveable != null -> ComposerSavedSearchAction.Save(
            suggestedName = saved?.name ?: recentSearchPresentation(saveable).title.take(MAX_SAVED_SEARCH_NAME_LENGTH),
            onSave = { name -> onSave(name, saveable) },
        )
        else -> null
    }
    return ComposerSavedSearches(
        entries = entries,
        current = shown,
        onOpen = { closeComposer(); onOpen(it) },
        action = action,
        onManage = onManage,
        onPlay = onPlay?.let { play -> { closeComposer(); play(it) } },
    )
}

private fun appliedSearchEntry(state: SearchUiState): RecentSearchEntry? {
    val query = state.query
    val hash = query.appliedQueryHash.takeIf(String::isNotBlank) ?: return null
    val scope = query.appliedSourceScope
    return RecentSearchEntry(
        query = query.applied,
        queryHash = hash,
        searchedAtEpochMs = System.currentTimeMillis(),
        kind = when (scope) {
            SearchSourceScope.GlobalUnified -> RecentSearchKind.UNIFIED
            is SearchSourceScope.Single -> RecentSearchKind.SOURCE
            is SearchSourceScope.Temporary -> RecentSearchKind.MULTI_SEARCH
        },
        sources = scope.explicitSources.ifEmpty { query.applied.defaultRecentSearchSources() },
    )
}

private fun savedSearchUpdate(
    state: SearchUiState,
    entries: List<SavedSearchEntry>,
    editing: SavedSearchEntry,
    applied: RecentSearchEntry?,
    onUpdate: (SavedSearchEntry, RecentSearchEntry) -> Unit,
): ComposerSavedSearchAction.Update {
    val conflict = applied?.let { search -> entries.firstOrNull { it.id != editing.id && it.search.replaysAs(search) } }
    val ready = applied?.takeIf {
        conflict == null && !state.hasPendingChanges && !state.execution.liveSearchWaiting && !editing.search.replaysAs(it)
    }
    return ComposerSavedSearchAction.Update(editing.name, conflict?.name, ready?.let { search -> { onUpdate(editing, search) } })
}

internal fun savedTagSource(state: SearchUiState): SourceKey? =
    (state.query.draft.mode as? QueryMode.Source)?.source
        ?: state.query.draftSourceScope.explicitSources.firstOrNull()
        ?: state.query.availableSources.firstOrNull()
