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

    override fun syncDirectory(directory: File) {
        DefaultAtomicFileOperations.syncDirectory(directory)
        events += "sync folder ${directory.name.substringBefore('-')}"
    }

    override fun syncDirectoryIfSupported(directory: File) = syncDirectory(directory)

    override fun writeAndSync(file: File, bytes: ByteArray) {
        DefaultAtomicFileOperations.writeAndSync(file, bytes)
        events += "write ${file.name}"
    }

    fun beforeManifest(): List<String> = events.takeWhile { it != "write manifest.pending" }
}
