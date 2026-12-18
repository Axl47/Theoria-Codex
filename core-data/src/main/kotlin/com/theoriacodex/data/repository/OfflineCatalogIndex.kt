package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AtomicFileOperations
import com.theoriacodex.data.storage.DurableJson
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

internal class OfflineCatalogIndex(private val directory: File, private val fileOperations: AtomicFileOperations) {
    private val file = File(directory, OFFLINE_CATALOG_INDEX)
    private val pending = File(directory, PENDING_NAME)
    private var written: List<IndexedCopy>? = null

    fun owns(file: File): Boolean = file.name == OFFLINE_CATALOG_INDEX || file.name == PENDING_NAME

    fun read(): Map<String, IndexedCopy>? = runCatching {
        pending.delete()
        if (!file.isFile) return null
        val index = DurableJson.decodeFromString(IndexRecord.serializer(), file.readText())
        if (index.version != VERSION) return null
        written = index.copies
        index.copies.associateBy(IndexedCopy::folder).takeIf { it.size == index.copies.size }
    }.getOrNull()

    fun write(copies: List<IndexedCopy>) {
        if (copies == written) return
        runCatching {
            fileOperations.writeAndSync(pending, DurableJson.encodeToString(IndexRecord.serializer(), IndexRecord(VERSION, copies)).toByteArray())
            fileOperations.moveAtomically(pending, file)
            written = copies
            fileOperations.syncDirectoryIfSupported(directory)
        }.onFailure { pending.delete() }
    }

    @Serializable
    private class IndexRecord(
        @SerialName("version") val version: Int,
        @SerialName("copies") val copies: List<IndexedCopy>,
    )

    private companion object {
        const val PENDING_NAME = "$OFFLINE_CATALOG_INDEX.pending"
        const val VERSION = 1
    }
}

internal const val OFFLINE_CATALOG_INDEX = "catalog-index.json"

@Serializable
internal data class ManifestStamp(
    @SerialName("bytes") val bytes: Long,
    @SerialName("modified") val modifiedMs: Long,
) {
    companion object {
        fun of(manifest: File): ManifestStamp? = runCatching {
            val attributes = Files.readAttributes(manifest.toPath(), BasicFileAttributes::class.java)
            ManifestStamp(attributes.size(), attributes.lastModifiedTime().toMillis()).takeIf { attributes.isRegularFile }
        }.getOrNull()
    }
}

@Serializable
internal data class IndexedCopy(
    @SerialName("folder") val folder: String,
    @SerialName("source") val source: String,
    @SerialName("post") val post: String,
    @SerialName("owners") val owners: List<String>,
    @SerialName("media") val media: Int,
    @SerialName("bytes") val bytes: Long,
    @SerialName("manifest") val manifest: ManifestStamp,
    @SerialName("lead") val leadPages: List<IndexedPage> = emptyList(),
)

@Serializable
internal data class IndexedPage(
    @SerialName("path") val path: String,
    @SerialName("mime") val mime: String? = null,
)
