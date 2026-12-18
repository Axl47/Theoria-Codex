package com.theoriacodex.app.codex

import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.UiRestoreRepository
import com.theoriacodex.data.repository.markKey
import com.theoriacodex.data.repository.newPostsCheckDue
import com.theoriacodex.data.repository.replayKey
import com.theoriacodex.domain.coroutines.mapConcurrent
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SortMode

class SavedSearchNewPostsChecker(
    private val store: UiRestoreRepository,
    private val savedSearches: suspend () -> List<SavedSearchEntry>,
    private val clock: () -> Long = System::currentTimeMillis,
    private val firstPage: suspend (SavedSearchEntry) -> List<Post>?,
) {
    suspend fun checkIfStale(nowEpochMs: Long, due: (SavedSearchEntry) -> Boolean = { true }) {
        val entries = savedSearches()
        val recent = entries.sortedByDescending { it.savedAtEpochMs }.take(MAX_CHECKED_SAVED_SEARCHES)
        recent.mapConcurrent(concurrency = 2) { entry ->
            if (!due(entry) || !claim(entry, nowEpochMs)) return@mapConcurrent
            val query = entry.search.replayKey()
            val ids = firstPage(entry.newestFirst())?.map { it.id.markKey() }
            val arrivedAt = clock()
            val unchanged = savedSearches().any { it.id == entry.id && it.search == entry.search }
            store.updateSavedSearchNewPosts { state ->
                when {
                    state.attempts[entry.id] != nowEpochMs || state.queries[entry.id] != query -> state
                    !unchanged -> state.copy(attempts = state.attempts - entry.id)
                    ids == null -> state
                    else -> {
                        val checked = (state.marks[entry.id] ?: NewPostMarks()).checked(ids, arrivedAt) { it.substringBefore(':') }
                        state.copy(marks = state.marks + (entry.id to checked))
                    }
                }
            }
        }
    }

    private suspend fun claim(entry: SavedSearchEntry, nowEpochMs: Long): Boolean {
        val query = entry.search.replayKey()
        var claimed = false
        store.updateSavedSearchNewPosts { state ->
            claimed = state.queries[entry.id].let { it == null || it == query } &&
                newPostsCheckDue(listOf(state.attempts[entry.id]), nowEpochMs)
            if (!claimed) state
            else state.copy(
                attempts = state.attempts + (entry.id to nowEpochMs),
                queries = state.queries + (entry.id to query),
            )
        }
        return claimed
    }
}

internal fun SavedSearchEntry.newestFirst() =
    copy(search = search.copy(query = search.query.copy(sort = SortMode.NEWEST)))

suspend fun UiRestoreRepository.markSavedSearchPostsSeen(shown: Set<String>) {
    updateSavedSearchNewPosts { state ->
        if (state.marks.values.none { marks -> marks.newPostIds.any { it in shown } }) state
        else state.copy(marks = state.marks.mapValues { (_, marks) -> marks.seen { it in shown } })
    }
}

suspend fun UiRestoreRepository.followSavedSearchQueries(entries: List<SavedSearchEntry>) {
    followSavedSearches(entries.associate { it.id to it.search.replayKey() })
}

const val MAX_CHECKED_SAVED_SEARCHES = 8
