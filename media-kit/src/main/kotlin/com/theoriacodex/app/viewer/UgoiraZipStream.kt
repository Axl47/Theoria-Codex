package com.theoriacodex.app.viewer

import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

internal fun interface UgoiraArchiveBytes {
    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int
}

internal data class UgoiraZipEntry(
    val name: String,
    val method: Int,
    val crc: Long,
    val compressedSize: Long,
    val size: Long,
    val dataStart: Long,
) {
    val dataEnd: Long get() = dataStart + compressedSize
}

internal class UgoiraZipIndex(specs: List<UgoiraFrameSpec>) {
    private val expected = specs.mapTo(HashSet(), UgoiraFrameSpec::fileName)
    private val entries = HashMap<String, UgoiraZipEntry>()
    private val header = ByteArray(LOCAL_HEADER_BYTES)
    private var next = 0L
    private var declaredBytes = 0L

    var sequential = true
        private set

    init {
        checkUgoiraFrameSpecs(specs)
    }

    fun entry(name: String): UgoiraZipEntry? = entries[name]

    fun advance(prefix: Long, bytes: UgoiraArchiveBytes) {
        while (sequential && entries.size < expected.size && next + SIGNATURE_BYTES <= prefix) {
            readFully(bytes, next, header, SIGNATURE_BYTES)
            if (header.u32(0) != LOCAL_HEADER_SIGNATURE) {
                sequential = false
                return
            }
            if (next + LOCAL_HEADER_BYTES > prefix) return
            readFully(bytes, next, header, LOCAL_HEADER_BYTES)
            val entry = readHeader(prefix, bytes) ?: return
            if (!entry.name.endsWith('/')) admit(entry)
            next = entry.dataEnd
        }
    }

    private fun readHeader(prefix: Long, bytes: UgoiraArchiveBytes): UgoiraZipEntry? {
        val flags = header.u16(FLAGS_OFFSET)
        val method = header.u16(METHOD_OFFSET)
        val compressedSize = header.u32(COMPRESSED_SIZE_OFFSET)
        val size = header.u32(SIZE_OFFSET)
        val nameLength = header.u16(NAME_LENGTH_OFFSET)
        val dataStart = next + LOCAL_HEADER_BYTES + nameLength + header.u16(EXTRA_LENGTH_OFFSET)
        val readable = flags and (ENCRYPTED_FLAG or DATA_DESCRIPTOR_FLAG) == 0 &&
            (method == STORED || method == DEFLATED) &&
            compressedSize != ZIP64_SIZE && size != ZIP64_SIZE &&
            (method != STORED || compressedSize == size)
        if (!readable) {
            sequential = false
            return null
        }
        if (dataStart > prefix) return null
        val name = ByteArray(nameLength).also { readFully(bytes, next + LOCAL_HEADER_BYTES, it, nameLength) }
        return UgoiraZipEntry(name.decodeToString(), method, header.u32(CRC_OFFSET), compressedSize, size, dataStart)
    }

    private fun admit(entry: UgoiraZipEntry) {
        if (!isSafeUgoiraEntryName(entry.name) || entry.name in entries) {
            throw IOException("Pixiv ugoira archive contains unsafe or duplicate entries")
        }
        if (entry.name !in expected) throw IOException("Pixiv ugoira metadata does not match archive entries")
        if (entry.size > UGOIRA_MAX_FRAME_EXPANDED_BYTES) throw IOException("Pixiv ugoira frame exceeds expanded-byte limit")
        declaredBytes += entry.size
        if (declaredBytes > UGOIRA_MAX_TOTAL_EXPANDED_BYTES) throw IOException("Pixiv ugoira archive exceeds expanded-byte limit")
        entries[entry.name] = entry
    }
}

internal fun UgoiraZipEntry.readFrame(bytes: UgoiraArchiveBytes, checkCancelled: () -> Unit = {}): ByteArray {
    val output = ByteArray(size.toInt())
    if (method == STORED) readFully(bytes, dataStart, output, output.size) else inflate(bytes, output, checkCancelled)
    if (CRC32().apply { update(output) }.value != crc) throw UgoiraFrameDamaged()
    return output
}

private fun UgoiraZipEntry.inflate(bytes: UgoiraArchiveBytes, output: ByteArray, checkCancelled: () -> Unit) {
    val inflater = Inflater(true)
    val input = InflaterInput(this, bytes)
    val overflow = ByteArray(1)
    var produced = 0
    try {
        while (!inflater.finished()) {
            checkCancelled()
            if (inflater.needsInput()) input.feed(inflater)
            val room = output.size - produced
            val count = if (room > 0) inflater.inflate(output, produced, room) else inflater.inflate(overflow)
            if (room == 0 && count > 0 || inflater.needsDictionary()) throw UgoiraFrameDamaged()
            produced += count
        }
    } catch (malformed: DataFormatException) {
        throw UgoiraFrameDamaged(malformed)
    } finally {
        inflater.end()
    }
    if (produced != output.size) throw UgoiraFrameDamaged()
}

private class InflaterInput(private val entry: UgoiraZipEntry, private val bytes: UgoiraArchiveBytes) {
    private val buffer = ByteArray(INFLATE_BUFFER_BYTES)
    private var position = entry.dataStart
    private var paddedEnd = false

    fun feed(inflater: Inflater) {
        when {
            position < entry.dataEnd -> {
                val count = minOf(buffer.size.toLong(), entry.dataEnd - position).toInt()
                readFully(bytes, position, buffer, count)
                inflater.setInput(buffer, 0, count)
                position += count
            }
            !paddedEnd -> {
                paddedEnd = true
                inflater.setInput(ByteArray(1))
            }
            else -> throw UgoiraFrameDamaged()
        }
    }
}

private fun readFully(bytes: UgoiraArchiveBytes, position: Long, buffer: ByteArray, length: Int) {
    var done = 0
    while (done < length) {
        val count = bytes.read(position + done, buffer, done, length - done)
        if (count <= 0) throw IOException("Pixiv ugoira archive ended early")
        done += count
    }
}

private fun ByteArray.u16(offset: Int): Int = (this[offset].toInt() and 0xFF) or ((this[offset + 1].toInt() and 0xFF) shl 8)

private fun ByteArray.u32(offset: Int): Long = u16(offset).toLong() or (u16(offset + 2).toLong() shl 16)

private const val LOCAL_HEADER_SIGNATURE = 0x04034b50L
private const val SIGNATURE_BYTES = 4
private const val LOCAL_HEADER_BYTES = 30
private const val FLAGS_OFFSET = 6
private const val METHOD_OFFSET = 8
private const val CRC_OFFSET = 14
private const val COMPRESSED_SIZE_OFFSET = 18
private const val SIZE_OFFSET = 22
private const val NAME_LENGTH_OFFSET = 26
private const val EXTRA_LENGTH_OFFSET = 28
private const val ENCRYPTED_FLAG = 0x1
private const val DATA_DESCRIPTOR_FLAG = 0x8
private const val STORED = 0
private const val DEFLATED = 8
private const val ZIP64_SIZE = 0xFFFFFFFFL
private const val INFLATE_BUFFER_BYTES = 32 * 1024

internal class UgoiraFrameDamaged(cause: Throwable? = null) : IOException("Pixiv ugoira frame is damaged", cause)
