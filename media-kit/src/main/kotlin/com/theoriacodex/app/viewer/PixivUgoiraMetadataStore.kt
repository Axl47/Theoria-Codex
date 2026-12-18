package com.theoriacodex.app.viewer

import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.decodeEachOrSkip
import com.theoriacodex.domain.diagnostics.OffMainLabel
import com.theoriacodex.domain.diagnostics.OffMainWork
import com.theoriacodex.sources.pixiv.PixivUgoiraMetadataCache
import java.io.File
import java.io.IOException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal class PixivUgoiraMetadataStore(
    private val metadataDirectory: File,
    private val metadataCache: PixivUgoiraMetadataCache,
    private val archiveKeyOf: (zipUrl: String) -> String,
    private val heldArchiveKeys: () -> Set<String>,
) {
    fun cachedMetadata(postId: String): ParsedMetadata? =
        metadataCache.get(postId)?.let { runCatching { parseMetadata(it) }.getOrNull() }

    fun forget(postId: String, zipUrl: String) {
        metadataCache.remove(postId) { body -> runCatching { parseMetadata(body).zipUrl == zipUrl }.getOrDefault(true) }
    }

    fun storedMetadata(postId: String): ParsedMetadata? = cachedMetadata(postId)
        ?: metadataFile(postId).takeIf(File::isFile)?.let { file -> runCatching { parseMetadata(file.readText()) }.getOrNull() }

    fun persistMetadata(postId: String, metadata: ParsedMetadata) {
        val file = metadataFile(postId)
        val record = metadata.record().takeIf { it.length <= UGOIRA_METADATA_MAX_CHARS }
        if (record == null || file.isFile && runCatching(file::readText).getOrNull() == record) return
        metadataDirectory.mkdirs()
        val temporary = File(metadataDirectory, ".${file.name}.${System.nanoTime()}.tmp")
        try {
            runCatching {
                temporary.writeText(record)
                temporary.renameTo(file)
                val lists = metadataDirectory.listFiles().orEmpty()
                if (lists.size > UGOIRA_METADATA_MAX_FILES) pruneMetadata(lists)
            }
        } finally {
            temporary.delete()
        }
    }

    fun pruneMetadata(lists: Array<out File>): Boolean {
        val held = heldArchiveKeys()
        lists.filterNot { file -> archiveKey(file) in held }.forEach(File::delete)
        return held.isEmpty()
    }

    private fun archiveKey(metadataFile: File): String? = runCatching { archiveKeyOf(parseMetadata(metadataFile.readText()).zipUrl) }.getOrNull()

    private fun metadataFile(postId: String): File = File(metadataDirectory, "${postId.safeCacheComponent()}.json")

    fun parseMetadata(body: String): ParsedMetadata {
        OffMainWork.note(OffMainLabel.SOURCE_PARSE)
        val root = try {
            DurableJson.decodeFromString<UgoiraMetadataResponse>(body)
        } catch (_: SerializationException) {
            throw IOException("Pixiv ugoira metadata was not valid JSON")
        }
        val metadata = root.metadata ?: throw IOException("Pixiv ugoira metadata payload missing")
        val zipUrls = metadata.zipUrls ?: throw IOException("Pixiv ugoira zip_urls missing")
        val zipUrl = zipUrls["medium"] ?: zipUrls.values.firstOrNull() ?: throw IOException("Pixiv ugoira zip URL missing")
        val frameSpecs = metadata.frames.decodeEachOrSkip<UgoiraMetadataFrame>().mapNotNull { frame ->
            val file = frame.file.trim()
            if (file.isBlank()) null else UgoiraFrameSpec(fileName = file, delayMs = frame.delay.coerceAtLeast(16))
        }
        if (frameSpecs.isEmpty()) {
            throw IOException("Pixiv ugoira frames are empty")
        }
        return ParsedMetadata(zipUrl = zipUrl, frames = frameSpecs)
    }

    private fun String.safeCacheComponent(): String {
        return replace(Regex("[^A-Za-z0-9._-]"), "_").take(120).ifBlank { "ugoira" }
    }
}

internal data class ParsedMetadata(
    val zipUrl: String,
    val frames: List<UgoiraFrameSpec>,
) {
    fun record(): String = buildJsonObject {
        putJsonObject("ugoira_metadata") {
            putJsonObject("zip_urls") { put("medium", zipUrl) }
            putJsonArray("frames") {
                frames.forEach { frame ->
                    addJsonObject {
                        put("file", frame.fileName)
                        put("delay", frame.delayMs)
                    }
                }
            }
        }
    }.toString()
}

@Serializable
private class UgoiraMetadataResponse(
    @SerialName("ugoira_metadata")
    val metadata: UgoiraMetadataBody? = null,
)

@Serializable
private class UgoiraMetadataBody(
    @SerialName("zip_urls")
    val zipUrls: Map<String, String>? = null,
    @SerialName("frames")
    val frames: List<JsonElement> = emptyList(),
)

@Serializable
private class UgoiraMetadataFrame(
    @SerialName("file")
    val file: String = "",
    @SerialName("delay")
    val delay: Int = 50,
)

internal const val UGOIRA_METADATA_MAX_FILES = 256
private const val UGOIRA_METADATA_MAX_CHARS = 64 * 1024
