@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import java.io.IOException

internal const val MP4_TRAILING_MOVIE_MAX_BYTES = 2L * 1024L * 1024L

internal fun mp4TrailingMovieStart(contentLength: Long, boxHeader: (offset: Long) -> ByteArray?): Long? {
    var offset = 0L
    repeat(MP4_TOP_LEVEL_BOX_LIMIT) {
        val header = boxHeader(offset)?.takeIf { it.size >= MP4_COMPACT_HEADER_BYTES } ?: return null
        val compactSize = header.unsigned(0, Int.SIZE_BYTES)
        val large = compactSize == 1L
        val size = when {
            compactSize == 0L -> contentLength - offset
            large -> header.takeIf { it.size >= MP4_LARGE_HEADER_BYTES }?.unsigned(MP4_COMPACT_HEADER_BYTES, Long.SIZE_BYTES) ?: return null
            else -> compactSize
        }
        val type = String(header, Int.SIZE_BYTES, Int.SIZE_BYTES, Charsets.ISO_8859_1)
        val headerBytes = if (large) MP4_LARGE_HEADER_BYTES else MP4_COMPACT_HEADER_BYTES
        if (type == "moov" || size < headerBytes || size > contentLength - offset) return null
        if (type == "mdat") return (offset + size).takeIf { it < contentLength }
        offset += size
    }
    return null
}

internal fun cachedTrailingMovieSpan(cache: Cache, key: String): LongRange? {
    val metadata = cache.getContentMetadata(key)
    val length = ContentMetadata.getContentLength(metadata)
    if (length <= 0L || metadata.get(RANGES_IGNORED_METADATA, 0L) != 0L) return null
    val start = mp4TrailingMovieStart(length) { offset -> readCached(cache, key, offset) } ?: return null
    if (length - start > MP4_TRAILING_MOVIE_MAX_BYTES) return null
    val missing = start + cache.getCachedLength(key, start, length - start).coerceAtLeast(0L)
    if (missing >= length || cache.getCachedBytes(key, missing, length - missing) > 0L) return null
    return missing until length
}

private fun readCached(cache: Cache, key: String, offset: Long): ByteArray? {
    val wanted = cache.getCachedLength(key, offset, MP4_LARGE_HEADER_BYTES.toLong()).coerceAtMost(MP4_LARGE_HEADER_BYTES.toLong())
    if (wanted < MP4_COMPACT_HEADER_BYTES) return null
    val source = CacheDataSource(cache, null)
    return try {
        source.open(DataSpec.Builder().setUri(key).setKey(key).setPosition(offset).setLength(wanted).build())
        val bytes = ByteArray(wanted.toInt())
        var read = 0
        while (read < bytes.size) {
            val count = source.read(bytes, read, bytes.size - read)
            if (count == C.RESULT_END_OF_INPUT) break
            read += count
        }
        bytes.copyOf(read)
    } catch (_: IOException) {
        null
    } finally {
        source.close()
    }
}

private fun ByteArray.unsigned(from: Int, bytes: Int): Long =
    (from until from + bytes).fold(0L) { value, index -> (value shl Byte.SIZE_BITS) or (this[index].toLong() and BYTE_MASK) }

private const val MP4_TOP_LEVEL_BOX_LIMIT = 16
private const val MP4_COMPACT_HEADER_BYTES = 8
private const val MP4_LARGE_HEADER_BYTES = 16
private const val BYTE_MASK = 0xffL
