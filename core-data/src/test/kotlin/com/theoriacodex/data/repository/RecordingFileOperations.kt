package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AtomicFileOperations
import com.theoriacodex.data.storage.DefaultAtomicFileOperations
import java.io.File
import java.util.Collections

internal class RecordingFileOperations : AtomicFileOperations by DefaultAtomicFileOperations {
    val events: MutableList<String> = Collections.synchronizedList(mutableListOf())

    override fun syncFile(file: File) {
        DefaultAtomicFileOperations.syncFile(file)
        events += "sync ${file.name}"
    }

    override fun syncDirectoryIfSupported(directory: File) {
        DefaultAtomicFileOperations.syncDirectoryIfSupported(directory)
        events += "sync folder ${directory.name.substringBefore('-')}"
    }

    override fun writeAndSync(file: File, bytes: ByteArray) {
        DefaultAtomicFileOperations.writeAndSync(file, bytes)
        events += "write ${file.name}"
    }

    fun beforeManifest(): List<String> {
        val manifest = events.indexOf("write manifest.pending")
        check(manifest >= 0) { "No manifest was written: $events" }
        return events.subList(0, manifest).toList()
    }
}
