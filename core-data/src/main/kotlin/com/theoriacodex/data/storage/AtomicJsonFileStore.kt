package com.theoriacodex.data.storage

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException

class AtomicJsonFileStore internal constructor(
    private val ioDispatcher: CoroutineDispatcher,
    private val fileOperations: AtomicFileOperations,
) {
    constructor(ioDispatcher: CoroutineDispatcher = Dispatchers.IO) : this(ioDispatcher, DefaultAtomicFileOperations)

    suspend fun <T : Any> read(
        file: File,
        fallback: T,
        serializer: KSerializer<T>,
        logicalStore: String = file.name,
        onRecovery: (CorruptionRecovery) -> Unit = {},
    ): T {
        return withContext(ioDispatcher) {
            if (cleanedStores.add(file.absolutePath)) deleteOrphanedTempFiles(file)
            val path = file.toPath()
            if (Files.notExists(path)) return@withContext fallback
            if (!Files.exists(path)) throw IOException("Could not determine whether ${file.absolutePath} is readable")
            val bytes = fileOperations.readBytes(file)
            fun quarantine(reason: String) = recover(file, bytes, fallback, logicalStore, reason, onRecovery)
            val text = bytes.strictUtf8OrNull()
                ?: return@withContext quarantine("${file.name} is not valid UTF-8 JSON")
            if (text.isBlank()) return@withContext quarantine("${file.name} is empty")
            if (text.trim() == "null") return@withContext quarantine("${file.name} contains a null JSON value")
            try {
                DurableJson.decodeFromString(serializer, text)
            } catch (error: SerializationException) {
                error.cancellationCause()?.let { cancellation -> throw cancellation }
                quarantine("${file.name} contains malformed JSON")
            }
        }
    }

    private fun <T> recover(
        file: File,
        bytes: ByteArray,
        fallback: T,
        logicalStore: String,
        reason: String,
        onRecovery: (CorruptionRecovery) -> Unit,
    ): T {
        onRecovery(setAsideCorruptFile(file, bytes, logicalStore, reason, fileOperations))
        return fallback
    }

    suspend fun <T> write(file: File, payload: T, serializer: KSerializer<T>) {
        writePayload(file, maxBytes = null) { DurableJson.encodeToString(serializer, payload) }
    }

    suspend fun <T> writeIntent(file: File, payload: T, serializer: KSerializer<T>, maxBytes: Int) {
        require(maxBytes > 0)
        writePayload(file, maxBytes) { DurableJson.encodeToString(serializer, payload) }
    }

    private suspend fun writePayload(file: File, maxBytes: Int?, encode: () -> String) {
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            withContext(ioDispatcher) {
                val parent = file.absoluteFile.parentFile ?: File(".")
                val newParents = if (maxBytes == null) emptyList() else generateSequence(parent) { it.parentFile }
                    .takeWhile { !it.exists() }.toList()
                parent.mkdirs()
                val tempFile = synchronized(inFlightTempFiles) {
                    fileOperations.createTempFile(file).also { inFlightTempFiles += it.absolutePath }
                }
                try {
                    val bytes = encode().toByteArray(Charsets.UTF_8)
                    require(maxBytes == null || bytes.size <= maxBytes) { "${file.name} exceeds its intent size limit" }
                    fileOperations.replaceSynced(tempFile, file, bytes)
                    if (maxBytes != null) syncIntentDirectories(parent, newParents)
                    else fileOperations.syncDirectoryIfSupported(parent)
                } finally {
                    if (tempFile.exists()) {
                        tempFile.delete()
                    }
                    synchronized(inFlightTempFiles) { inFlightTempFiles -= tempFile.absolutePath }
                }
            }
        }
    }

    private fun syncIntentDirectories(parent: File, newParents: List<File>) {
        fileOperations.syncDirectory(parent)
        newParents.forEach { fileOperations.syncDirectory(it.parentFile ?: File(".")) }
    }
}

internal fun AtomicFileOperations.replaceSynced(tempFile: File, target: File, bytes: ByteArray) {
    writeAndSync(tempFile, bytes)
    try {
        moveAtomically(tempFile, target)
    } catch (_: AtomicMoveNotSupportedException) {
        replace(tempFile, target)
    }
}

private val cleanedStores: MutableSet<String> = ConcurrentHashMap.newKeySet()
private val inFlightTempFiles = mutableSetOf<String>()

private fun deleteOrphanedTempFiles(file: File) {
    val live = file.absoluteFile
    val liveModified = live.lastModified()
    if (liveModified == 0L) return
    val tempName = Regex("${Regex.escape(live.name)}\\.-?\\d+\\.tmp")
    synchronized(inFlightTempFiles) {
        live.parentFile?.listFiles { _, name -> tempName.matches(name) }.orEmpty()
            .filter { candidate ->
                candidate.absolutePath !in inFlightTempFiles && candidate.lastModified() in 1 until liveModified
            }
            .forEach(File::delete)
    }
}

internal interface AtomicFileOperations {
    fun createTempFile(target: File): File
    fun moveAtomically(tempFile: File, target: File)
    fun replace(tempFile: File, target: File)
    fun readBytes(file: File): ByteArray = file.readBytes()
    fun writeAndSync(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
    }
    fun syncDirectory(directory: File) {
        FileChannel.open(directory.toPath(), READ).use { it.force(true) }
    }
    fun syncDirectoryIfSupported(directory: File) {
        try {
            syncDirectory(directory)
        } catch (_: IOException) {
        }
    }
    fun moveWithoutReplace(source: File, target: File) {
        Files.move(source.toPath(), target.toPath())
    }
    fun exists(file: File): Boolean = file.exists()
    fun delete(file: File): Boolean = Files.deleteIfExists(file.toPath())
}

internal object DefaultAtomicFileOperations : AtomicFileOperations {
    override fun createTempFile(target: File): File {
        return File.createTempFile(
            "${target.name}.",
            ".tmp",
            target.parentFile ?: File("."),
        )
    }

    override fun moveAtomically(tempFile: File, target: File) {
        Files.move(tempFile.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }

    override fun replace(tempFile: File, target: File) {
        Files.move(tempFile.toPath(), target.toPath(), REPLACE_EXISTING)
    }
}

private fun ByteArray.strictUtf8OrNull(): String? = try {
    StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(this))
        .toString()
} catch (_: CharacterCodingException) {
    null
}

private fun Throwable.cancellationCause(): CancellationException? {
    return generateSequence(this as Throwable?) { error -> error.cause }
        .filterIsInstance<CancellationException>()
        .firstOrNull()
}
