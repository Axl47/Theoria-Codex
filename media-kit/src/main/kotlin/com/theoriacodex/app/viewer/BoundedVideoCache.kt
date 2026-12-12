@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job

internal const val VIDEO_CACHE_CHUNK_BYTES = 2L * 1024L * 1024L
internal const val FEED_INITIAL_CACHE_CHUNK_BYTES = 1L * 1024L * 1024L
internal const val FEED_MAX_CACHE_CHUNK_BYTES = 4L * 1024L * 1024L

private const val LENGTH_UNSET = C.LENGTH_UNSET.toLong()

internal const val RANGES_IGNORED_METADATA = "theoria-ranges-ignored"

internal class BoundedLockCache(
    private val delegate: Cache,
    private val chunkBytes: Long = VIDEO_CACHE_CHUNK_BYTES,
    private val initialChunkBytes: Long = chunkBytes,
) : Cache by delegate {
    override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan =
        delegate.startReadWrite(key, position, boundedLength(key, position, length))

    override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? =
        delegate.startReadWriteNonBlocking(key, position, boundedLength(key, position, length))

    private fun boundedLength(key: String, position: Long, length: Long): Long {
        val metadata = delegate.getContentMetadata(key)
        if (metadata.get(RANGES_IGNORED_METADATA, 0L) != 0L) return length
        val limit = position.coerceIn(initialChunkBytes, chunkBytes)
        val contentLength = ContentMetadata.getContentLength(metadata)
        if (contentLength == LENGTH_UNSET && length == LENGTH_UNSET) return limit
        val toEnd = if (contentLength == LENGTH_UNSET) Long.MAX_VALUE else contentLength - position
        val remaining = minOf(toEnd, if (length == LENGTH_UNSET) Long.MAX_VALUE else length)
        return if (remaining > limit) limit else length
    }
}

internal class YieldingCache(private val delegate: Cache) : Cache by delegate {
    override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan =
        delegate.startReadWriteNonBlocking(key, position, length) ?: throw RangeHeldByAnotherWriter()
}

internal class RangeHeldByAnotherWriter : IOException("Another writer holds this cache range")

internal class HandOverCache(private val delegate: Cache, private val handOver: (String) -> Job?) : Cache by delegate {
    @Volatile private var waitedFor: Job? = null

    override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? =
        delegate.startReadWriteNonBlocking(key, position, length) ?: handOver(key)?.let { speculative ->
            if (speculative !== waitedFor) {
                waitedFor = speculative
                speculative.awaitWithin(HAND_OVER_WAIT_MS)
            }
            delegate.startReadWriteNonBlocking(key, position, length)
        }
}

private fun Job.awaitWithin(timeoutMs: Long) {
    if (isCompleted) return
    val done = CountDownLatch(1)
    val handle = invokeOnCompletion { done.countDown() }
    try {
        done.await(timeoutMs, TimeUnit.MILLISECONDS)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        throw InterruptedIOException()
    } finally {
        handle.dispose()
    }
}

internal const val HAND_OVER_WAIT_MS = 1_000L

internal class DeclaredLengthCache(private val cache: Cache) : Cache by cache {
    override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) {
        val inferred = mutations.editedValues[ContentMetadata.KEY_CONTENT_LENGTH]
        if (inferred == null || inferred == ContentMetadata.getContentLength(cache.getContentMetadata(key))) {
            cache.applyContentMetadataMutations(key, mutations)
        }
    }
}

internal class RangeRecordingDataSource(
    private val upstream: VideoChunkSource,
    private val cache: Cache,
) : DataSource by upstream {
    private lateinit var spec: DataSpec
    private var read = 0L

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        read = 0L
        openNext()
        val total = upstream.range.total
        if (total == UNKNOWN_SIZE) return spec.length
        val available = (total - spec.position).coerceAtLeast(0L)
        return if (spec.length == UNKNOWN_SIZE) available else minOf(spec.length, available)
    }

    private fun openNext() {
        val next = spec.subrange(read)
        val key = checkNotNull(spec.key)
        val ignored = cache.getContentMetadata(key).get(RANGES_IGNORED_METADATA, 0L) != 0L
        upstream.open(if (ignored) next.buildUpon().setCustomData(OmitVideoRange).build() else next)
        val requested = next.position != 0L || next.length != UNKNOWN_SIZE
        record(upstream.range.total, !ignored && requested && upstream.responseStatus == 200)
    }

    private fun record(total: Long, ignored: Boolean) = synchronized(cache) {
        val key = checkNotNull(spec.key)
        val mutations = ContentMetadataMutations()
        if (ignored) mutations.set(RANGES_IGNORED_METADATA, 1L)
        if (total != UNKNOWN_SIZE && total > ContentMetadata.getContentLength(cache.getContentMetadata(key))) {
            ContentMetadataMutations.setContentLength(mutations, total)
        }
        if (mutations.editedValues.isNotEmpty()) cache.applyContentMetadataMutations(key, mutations)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (true) {
            val count = upstream.read(buffer, offset, length)
            if (count != C.RESULT_END_OF_INPUT) {
                read += count
                return count
            }
            val answer = upstream.range
            if (read == spec.length) return C.RESULT_END_OF_INPUT
            if (!answer.partial) {
                if (answer.total == UNKNOWN_SIZE && upstream.responseStatus == 200 &&
                    upstream.responseHeaders.headerValue("Transfer-Encoding").equals("chunked", true)
                ) record(spec.position + read, ignored = false)
                return C.RESULT_END_OF_INPUT
            }
            if (answer.total != UNKNOWN_SIZE && spec.position + read >= answer.total) return C.RESULT_END_OF_INPUT
            upstream.close()
            openNext()
        }
    }

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
}

internal fun Map<String, List<String>>.headerValue(name: String): String? =
    entries.firstOrNull { (header, _) -> header.equals(name, ignoreCase = true) }?.value?.firstOrNull()
