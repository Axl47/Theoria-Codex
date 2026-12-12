@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import okhttp3.Headers.Companion.toHeaders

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

private const val VIDEO_VALIDATOR = "theoria-video-validator"
private const val WHOLE_FILE_ONLY = 2L

internal class DeclaredLengthCache(private val cache: Cache) : Cache by cache {
    override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) {
        val inferred = mutations.editedValues[ContentMetadata.KEY_CONTENT_LENGTH]
        if (inferred == null || inferred == ContentMetadata.getContentLength(cache.getContentMetadata(key))) {
            cache.applyContentMetadataMutations(key, mutations)
        }
    }
}

internal fun Cache.invalidateVideo(key: String) {
    removeResource(key)
    applyContentMetadataMutations(
        key,
        ContentMetadataMutations()
            .remove(ContentMetadata.KEY_CONTENT_LENGTH)
            .remove(ContentMetadata.KEY_REDIRECTED_URI)
            .remove(VIDEO_VALIDATOR)
            .set(RANGES_IGNORED_METADATA, WHOLE_FILE_ONLY),
    )
}

internal class VersionedVideoSource(
    private val source: DataSource,
    private val cache: Cache,
    private val plain: DataSource.Factory,
) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var active = source
    private lateinit var key: String

    override fun addTransferListener(transferListener: TransferListener) {
        source.addTransferListener(transferListener)
        listeners += transferListener
    }

    override fun open(dataSpec: DataSpec): Long {
        key = dataSpec.key ?: dataSpec.uri.toString()
        active = source
        return try {
            openCached(dataSpec)
        } catch (_: InvalidVideoRange) {
            source.close()
            active = plain.createDataSource()
            listeners.forEach(active::addTransferListener)
            active.open(dataSpec)
        } catch (changed: VideoChangedException) {
            restart(changed)
        }
    }

    private fun openCached(spec: DataSpec): Long {
        if (spec.position == 0L || cache.isCached(key, spec.position, 1L)) return source.open(spec)
        val ignored = cache.getContentMetadata(key).get(RANGES_IGNORED_METADATA, 0L) != 0L
        if (!ignored) {
            try {
                val opened = source.open(spec)
                if (cache.getContentMetadata(key).get(RANGES_IGNORED_METADATA, 0L) == 0L) return opened
            } catch (_: InvalidVideoRange) {
                cache.invalidateVideo(key)
            }
            source.close()
        }
        val whole = spec.buildUpon().setPosition(0).setLength(UNKNOWN_SIZE).setCustomData(WholeVideo).build()
        readThrough(source, whole)
        return source.open(spec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = try {
        active.read(buffer, offset, length)
    } catch (changed: VideoChangedException) {
        restart(changed)
    } catch (_: InvalidVideoRange) {
        restart(VideoChangedException())
    }

    private fun restart(changed: VideoChangedException): Nothing {
        source.close()
        cache.invalidateVideo(key)
        throw changed
    }

    override fun getUri() = active.uri
    override fun getResponseHeaders(): Map<String, List<String>> = active.responseHeaders
    override fun close() = active.close()
}

internal class RangeRecordingDataSource(
    private val upstream: DataSource,
    private val cache: Cache,
) : DataSource by upstream {
    private lateinit var spec: DataSpec
    private var read = 0L
    private var total = UNKNOWN_SIZE
    private var partial = false
    private var validator: String? = null
    private var rangePolicy = 0L

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        read = 0L
        val metadata = dataSpec.key?.let(cache::getContentMetadata)
        total = metadata?.let(ContentMetadata::getContentLength) ?: UNKNOWN_SIZE
        rangePolicy = metadata?.get(RANGES_IGNORED_METADATA, 0L) ?: 0L
        validator = metadata?.get(VIDEO_VALIDATOR, "")?.takeIf(String::isNotEmpty)
        openNext()
        return when {
            total == UNKNOWN_SIZE -> dataSpec.length
            dataSpec.length == UNKNOWN_SIZE -> total - dataSpec.position
            else -> minOf(dataSpec.length, total - dataSpec.position)
        }
    }

    private fun openNext() {
        val next = spec.subrange(read)
        val request = when {
            rangePolicy != 0L -> next.buildUpon().setCustomData(WholeVideo).build()
            validator != null -> next.withAdditionalHeaders(mapOf("If-Range" to checkNotNull(validator)))
            else -> next
        }
        val opened = upstream.open(request)
        val answer = (upstream as? VideoChunkSource)?.range ?: nonHttpRange(next, opened)
        partial = answer.partial
        val changedValidator = rangePolicy != WHOLE_FILE_ONLY && answer.length != 0L && validator != null && validator != answer.validator
        val changedLength = total != UNKNOWN_SIZE && answer.total != UNKNOWN_SIZE && total != answer.total
        val prematureEnd = answer.length == 0L && total != UNKNOWN_SIZE && next.position != total
        if (changedValidator || changedLength || prematureEnd) throw VideoChangedException()
        val mutations = ContentMetadataMutations()
        if (answer.total != UNKNOWN_SIZE && total == UNKNOWN_SIZE) {
            total = answer.total
            ContentMetadataMutations.setContentLength(mutations, total)
        }
        if (rangePolicy != WHOLE_FILE_ONLY && answer.validator != null && validator == null) {
            validator = answer.validator
            mutations.set(VIDEO_VALIDATOR, answer.validator)
        }
        if (rangePolicy == 0L && !partial && answer.length != 0L) mutations.set(RANGES_IGNORED_METADATA, 1L)
        if (mutations.editedValues.isNotEmpty()) spec.key?.let { cache.applyContentMetadataMutations(it, mutations) }
    }

    private fun nonHttpRange(next: DataSpec, opened: Long): VideoRange {
        val header = upstream.responseHeaders.headerValue("Content-Range")
        if (header == null) {
            val size = if (next.length == UNKNOWN_SIZE && opened >= 0) next.position + opened else UNKNOWN_SIZE
            return VideoRange(opened, size, null, false)
        }
        return videoRange(next, 206, mapOf("Content-Range" to header).toHeaders())
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (true) {
            val count = upstream.read(buffer, offset, length)
            if (count != C.RESULT_END_OF_INPUT) {
                read += count
                return count
            }
            if (!partial) {
                if (read != spec.length && total == UNKNOWN_SIZE && (upstream as? VideoChunkSource)?.responseStatus == 200 &&
                    upstream.responseHeaders.headerValue("Transfer-Encoding").equals("chunked", true)
                ) {
                    val mutations = ContentMetadataMutations.setContentLength(ContentMetadataMutations(), spec.position + read)
                    spec.key?.let { cache.applyContentMetadataMutations(it, mutations) }
                }
                return C.RESULT_END_OF_INPUT
            }
            if (read == spec.length || spec.position + read == total) return C.RESULT_END_OF_INPUT
            upstream.close()
            openNext()
        }
    }

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    class Factory(private val upstream: DataSource.Factory, private val cache: Cache) : DataSource.Factory {
        override fun createDataSource(): DataSource = RangeRecordingDataSource(upstream.createDataSource(), cache)
    }
}

internal fun Map<String, List<String>>.headerValue(name: String): String? =
    entries.firstOrNull { (header, _) -> header.equals(name, ignoreCase = true) }?.value?.firstOrNull()
