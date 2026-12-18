package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AtomicFileOperations
import com.theoriacodex.data.storage.CURRENT_POST_STORAGE_SCHEMA_VERSION
import com.theoriacodex.data.storage.DurableJson
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer

internal class OfflineCatalogIndex(
    private val directory: File,
    private val fileOperations: AtomicFileOperations,
    private val manifestVersion: Int,
) {
    private val file = File(directory, OFFLINE_CATALOG_INDEX)
    private val pending = File(directory, PENDING_NAME)
    private var written: List<IndexedCopy>? = null

    fun owns(file: File): Boolean = file.name == OFFLINE_CATALOG_INDEX || file.name == PENDING_NAME

    fun read(): Map<String, IndexedCopy>? = runCatching {
        pending.delete()
        if (!file.isFile) return null
        val index = DurableJson.decodeFromString(serializer<IndexRecord>(), file.readText())
        if (index.version != VERSION || index.rules != rules()) return null
        index.copies.associateBy(IndexedCopy::folder).takeIf { it.size == index.copies.size }?.also { written = index.copies }
    }.getOrNull()

    fun write(copies: List<IndexedCopy>) {
        if (copies == written) return
        runCatching {
            if (copies.isEmpty()) check(!file.exists() || file.delete()) else writeFile(copies)
            written = copies
        }.onFailure {
            pending.delete()
            file.delete()
            written = null
        }
    }

    private fun writeFile(copies: List<IndexedCopy>) {
        pending.writeBytes(DurableJson.encodeToString(serializer<IndexRecord>(), IndexRecord(VERSION, rules(), copies)).toByteArray())
        fileOperations.moveAtomically(pending, file)
    }

    private fun rules() = IndexRules(manifestVersion, CURRENT_POST_STORAGE_SCHEMA_VERSION, directory.absoluteFile.toPath().normalize().toString())

    @Serializable
    private data class IndexRules(
        @SerialName("manifestVersion") val manifestVersion: Int,
        @SerialName("postSchema") val postSchema: Int,
        @SerialName("folder") val folder: String,
    )

    @Serializable
    private class IndexRecord(
        @SerialName("version") val version: Int,
        @SerialName("rules") val rules: IndexRules,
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
