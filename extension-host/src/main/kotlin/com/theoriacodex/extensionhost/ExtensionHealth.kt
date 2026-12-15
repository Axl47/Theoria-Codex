package com.theoriacodex.extensionhost

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal class ExtensionHealth(private val file: File) {
    private val lock = Mutex()

    @Volatile private var stored: Record? = null

    suspend fun read(): Record = stored ?: lock.withLock { load() }

    suspend fun change(transform: (Record) -> Record): Boolean = lock.withLock {
        val before = load()
        val after = transform(before)
        if (after != before) write(after)
        after.latest != before.latest
    }

    private fun load(): Record = stored ?: decoded().also { stored = it }

    private fun decoded(): Record = try {
        json.decodeFromString(Record.serializer(), file.readText())
    } catch (_: IOException) {
        Record()
    } catch (_: IllegalArgumentException) {
        Record()
    }

    private fun write(record: Record) {
        stored = record
        val pending = File(file.path + ".new")
        try {
            file.parentFile?.mkdirs()
            pending.writeText(json.encodeToString(Record.serializer(), record))
            Files.move(pending.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: IOException) {
            pending.delete()
        }
    }

    @Serializable
    data class Record(val latest: Map<String, Offer> = emptyMap(), val checkedAtEpochMsByKey: Map<String, Long> = emptyMap())

    @Serializable
    data class Offer(val signer: String, val versionCode: Long)

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}
