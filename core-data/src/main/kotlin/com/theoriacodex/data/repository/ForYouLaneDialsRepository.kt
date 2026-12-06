package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AtomicJsonFileStore
import com.theoriacodex.data.storage.FileStateCell
import com.theoriacodex.data.storage.FileStoreRecoveryRegistry
import com.theoriacodex.data.storage.MemoryStateCell
import com.theoriacodex.data.storage.StateCell
import com.theoriacodex.data.storage.update
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.normalizeMatchToken
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

data class ForYouLaneDialKey(val source: SourceKey, val tag: String) {
    companion object {
        fun of(source: SourceKey, tag: String) = ForYouLaneDialKey(source, normalizeMatchToken(tag))
    }
}

data class ForYouLaneDials(
    val showLess: Set<ForYouLaneDialKey> = emptySet(),
    val snoozedUntil: Map<ForYouLaneDialKey, Long> = emptyMap(),
) {
    fun snoozedAt(now: Long): Set<ForYouLaneDialKey> = snoozedUntil.filterValues { it > now }.keys

    internal fun at(now: Long) = copy(snoozedUntil = snoozedUntil.filterValues { it > now })

    internal val empty: Boolean get() = showLess.isEmpty() && snoozedUntil.isEmpty()
}

interface ForYouLaneDialsRepository {
    fun observe(profileId: String): Flow<ForYouLaneDials>

    suspend fun update(profileId: String, transform: (ForYouLaneDials) -> ForYouLaneDials)

    suspend fun deleteProfile(profileId: String)
}

const val FOR_YOU_LANE_DIALS_FILE_NAME = "for_you_lane_dials.json"
private const val LOGICAL_STORE = "For You lane dials"

class FileBackedForYouLaneDialsRepository private constructor(repository: ForYouLaneDialsRepository) :
    ForYouLaneDialsRepository by repository {
    constructor(
        baseDirectory: File,
        isRetired: (profileId: String) -> Boolean = { false },
        now: () -> Long = System::currentTimeMillis,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        recoveryRegistry: FileStoreRecoveryRegistry = FileStoreRecoveryRegistry(),
    ) : this(fileBackedDials(baseDirectory.resolve(FOR_YOU_LANE_DIALS_FILE_NAME), isRetired, now, ioDispatcher, recoveryRegistry))
}

class InMemoryForYouLaneDialsRepository(now: () -> Long = System::currentTimeMillis) :
    ForYouLaneDialsRepository by CellForYouLaneDialsRepository(MemoryStateCell(emptyMap()), { false }, now)

private fun fileBackedDials(
    file: File,
    isRetired: (String) -> Boolean,
    now: () -> Long,
    ioDispatcher: CoroutineDispatcher,
    recoveryRegistry: FileStoreRecoveryRegistry,
): ForYouLaneDialsRepository {
    val store = AtomicJsonFileStore(ioDispatcher)
    val cell = FileStateCell(
        load = {
            recoveryRegistry.registerStore(LOGICAL_STORE, file)
            decodeLaneDials(store.read(file, ForYouLaneDialsFile(), ForYouLaneDialsFile.serializer(), LOGICAL_STORE, recoveryRegistry::record))
        },
        write = { profiles -> store.write(file, encodeLaneDials(profiles), ForYouLaneDialsFile.serializer()) },
    )
    return CellForYouLaneDialsRepository(cell, isRetired, now)
}

internal class CellForYouLaneDialsRepository(
    private val cell: StateCell<Map<String, ForYouLaneDials>>,
    private val isRetired: (String) -> Boolean,
    private val now: () -> Long,
) : ForYouLaneDialsRepository {
    override fun observe(profileId: String): Flow<ForYouLaneDials> =
        cell.data.map { it[profileId] ?: ForYouLaneDials() }.distinctUntilChanged().catch { error ->
            Diagnostics.report("for-you", "For You lane dials could not be read", error)
            emit(ForYouLaneDials())
        }

    override suspend fun update(profileId: String, transform: (ForYouLaneDials) -> ForYouLaneDials) = cell.update { profiles ->
        if (isRetired(profileId)) return@update profiles
        val at = now()
        val changed = profiles + (profileId to transform(profiles[profileId] ?: ForYouLaneDials()))
        changed.mapValues { (_, dials) -> dials.at(at) }.filterValues { !it.empty }
    }

    override suspend fun deleteProfile(profileId: String) = cell.update { it - profileId }
}

@Serializable
internal data class ForYouLaneDialsFile(
    @SerialName("schemaVersion") val schemaVersion: Int = 1,
    @SerialName("profiles") val profiles: Map<String, ForYouLaneDialsRecord> = emptyMap(),
)

@Serializable
internal data class ForYouLaneDialsRecord(
    @SerialName("showLess") val showLess: List<ForYouLaneDialRecord> = emptyList(),
    @SerialName("snoozed") val snoozed: List<ForYouLaneSnoozeRecord> = emptyList(),
)

@Serializable
internal data class ForYouLaneDialRecord(
    @SerialName("source") val source: String,
    @SerialName("tag") val tag: String,
)

@Serializable
internal data class ForYouLaneSnoozeRecord(
    @SerialName("source") val source: String,
    @SerialName("tag") val tag: String,
    @SerialName("until") val until: Long,
)

internal fun decodeLaneDials(file: ForYouLaneDialsFile): Map<String, ForYouLaneDials> {
    require(file.schemaVersion == 1) { "Unsupported For You lane dials schema ${file.schemaVersion}" }
    return file.profiles.mapValues { (_, record) ->
        ForYouLaneDials(
            showLess = record.showLess.mapNotNullTo(mutableSetOf()) { dialKey(it.source, it.tag) },
            snoozedUntil = record.snoozed.mapNotNull { dial -> dialKey(dial.source, dial.tag)?.let { it to dial.until } }.toMap(),
        )
    }.filterValues { !it.empty }
}

private fun dialKey(source: String, tag: String): ForYouLaneDialKey? =
    SourceKey.parse(source)?.let { ForYouLaneDialKey.of(it, tag) }?.takeIf { it.tag.isNotBlank() }

private fun encodeLaneDials(profiles: Map<String, ForYouLaneDials>) = ForYouLaneDialsFile(
    profiles = profiles.mapValues { (_, dials) ->
        ForYouLaneDialsRecord(
            showLess = dials.showLess.map { ForYouLaneDialRecord(it.source.id, it.tag) },
            snoozed = dials.snoozedUntil.map { (key, until) -> ForYouLaneSnoozeRecord(key.source.id, key.tag, until) },
        )
    },
)
