package com.theoriacodex.app.viewer

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

data class UgoiraFrameSpec(
    val fileName: String,
    val delayMs: Int,
)

internal data class UgoiraArchiveStats(
    val compressedBytes: Long,
    val expandedBytes: Long,
    val frameCount: Int,
)

internal class UgoiraArchiveDamaged(message: String = "Pixiv ugoira archive is damaged", cause: Throwable? = null) :
    IOException(message, cause)

internal inline fun <T> readingUgoiraZip(block: () -> T): T = try {
    block()
} catch (malformed: ZipException) {
    throw UgoiraArchiveDamaged(cause = malformed)
} catch (truncated: EOFException) {
    throw UgoiraArchiveDamaged(cause = truncated)
} catch (malformed: IllegalArgumentException) {
    throw UgoiraArchiveDamaged(cause = malformed)
}

internal fun validateUgoiraArchive(
    archive: File,
    specs: List<UgoiraFrameSpec>,
    checkCancelled: () -> Unit = {},
): UgoiraArchiveStats {
    validateArchiveEnvelope(archive, specs)
    return readingUgoiraZip {
        ZipFile(archive).use { zip ->
            val entries = checkEntries(zip, specs)
            UgoiraArchiveStats(
                compressedBytes = archive.length(),
                expandedBytes = measureExpandedBytes(zip, entries, checkCancelled),
                frameCount = specs.size,
            )
        }
    }
}

internal fun checkUgoiraArchiveStructure(archive: File, specs: List<UgoiraFrameSpec>) =
    openCheckedUgoiraZip(archive, specs).close()

internal fun openCheckedUgoiraZip(archive: File, specs: List<UgoiraFrameSpec>): ZipFile {
    validateArchiveEnvelope(archive, specs)
    return readingUgoiraZip {
        val zip = ZipFile(archive)
        try {
            zip.also { checkEntries(it, specs) }
        } catch (error: Throwable) {
            zip.close()
            throw error
        }
    }
}

private fun checkEntries(zip: ZipFile, specs: List<UgoiraFrameSpec>): List<ZipEntry> {
    checkUgoiraFrameSpecs(specs)
    val expected = specs.mapTo(HashSet(), UgoiraFrameSpec::fileName)
    val entries = ArrayList<ZipEntry>(specs.size)
    val seen = HashSet<String>(specs.size)
    var declaredBytes = 0L
    for (entry in zip.entries()) {
        if (entry.isDirectory) continue
        if (!isSafeUgoiraEntryName(entry.name) || !seen.add(entry.name)) {
            throw UgoiraArchiveDamaged("Pixiv ugoira archive contains unsafe or duplicate entries")
        }
        if (entry.name !in expected) throw UgoiraArchiveDamaged("Pixiv ugoira metadata does not match archive entries")
        if (entry.size > UGOIRA_MAX_FRAME_EXPANDED_BYTES) throw IOException("Pixiv ugoira frame exceeds expanded-byte limit")
        declaredBytes += entry.size.coerceAtLeast(0L)
        if (declaredBytes > UGOIRA_MAX_TOTAL_EXPANDED_BYTES) {
            throw IOException("Pixiv ugoira archive exceeds expanded-byte limit")
        }
        entries += entry
    }
    if (entries.size != expected.size) throw UgoiraArchiveDamaged("Pixiv ugoira metadata does not match archive entries")
    return entries
}

private fun validateArchiveEnvelope(archive: File, specs: List<UgoiraFrameSpec>) {
    if (!archive.isFile || archive.length() <= 0L) throw UgoiraArchiveDamaged("Pixiv ugoira archive is empty")
    if (archive.length() > UGOIRA_MAX_COMPRESSED_BYTES) {
        throw IOException("Pixiv ugoira archive exceeds compressed-byte limit")
    }
    checkUgoiraFrameSpecs(specs)
}

internal fun checkUgoiraFrameSpecs(specs: List<UgoiraFrameSpec>) {
    if (specs.isEmpty() || specs.size > UGOIRA_MAX_FRAME_COUNT) {
        throw IOException("Pixiv ugoira frame count is outside the supported range")
    }
    val names = specs.map(UgoiraFrameSpec::fileName)
    if (names.any { name -> !isSafeUgoiraEntryName(name) } || names.toSet().size != specs.size) {
        throw IOException("Pixiv ugoira metadata contains unsafe or duplicate frame names")
    }
}

private fun measureExpandedBytes(
    zip: ZipFile,
    entries: List<ZipEntry>,
    checkCancelled: () -> Unit,
): Long {
    var totalExpandedBytes = 0L
    entries.forEach { entry ->
        checkCancelled()
        totalExpandedBytes += measureFrameBytes(zip, entry, checkCancelled)
        if (totalExpandedBytes > UGOIRA_MAX_TOTAL_EXPANDED_BYTES) {
            throw IOException("Pixiv ugoira archive exceeds expanded-byte limit")
        }
    }
    return totalExpandedBytes
}

private fun measureFrameBytes(zip: ZipFile, entry: ZipEntry, checkCancelled: () -> Unit): Long {
    if (entry.size > UGOIRA_MAX_FRAME_EXPANDED_BYTES) {
        throw IOException("Pixiv ugoira frame exceeds expanded-byte limit")
    }
    var frameBytes = 0L
    val checksum = CRC32()
    zip.getInputStream(entry).use { input ->
        val buffer = ByteArray(UGOIRA_ARCHIVE_BUFFER_BYTES)
        while (true) {
            checkCancelled()
            val read = input.read(buffer)
            if (read < 0) break
            frameBytes += read
            checksum.update(buffer, 0, read)
            if (frameBytes > UGOIRA_MAX_FRAME_EXPANDED_BYTES) {
                throw IOException("Pixiv ugoira frame exceeds expanded-byte limit")
            }
        }
    }
    checkUgoiraFrameIntegrity(entry, frameBytes, checksum.value)
    return frameBytes
}

internal fun checkUgoiraFrameIntegrity(entry: ZipEntry, size: Long, crc: Long) {
    if (size != entry.size || crc != entry.crc) throw UgoiraArchiveDamaged()
}

internal fun isSafeUgoiraEntryName(name: String): Boolean {
    return name.isNotBlank() &&
        name.length <= UGOIRA_MAX_ENTRY_NAME_LENGTH &&
        '/' !in name &&
        '\\' !in name &&
        name != "." &&
        name != ".."
}

internal const val UGOIRA_MAX_COMPRESSED_BYTES = 96L * 1024L * 1024L
internal const val UGOIRA_MAX_TOTAL_EXPANDED_BYTES = 256L * 1024L * 1024L
internal const val UGOIRA_MAX_FRAME_EXPANDED_BYTES = 16L * 1024L * 1024L
private const val UGOIRA_MAX_ENTRY_NAME_LENGTH = 160
private const val UGOIRA_ARCHIVE_BUFFER_BYTES = 32 * 1024
