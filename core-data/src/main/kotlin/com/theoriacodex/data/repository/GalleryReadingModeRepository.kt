package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AtomicJsonFileStore
import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.FileStoreRecoveryRegistry
import com.theoriacodex.data.storage.MemoryStateCell
import com.theoriacodex.data.storage.StateCell
import com.theoriacodex.data.storage.decodeEachOrSkip
import com.theoriacodex.data.storage.jsonFileStateCell
import com.theoriacodex.data.storage.update
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.isExtensionSource
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.serializer

interface GalleryReadingModeRepository {
    fun observe(): Flow<Map<PostId, GalleryReadingMode>>
    suspend fun set(postId: PostId, mode: GalleryReadingMode)
    fun observeLayouts(): Flow<Map<PostId, PageLayout>>
    suspend fun setLayout(postId: PostId, layout: PageLayout)
    suspend fun choices(): GalleryReadingChoices
    suspend fun merge(restored: GalleryReadingChoices)
}

const val GALLERY_READING_MODES_FILE_NAME = "gallery_reading_modes.json"
const val MAX_GALLERY_READING_MODES = 2_000

class FileBackedGalleryReadingModeRepository private constructor(repository: GalleryReadingModeRepository) :
    GalleryReadingModeRepository by repository {
    constructor(
        baseDirectory: File,
        store: AtomicJsonFileStore = AtomicJsonFileStore(),
        entryLimit: Int = MAX_GALLERY_READING_MODES,
        recoveryRegistry: FileStoreRecoveryRegistry = FileStoreRecoveryRegistry(),
    ) : this(fileBackedGalleryReadingModes(baseDirectory.resolve(GALLERY_READING_MODES_FILE_NAME), store, entryLimit, recoveryRegistry))
}

class InMemoryGalleryReadingModeRepository :
    GalleryReadingModeRepository by CellGalleryReadingModeRepository(MemoryStateCell(GalleryReadingChoices()))

private fun fileBackedGalleryReadingModes(
    file: File,
    store: AtomicJsonFileStore,
    entryLimit: Int,
    recoveries: FileStoreRecoveryRegistry,
): GalleryReadingModeRepository {
    require(entryLimit > 0)
    val cell = jsonFileStateCell(
        file = file,
        logicalStore = "Gallery reading modes",
        schemaVersion = 1,
        empty = GalleryReadingModesFile(),
        serializer = serializer(),
        recoveries = recoveries,
        files = store,
        decode = { stored -> decodeGalleryReadingModes(stored, entryLimit) },
        encode = ::encodeGalleryReadingModes,
    )
    return CellGalleryReadingModeRepository(cell, entryLimit)
}

data class GalleryChoice<T>(val postId: PostId, val value: T)

data class GalleryReadingChoices(
    val modes: List<GalleryChoice<GalleryReadingMode>> = emptyList(),
    val layouts: List<GalleryChoice<PageLayout>> = emptyList(),
)

private fun <T> List<GalleryChoice<T>>.newestPerPost(limit: Int) = distinctBy { it.postId }.take(limit)

internal class CellGalleryReadingModeRepository(
    private val cell: StateCell<GalleryReadingChoices>,
    private val entryLimit: Int = MAX_GALLERY_READING_MODES,
) : GalleryReadingModeRepository {
    override fun observe(): Flow<Map<PostId, GalleryReadingMode>> =
        cell.data.map { choices -> choices.modes.associate { it.postId to it.value } }.distinctUntilChanged()

    override fun observeLayouts(): Flow<Map<PostId, PageLayout>> =
        cell.data.map { choices -> choices.layouts.associate { it.postId to it.value } }.distinctUntilChanged()

    override suspend fun set(postId: PostId, mode: GalleryReadingMode) = withContext(Dispatchers.Default) {
        cell.update { current ->
            current.copy(modes = (listOf(GalleryChoice(postId, mode)) + current.modes).newestPerPost(entryLimit))
        }
    }

    override suspend fun setLayout(postId: PostId, layout: PageLayout) = withContext(Dispatchers.Default) {
        cell.update { current ->
            current.copy(layouts = (listOf(GalleryChoice(postId, layout)) + current.layouts).newestPerPost(entryLimit))
        }
    }

    override suspend fun choices(): GalleryReadingChoices = cell.data.first()

    override suspend fun merge(restored: GalleryReadingChoices) = withContext(Dispatchers.Default) {
        cell.update { current ->
            GalleryReadingChoices(
                modes = (current.modes + restored.modes).newestPerPost(entryLimit),
                layouts = (current.layouts + restored.layouts).newestPerPost(entryLimit),
            )
        }
    }
}

@Serializable
internal data class GalleryReadingModesFile(
    @SerialName("schemaVersion")
    val schemaVersion: Int = 1,
    @SerialName("choices")
    val choices: JsonElement = JsonArray(emptyList()),
    @SerialName("layouts")
    val layouts: JsonElement = JsonArray(emptyList()),
)

@Serializable
internal data class GalleryReadingModeRecord(
    @SerialName("source")
    val source: String,
    @SerialName("postId")
    val postId: String,
    @SerialName("mode")
    val mode: String,
)

@Serializable
internal data class GalleryPageLayoutRecord(
    @SerialName("source")
    val source: String,
    @SerialName("postId")
    val postId: String,
    @SerialName("layout")
    val layout: String,
)

internal fun decodeGalleryReadingModes(
    document: GalleryReadingModesFile,
    entryLimit: Int = MAX_GALLERY_READING_MODES,
): GalleryReadingChoices {
    require(document.schemaVersion == 1) { "Unsupported gallery reading mode schema ${document.schemaVersion}" }
    val modes = requireNotNull(document.choices as? JsonArray) { "Gallery reading modes are not a list" }
    val layouts = requireNotNull(document.layouts as? JsonArray) { "Gallery page layouts are not a list" }
    return GalleryReadingChoices(
        modes = modes.decodeEachOrSkip<GalleryReadingModeRecord>()
            .mapNotNull { galleryChoice(it.source, it.postId) { GalleryReadingMode.valueOf(it.mode) } }.newestPerPost(entryLimit),
        layouts = layouts.decodeEachOrSkip<GalleryPageLayoutRecord>()
            .mapNotNull { galleryChoice(it.source, it.postId) { PageLayout.valueOf(it.layout) } }.newestPerPost(entryLimit),
    )
}

private fun <T> galleryChoice(source: String, postId: String, value: () -> T): GalleryChoice<T>? = runCatching {
    val key = SourceKey.parseOrThrow(source)
    if (key.isExtensionSource()) null else GalleryChoice(PostId(key, postId), value())
}.getOrNull()

internal fun encodeGalleryReadingModes(choices: GalleryReadingChoices) = GalleryReadingModesFile(
    choices = JsonArray(choices.modes.map { choice ->
        DurableJson.encodeToJsonElement(
            serializer<GalleryReadingModeRecord>(),
            GalleryReadingModeRecord(choice.postId.source.id, choice.postId.sourcePostId, choice.value.name),
        )
    }),
    layouts = JsonArray(choices.layouts.map { choice ->
        DurableJson.encodeToJsonElement(
            serializer<GalleryPageLayoutRecord>(),
            GalleryPageLayoutRecord(choice.postId.source.id, choice.postId.sourcePostId, choice.value.name),
        )
    }),
)
