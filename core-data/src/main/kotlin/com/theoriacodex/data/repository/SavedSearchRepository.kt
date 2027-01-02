package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AtomicJsonFileStore
import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.FileStoreRecoveryRegistry
import com.theoriacodex.data.storage.MemoryStateCell
import com.theoriacodex.data.storage.QueryStorageCodec
import com.theoriacodex.data.storage.QueryStorageRecord
import com.theoriacodex.data.storage.SAVED_SEARCH_SCHEMA_VERSION
import com.theoriacodex.data.storage.SavedSearchSnapshot
import com.theoriacodex.data.storage.SavedSearchSnapshotSerializer
import com.theoriacodex.data.storage.StateCell
import com.theoriacodex.data.storage.jsonFileStateCell
import com.theoriacodex.data.storage.sha256
import com.theoriacodex.data.storage.update
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.normalizedForMode
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.serializer

const val MAX_SAVED_SEARCHES = 200
const val MAX_SAVED_SEARCH_NAME_LENGTH = 80

data class SavedSearchEntry(
    val id: String,
    val name: String,
    val search: RecentSearchEntry,
    val savedAtEpochMs: Long,
)

fun RecentSearchEntry.replaysAs(other: RecentSearchEntry): Boolean = replayIdentity() == other.replayIdentity()

fun RecentSearchEntry.replayKey(): String = replayIdentity().let { identity ->
    val query = DurableJson.encodeToString(serializer<QueryStorageRecord>(), QueryStorageCodec.encode(identity.query))
    "${identity.kind.name}|${identity.sources.joinToString(",", transform = SourceKey::id)}|$query".toByteArray().sha256()
}

fun List<SavedSearchEntry>.replaying(search: RecentSearchEntry): List<SavedSearchEntry> = filter { it.search.replaysAs(search) }

fun SavedSearchEntry.newestFirst(): SavedSearchEntry =
    copy(search = search.copy(query = search.query.copy(sort = SortMode.NEWEST)))

data class SearchReplay(val kind: RecentSearchKind, val query: Query, val sources: List<SourceKey>)

fun RecentSearchEntry.replayIdentity() = SearchReplay(
    kind = kind,
    query = query.normalizedForMode(query.mode).query,
    sources = if (kind == RecentSearchKind.MULTI_SEARCH) sources.distinct().sortedBy(SourceKey::id) else emptyList(),
)

interface SavedSearchRepository {
    fun observeSavedSearches(): Flow<List<SavedSearchEntry>>
    suspend fun save(name: String, search: RecentSearchEntry): SavedSearchEntry
    suspend fun saveUnlessReplayed(name: String, search: RecentSearchEntry): SavedSearchEntry?
    suspend fun rename(id: String, name: String)
    suspend fun update(id: String, search: RecentSearchEntry): Boolean
    suspend fun remove(id: String)

    suspend fun restore(entry: SavedSearchEntry, position: Int)

    suspend fun replaceAll(entries: List<SavedSearchEntry>)

    suspend fun merge(entries: List<SavedSearchEntry>)

    suspend fun merged(entries: List<SavedSearchEntry>): List<SavedSearchEntry>
}

class FileBackedSavedSearchRepository private constructor(repository: SavedSearchRepository) :
    SavedSearchRepository by repository {
    constructor(
        baseDirectory: File,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        recoveryRegistry: FileStoreRecoveryRegistry = FileStoreRecoveryRegistry(),
        now: () -> Long = System::currentTimeMillis,
        newId: () -> String = { UUID.randomUUID().toString() },
        sourceName: (SourceKey) -> String = SourceKey::id,
    ) : this(fileBackedSavedSearches(baseDirectory, ioDispatcher, recoveryRegistry, now, newId, sourceName))
}

class InMemorySavedSearchRepository(
    initialEntries: List<SavedSearchEntry> = emptyList(),
    now: () -> Long = System::currentTimeMillis,
    newId: () -> String = { UUID.randomUUID().toString() },
) : SavedSearchRepository by CellSavedSearchRepository(
    MemoryStateCell(initialEntries.withForYouSearchesConverted(SourceKey::id).storable()), now, newId, SourceKey::id,
)

