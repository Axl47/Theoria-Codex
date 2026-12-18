package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AtomicJsonFileStore
import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.FileStateCell
import com.theoriacodex.data.storage.MemoryStateCell
import com.theoriacodex.data.storage.StateCell
import com.theoriacodex.data.storage.decodeEachOrSkip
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
}

const val GALLERY_READING_MODES_FILE_NAME = "gallery_reading_modes.json"
const val MAX_GALLERY_READING_MODES = 2_000

class FileBackedGalleryReadingModeRepository private constructor(repository: GalleryReadingModeRepository) :
    GalleryReadingModeRepository by repository {
    constructor(
        baseDirectory: File,
        store: AtomicJsonFileStore = AtomicJsonFileStore(),
        entryLimit: Int = MAX_GALLERY_READING_MODES,
    ) : this(fileBackedGalleryReadingModes(baseDirectory.resolve(GALLERY_READING_MODES_FILE_NAME), store, entryLimit))
}

class InMemoryGalleryReadingModeRepository :
    GalleryReadingModeRepository by CellGalleryReadingModeRepository(MemoryStateCell(GalleryReadingChoices()))

private fun fileBackedGalleryReadingModes(file: File, store: AtomicJsonFileStore, entryLimit: Int): GalleryReadingModeRepository {
    require(entryLimit > 0)
    val cell = FileStateCell(
        load = { decodeGalleryReadingModes(store.read(file, GalleryReadingModesFile(), serializer<GalleryReadingModesFile>()), entryLimit) },
        write = { choices -> store.write(file, encodeGalleryReadingModes(choices), serializer<GalleryReadingModesFile>()) },
    )
    return CellGalleryReadingModeRepository(cell, entryLimit)
}

internal data class GalleryReadingModeChoice(val postId: PostId, val mode: GalleryReadingMode)

internal data class GalleryPageLayoutChoice(val postId: PostId, val layout: PageLayout)

internal data class GalleryReadingChoices(
    val modes: List<GalleryReadingModeChoice> = emptyList(),
    val layouts: List<GalleryPageLayoutChoice> = emptyList(),
)

internal class CellGalleryReadingModeRepository(
    private val cell: StateCell<GalleryReadingChoices>,
    private val entryLimit: Int = MAX_GALLERY_READING_MODES,
) : GalleryReadingModeRepository {
    override fun observe(): Flow<Map<PostId, GalleryReadingMode>> =
        cell.data.map { choices -> choices.modes.associate { it.postId to it.mode } }.distinctUntilChanged()

    override fun observeLayouts(): Flow<Map<PostId, PageLayout>> =
        cell.data.map { choices -> choices.layouts.associate { it.postId to it.layout } }.distinctUntilChanged()

    override suspend fun set(postId: PostId, mode: GalleryReadingMode) = withContext(Dispatchers.Default) {
        cell.update { current ->
            current.copy(modes = (listOf(GalleryReadingModeChoice(postId, mode)) + current.modes).distinctBy { it.postId }.take(entryLimit))
        }
    }

    override suspend fun setLayout(postId: PostId, layout: PageLayout) = withContext(Dispatchers.Default) {
        cell.update { current ->
            current.copy(layouts = (listOf(GalleryPageLayoutChoice(postId, layout)) + current.layouts).distinctBy { it.postId }.take(entryLimit))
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
        modes = modes.decodeEachOrSkip<GalleryReadingModeRecord>().mapNotNull { record ->
            galleryId(record.source, record.postId)?.let { id ->
                runCatching { GalleryReadingModeChoice(id, GalleryReadingMode.valueOf(record.mode)) }.getOrNull()
            }
        }.distinctBy { it.postId }.take(entryLimit),
        layouts = layouts.decodeEachOrSkip<GalleryPageLayoutRecord>().mapNotNull { record ->
            galleryId(record.source, record.postId)?.let { id ->
                runCatching { GalleryPageLayoutChoice(id, PageLayout.valueOf(record.layout)) }.getOrNull()
            }
        }.distinctBy { it.postId }.take(entryLimit),
    )
}

private fun galleryId(source: String, postId: String): PostId? =
    runCatching { SourceKey.parseOrThrow(source) }.getOrNull()?.takeUnless { it.isExtensionSource() }?.let { PostId(it, postId) }

private fun encodeGalleryReadingModes(choices: GalleryReadingChoices) = GalleryReadingModesFile(
    choices = JsonArray(choices.modes.map { choice ->
        DurableJson.encodeToJsonElement(
            serializer<GalleryReadingModeRecord>(),
            GalleryReadingModeRecord(choice.postId.source.id, choice.postId.sourcePostId, choice.mode.name),
        )
    }),
    layouts = JsonArray(choices.layouts.map { choice ->
        DurableJson.encodeToJsonElement(
            serializer<GalleryPageLayoutRecord>(),
            GalleryPageLayoutRecord(choice.postId.source.id, choice.postId.sourcePostId, choice.layout.name),
        )
    }),
)
