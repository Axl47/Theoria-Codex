package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AtomicJsonFileStore
import com.theoriacodex.data.storage.FileStateCell
import com.theoriacodex.data.storage.FileStoreRecoveryRegistry
import com.theoriacodex.data.storage.MemoryStateCell
import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.StateCell
import com.theoriacodex.data.storage.UnsupportedStoreSchemaException
import com.theoriacodex.data.storage.storedVersion
import com.theoriacodex.data.storage.update
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.normalizeMatchToken
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.serializer

data class ForYouLaneDialKey(val source: SourceKey, val tag: String) {
    companion object {
        fun of(source: SourceKey, tag: String) = ForYouLaneDialKey(source, normalizeMatchToken(tag))
    }
}

data class ForYouLaneDials(
    val showLess: Set<ForYouLaneDialKey> = emptySet(),
    val snoozed: Map<ForYouLaneDialKey, Long> = emptyMap(),
) {
    val isEmpty: Boolean get() = showLess.isEmpty() && snoozed.isEmpty()

    fun snoozedOn(epochDay: Long): Set<ForYouLaneDialKey> = snoozed.filterValues { it == epochDay }.keys
}

interface ForYouLaneDialsRepository {
    fun observe(profileId: String): Flow<ForYouLaneDials>

    suspend fun update(profileId: String, transform: (ForYouLaneDials) -> ForYouLaneDials)

    suspend fun deleteProfile(profileId: String)

    suspend fun awaitReady() = Unit
}

const val FOR_YOU_LANE_DIALS_FILE_NAME = "for_you_lane_dials.json"
private const val LOGICAL_STORE = "For You lane dials"
private const val LANE_DIALS_SCHEMA = 1

class FileBackedForYouLaneDialsRepository private constructor(repository: ForYouLaneDialsRepository) :
    ForYouLaneDialsRepository by repository {
    constructor(
        baseDirectory: File,
        isRetired: (profileId: String) -> Boolean = { false },
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        recoveryRegistry: FileStoreRecoveryRegistry = FileStoreRecoveryRegistry(),
    ) : this(fileBackedDials(baseDirectory.resolve(FOR_YOU_LANE_DIALS_FILE_NAME), isRetired, ioDispatcher, recoveryRegistry))
}

class InMemoryForYouLaneDialsRepository :
    ForYouLaneDialsRepository by CellForYouLaneDialsRepository(MemoryStateCell(emptyMap()), { false })

private fun fileBackedDials(
    file: File,
    isRetired: (String) -> Boolean,
    ioDispatcher: CoroutineDispatcher,
    recoveryRegistry: FileStoreRecoveryRegistry,
): ForYouLaneDialsRepository {
    val store = AtomicJsonFileStore(ioDispatcher)
    val cell = FileStateCell(
        load = {
            recoveryRegistry.registerStore(LOGICAL_STORE, file)
            decodeLaneDials(store.read(file, ForYouLaneDialsFile(), VersionedLaneDialsFile, LOGICAL_STORE, recoveryRegistry::record))
        },
        write = { profiles -> store.write(file, encodeLaneDials(profiles), serializer<ForYouLaneDialsFile>()) },
    )
    return CellForYouLaneDialsRepository(cell, isRetired)
}

internal class CellForYouLaneDialsRepository(
    private val cell: StateCell<Map<String, ForYouLaneDials>>,
    private val isRetired: (String) -> Boolean,
) : ForYouLaneDialsRepository {
    private val written = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observe(profileId: String): Flow<ForYouLaneDials> = written.transformLatest {
        runCatchingPreservingCancellation { cell.value() }
            .onSuccess { emitAll(cell.data.map { profiles -> profiles[profileId] ?: ForYouLaneDials() }) }
            .onFailure { error ->
                Diagnostics.report("for-you", "For You lane dials could not be read", error)
                emit(ForYouLaneDials())
            }
    }.distinctUntilChanged()

    override suspend fun update(profileId: String, transform: (ForYouLaneDials) -> ForYouLaneDials) = changing {
        cell.update { profiles ->
            if (isRetired(profileId)) return@update profiles
            val changed = profiles + (profileId to transform(profiles[profileId] ?: ForYouLaneDials()))
            changed.filterValues { !it.isEmpty }
        }
    }

    override suspend fun deleteProfile(profileId: String) = changing { cell.update { it - profileId } }

    override suspend fun awaitReady() {
        cell.value()
        written.update { it + 1 }
    }

    private suspend fun changing(write: suspend () -> Unit) {
        write()
        written.update { it + 1 }
    }
}

