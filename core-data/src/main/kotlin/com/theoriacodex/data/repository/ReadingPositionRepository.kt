package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AtomicJsonFileStore
import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.FileStoreRecoveryRegistry
import com.theoriacodex.data.storage.MemoryStateCell
import com.theoriacodex.data.storage.StateCell
import com.theoriacodex.data.storage.decodeEachOrSkip
import com.theoriacodex.data.storage.jsonFileStateCell
import com.theoriacodex.data.storage.WriteBehind
import com.theoriacodex.data.storage.update
import com.theoriacodex.data.storage.writeBehind
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.serializer

data class ReadingPosition(
    val postId: PostId,
    val section: RecentPostSection,
    val mediaNumber: Int,
    val lastViewedAt: Long,
) {
    init {
        require(mediaNumber > 0)
        require(lastViewedAt >= 0L)
    }
}

interface ReadingPositionRepository {
    fun observe(): Flow<List<ReadingPosition>>
    suspend fun get(postId: PostId, section: RecentPostSection): ReadingPosition?
    suspend fun record(position: ReadingPosition)
    suspend fun snapshot(): List<ReadingPosition>
    suspend fun replace(positions: List<ReadingPosition>)
    suspend fun merge(positions: List<ReadingPosition>)
}

const val READING_POSITIONS_FILE_NAME = "reading_positions.json"
const val MAX_READING_POSITIONS = 2_000

internal const val READING_POSITION_COALESCE_MS = 5_000L

class FileBackedReadingPositionRepository private constructor(repository: ReadingPositionRepository) :
    ReadingPositionRepository by repository {
    constructor(
        baseDirectory: File,
        store: AtomicJsonFileStore = AtomicJsonFileStore(),
        entryLimit: Int = MAX_READING_POSITIONS,
        writeBehind: WriteBehind? = null,
        recoveryRegistry: FileStoreRecoveryRegistry = FileStoreRecoveryRegistry(),
    ) : this(fileBackedReadingPositions(baseDirectory.resolve(READING_POSITIONS_FILE_NAME), store, entryLimit, writeBehind, recoveryRegistry))
}

private fun fileBackedReadingPositions(
    file: File,
    store: AtomicJsonFileStore,
    entryLimit: Int,
    writeBehind: WriteBehind?,
    recoveries: FileStoreRecoveryRegistry,
): ReadingPositionRepository {
    require(entryLimit > 0)
    val cell = jsonFileStateCell(
        file = file,
        logicalStore = "Reading positions",
        schemaVersion = 1,
        empty = ReadingPositionsFile(),
        serializer = serializer(),
        recoveries = recoveries,
        files = store,
        decode = { stored -> decodeReadingPositions(stored, entryLimit) },
        encode = ::encodeReadingPositions,
    )
    return CellReadingPositionRepository(cell.writeBehind(writeBehind), entryLimit)
}

internal class CellReadingPositionRepository(
    private val cell: StateCell<List<ReadingPosition>>,
    private val entryLimit: Int = MAX_READING_POSITIONS,
) : ReadingPositionRepository {
    override fun observe(): Flow<List<ReadingPosition>> = cell.data

    override suspend fun get(postId: PostId, section: RecentPostSection): ReadingPosition? =
        cell.value().firstOrNull { it.postId == postId && it.section == section }

    override suspend fun snapshot(): List<ReadingPosition> = cell.value().toList()

    override suspend fun record(position: ReadingPosition) = cell.update { current ->
        val previous = current.firstOrNull { it.postId == position.postId && it.section == position.section }
        when {
            previous != null && previous.lastViewedAt > position.lastViewedAt -> current
            previous != null && previous.repeatsNewest(position, current) -> current
            else -> normalizeReadingPositions(listOf(position) + current, entryLimit)
        }
    }

    private fun ReadingPosition.repeatsNewest(next: ReadingPosition, current: List<ReadingPosition>): Boolean =
        mediaNumber == next.mediaNumber &&
            next.lastViewedAt - lastViewedAt < READING_POSITION_COALESCE_MS &&
            current.firstOrNull() == this

    override suspend fun replace(positions: List<ReadingPosition>) {
        cell.update { normalizeReadingPositions(positions, entryLimit) }
        cell.flush()
    }

    override suspend fun merge(positions: List<ReadingPosition>) {
        cell.update { current -> normalizeReadingPositions(current + positions, entryLimit) }
        cell.flush()
    }


}

@Serializable
internal data class ReadingPositionsFile(
    @SerialName("schemaVersion")
    val schemaVersion: Int = 1,
    @SerialName("positions")
    val positions: JsonElement = JsonArray(emptyList()),
)

@Serializable
internal data class ReadingPositionRecord(
    @SerialName("source")
    val source: String,
    @SerialName("postId")
    val postId: String,
    @SerialName("section")
    val section: String,
    @SerialName("mediaNumber")
    val mediaNumber: Int,
    @SerialName("lastViewedAt")
    val lastViewedAt: Long,
)

internal fun decodeReadingPositions(document: ReadingPositionsFile, entryLimit: Int = MAX_READING_POSITIONS): List<ReadingPosition> {
    require(document.schemaVersion == 1) { "Unsupported reading-position schema ${document.schemaVersion}" }
    val entries = requireNotNull(document.positions as? JsonArray) { "Reading positions are not a list" }
    val decoded = entries.decodeEachOrSkip<ReadingPositionRecord>().mapNotNull { record ->
        runCatching {
            ReadingPosition(
                postId = PostId(SourceKey.parseOrThrow(record.source), record.postId),
                section = RecentPostSection.valueOf(record.section),
                mediaNumber = record.mediaNumber,
                lastViewedAt = record.lastViewedAt,
            )
        }.getOrNull()
    }
    return normalizeReadingPositions(decoded, entryLimit)
}

private fun encodeReadingPositions(updated: List<ReadingPosition>) = ReadingPositionsFile(
    positions = JsonArray(updated.map { position ->
        DurableJson.encodeToJsonElement(
            serializer<ReadingPositionRecord>(),
            ReadingPositionRecord(
                source = position.postId.source.id,
                postId = position.postId.sourcePostId,
                section = position.section.name,
                mediaNumber = position.mediaNumber,
                lastViewedAt = position.lastViewedAt,
            ),
        )
    }),
)

class InMemoryReadingPositionRepository :
    ReadingPositionRepository by CellReadingPositionRepository(MemoryStateCell(emptyList()))

private fun normalizeReadingPositions(positions: List<ReadingPosition>, limit: Int): List<ReadingPosition> = positions
    .sortedByDescending(ReadingPosition::lastViewedAt)
    .distinctBy { it.postId to it.section }
    .take(limit)