private fun fileBackedSavedSearches(
    baseDirectory: File,
    ioDispatcher: CoroutineDispatcher,
    recoveryRegistry: FileStoreRecoveryRegistry,
    now: () -> Long,
    newId: () -> String,
    sourceName: (SourceKey) -> String,
): SavedSearchRepository {
    val cell = jsonFileStateCell(
        file = baseDirectory.resolve("pinned_searches.json"),
        logicalStore = "Pinned searches",
        schemaVersion = SAVED_SEARCH_SCHEMA_VERSION,
        empty = SavedSearchSnapshot(emptyList()),
        serializer = SavedSearchSnapshotSerializer,
        recoveries = recoveryRegistry,
        files = AtomicJsonFileStore(ioDispatcher),
        decode = SavedSearchSnapshot::entries,
        encode = ::SavedSearchSnapshot,
    )
    runBlocking { cell.update { it.withForYouSearchesConverted(sourceName).storable() } }
    return CellSavedSearchRepository(cell, now, newId, sourceName)
}

private class CellSavedSearchRepository(
    private val cell: StateCell<List<SavedSearchEntry>>,
    private val now: () -> Long,
    private val newId: () -> String,
    private val sourceName: (SourceKey) -> String,
) : SavedSearchRepository {
    override fun observeSavedSearches(): Flow<List<SavedSearchEntry>> = cell.data

    override suspend fun save(name: String, search: RecentSearchEntry): SavedSearchEntry =
        cell.updateReturning { current -> current.saving(name, search) }

    override suspend fun saveUnlessReplayed(name: String, search: RecentSearchEntry): SavedSearchEntry? =
        cell.updateReturning { current ->
            if (current.any { it.search.replaysAs(search) }) current to null else current.saving(name, search)
        }

    private fun List<SavedSearchEntry>.saving(name: String, search: RecentSearchEntry): Pair<List<SavedSearchEntry>, SavedSearchEntry> {
        val normalizedName = validateSavedSearchName(name)
        val existing = replaying(search).firstOrNull()
        require(existing != null || size < MAX_SAVED_SEARCHES) {
            "You can pin up to $MAX_SAVED_SEARCHES searches. Remove one before adding another."
        }
        val entry = SavedSearchEntry(
            id = existing?.id ?: newId(),
            name = normalizedName,
            search = existing?.search ?: search,
            savedAtEpochMs = existing?.savedAtEpochMs ?: now(),
        )
        val next = if (existing == null) listOf(entry) + this else map { if (it.id == existing.id) entry else it }
        return next.storable() to entry
    }

    override suspend fun rename(id: String, name: String) = cell.update { current ->
        val normalizedName = validateSavedSearchName(name)
        require(current.any { it.id == id }) { "This saved search is no longer available." }
        current.map { if (it.id == id) it.copy(name = normalizedName) else it }.storable()
    }

    override suspend fun update(id: String, search: RecentSearchEntry): Boolean = cell.updateReturning { current ->
        val edited = requireNotNull(current.firstOrNull { it.id == id }) { "This saved search is no longer available." }
        if (edited.search.replaysAs(search)) return@updateReturning current to false
        current.firstOrNull { it.id != id && it.search.replaysAs(search) }?.let { other ->
            throw IllegalArgumentException("“${other.name}” already saves this search.")
        }
        current.map { if (it.id == id) it.copy(search = search) else it }.storable() to true
    }

    override suspend fun remove(id: String) = cell.update { current -> current.filterNot { it.id == id } }

    override suspend fun restore(entry: SavedSearchEntry, position: Int) = cell.update { current ->
        if (current.any { it.id == entry.id || it.search.replaysAs(entry.search) }) current
        else current.toMutableList().apply { add(position.coerceIn(0, size), entry) }.storable()
    }

    override suspend fun replaceAll(entries: List<SavedSearchEntry>) =
        cell.update { entries.withForYouSearchesConverted(sourceName).storable() }

    override suspend fun merge(entries: List<SavedSearchEntry>) = cell.update { it.mergedWith(entries).storable() }

    override suspend fun merged(entries: List<SavedSearchEntry>) = cell.value().mergedWith(entries)

    private fun List<SavedSearchEntry>.mergedWith(entries: List<SavedSearchEntry>): List<SavedSearchEntry> {
        val replacedIds = entries.filterNot { it.search.isRetiredForYouSearch }.mapTo(mutableSetOf(), SavedSearchEntry::id)
        return (entries + filterNot { it.id in replacedIds }).withForYouSearchesConverted(sourceName)
    }
}

private fun List<SavedSearchEntry>.storable(): List<SavedSearchEntry> = SavedSearchSnapshot.validated(this).entries

internal fun validateSavedSearchName(name: String): String {
    val trimmed = name.trim()
    require(trimmed.isNotEmpty()) { "Give this search a name." }
    require(trimmed.length <= MAX_SAVED_SEARCH_NAME_LENGTH) {
        "Search names can contain up to $MAX_SAVED_SEARCH_NAME_LENGTH characters."
    }
    return trimmed
}
