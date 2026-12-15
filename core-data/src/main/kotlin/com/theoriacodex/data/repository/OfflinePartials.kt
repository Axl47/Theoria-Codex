package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AtomicFileOperations
import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.mediaFileExtension
import com.theoriacodex.data.storage.sha256
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption.WRITE
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

internal class OfflinePartials(private val directory: File, private val fileOperations: AtomicFileOperations) {
    fun owns(folder: File): Boolean = folder.name.startsWith(PREFIX)

    fun folder(id: PostId, identity: String) = File(directory, "${key(id)}-${identity.toByteArray().sha256()}")

    fun of(id: PostId): List<File> = all().filter { it.key() == key(id) }

    fun outside(ids: Set<PostId>): List<File> {
        val kept = ids.mapTo(HashSet(), ::key)
        return all().filter { it.key() !in kept }
    }

    fun open(folder: File, owner: String, id: PostId, identity: String) {
        if (read(folder)?.owner == owner) return
        folder.deleteRecursively()
        folder.mkdirs()
        val record = PartialRecord(VERSION, owner, id.source.id, id.sourcePostId, identity)
        val pending = File(folder, "$RECORD_NAME.pending")
        fileOperations.writeAndSync(pending, DurableJson.encodeToString(PartialRecord.serializer(), record).toByteArray())
        fileOperations.moveAtomically(pending, File(folder, RECORD_NAME))
    }

    fun read(folder: File): Partial? {
        val record = runCatching { DurableJson.decodeFromString<PartialRecord>(File(folder, RECORD_NAME).readText()) }.getOrNull()
        val source = record?.takeIf { it.version == VERSION }?.let { SourceKey.parse(it.source) } ?: return null
        val id = PostId(source, record.post)
        if (folder.name != folder(id, record.identity).name) return null
        return Partial(record.owner, id, folder.walkTopDown().filter(File::isFile).sumOf(File::length))
    }

    fun finished(folder: File, media: List<ImageRef>, reuses: (ImageRef) -> Boolean): Map<Int, String> {
        val names = media.withIndex().filter { (_, ref) -> ref.mime != null && reuses(ref) }
            .associate { (index, ref) -> "$index.${mediaFileExtension(ref.mime, ref.url)}" to index }
        val finished = HashMap<Int, String>()
        folder.listFiles().orEmpty().forEach { file ->
            val index = names[file.name]?.takeIf { file.length() > 0L }
            when {
                index != null -> finished[index] = file.name
                file.name != RECORD_NAME && !UNFINISHED.matches(file.name) -> file.delete()
            }
        }
        return finished
    }

    fun sync(file: File) = FileChannel.open(file.toPath(), WRITE).use { it.force(true) }

    fun keepOnly(folder: File, names: Set<String>) = folder.listFiles().orEmpty().filter { it.name !in names }.forEach(File::delete)

    private fun all(): List<File> = directory.listFiles().orEmpty().filter(::owns)

    private fun key(id: PostId) = "$PREFIX${postCacheKey(id)}"

    private fun File.key() = name.substringBeforeLast('-')

    class Partial(val owner: String, val id: PostId, val bytes: Long)

    @Serializable
    private class PartialRecord(
        @SerialName("version") val version: Int,
        @SerialName("owner") val owner: String,
        @SerialName("source") val source: String,
        @SerialName("post") val post: String,
        @SerialName("identity") val identity: String,
    )

    private companion object {
        const val PREFIX = ".partial-"
        const val RECORD_NAME = "partial.json"
        const val VERSION = 1
        val UNFINISHED = Regex("""\d+\.part(\..+)?""")
    }
}