@Serializable
internal data class ForYouLaneDialsFile(
    @SerialName("schemaVersion") val schemaVersion: Int = LANE_DIALS_SCHEMA,
    @SerialName("profiles") val profiles: Map<String, ForYouLaneDialsRecord> = emptyMap(),
)

@Serializable
internal data class ForYouLaneDialsRecord(
    @SerialName("showLess") val showLess: List<ForYouLaneDialRecord> = emptyList(),
    @SerialName("snoozed") val snoozed: List<ForYouLaneSnoozeRecord> = emptyList(),
)

@Serializable
internal data class ForYouLaneSnoozeRecord(
    @SerialName("source") val source: String,
    @SerialName("tag") val tag: String,
    @SerialName("epochDay") val epochDay: Long = 0L,
)

@Serializable
internal data class ForYouLaneDialRecord(
    @SerialName("source") val source: String,
    @SerialName("tag") val tag: String,
)

internal object VersionedLaneDialsFile : KSerializer<ForYouLaneDialsFile> {
    private val plain = serializer<ForYouLaneDialsFile>()

    override val descriptor: SerialDescriptor = plain.descriptor

    override fun serialize(encoder: Encoder, value: ForYouLaneDialsFile) = plain.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): ForYouLaneDialsFile {
        val tree = (decoder as JsonDecoder).decodeJsonElement()
        val stored = tree.storedVersion("schemaVersion")
        if (stored != null && stored > LANE_DIALS_SCHEMA) throw UnsupportedStoreSchemaException(LOGICAL_STORE, stored, LANE_DIALS_SCHEMA)
        if (stored != null && stored < LANE_DIALS_SCHEMA) throw SerializationException("Unsupported For You lane dials schema $stored")
        return DurableJson.decodeFromJsonElement(plain, tree)
    }
}

internal fun decodeLaneDials(file: ForYouLaneDialsFile): Map<String, ForYouLaneDials> {
    return file.profiles.mapValues { (_, record) ->
        ForYouLaneDials(
            showLess = record.showLess.mapNotNullTo(mutableSetOf()) { dialKey(it.source, it.tag) },
            snoozed = record.snoozed.mapNotNull { snooze -> dialKey(snooze.source, snooze.tag)?.let { it to snooze.epochDay } }.toMap(),
        )
    }.filterValues { !it.isEmpty }
}

private fun dialKey(source: String, tag: String): ForYouLaneDialKey? =
    SourceKey.parse(source)?.let { ForYouLaneDialKey.of(it, tag) }?.takeIf { it.tag.isNotBlank() }

private fun encodeLaneDials(profiles: Map<String, ForYouLaneDials>) = ForYouLaneDialsFile(
    profiles = profiles.toSortedMap().mapValues { (_, dials) ->
        ForYouLaneDialsRecord(
            showLess = dials.showLess.sortedWith(KEY_ORDER).map { ForYouLaneDialRecord(it.source.id, it.tag) },
            snoozed = dials.snoozed.entries.sortedWith(compareBy(KEY_ORDER) { it.key })
                .map { (key, day) -> ForYouLaneSnoozeRecord(key.source.id, key.tag, day) },
        )
    },
)

private val KEY_ORDER = compareBy<ForYouLaneDialKey>({ it.source.id }, { it.tag })
