package com.theoriacodex.app.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal typealias UgoiraFrameDecoder = suspend (
    UgoiraFrameSource, List<UgoiraFrameSpec>, UgoiraSizeBucket, suspend (UgoiraPlayback) -> Unit,
) -> UgoiraPlayback

interface UgoiraFrameSource : Closeable {
    val streamed: Boolean get() = false

    suspend fun frame(spec: UgoiraFrameSpec): ByteArray
}

internal interface CompleteUgoiraFrames : UgoiraFrameSource {
    fun holds(entry: UgoiraZipEntry): Boolean
}

internal class ZipFileUgoiraFrames(private val zip: ZipFile, private val verify: Boolean) : CompleteUgoiraFrames {
    constructor(archive: File, verify: Boolean) : this(ZipFile(archive), verify)

    override suspend fun frame(spec: UgoiraFrameSpec): ByteArray {
        val context = currentCoroutineContext()
        return readUgoiraFrame(zip, zip.frameEntry(spec), verify) { context.ensureActive() }
    }

    override fun holds(entry: UgoiraZipEntry): Boolean = zip.getEntry(entry.name)?.let { listed ->
        listed.method == entry.method && listed.crc == entry.crc && listed.compressedSize == entry.compressedSize && listed.size == entry.size
    } == true

    override fun close() = zip.close()
}

internal suspend fun decodeUgoiraFrames(
    source: UgoiraFrameSource,
    specs: List<UgoiraFrameSpec>,
    sizeBucket: UgoiraSizeBucket,
    publish: suspend (UgoiraPlayback) -> Unit,
    budget: Long = ugoiraPlaybackBudget(sizeBucket),
): UgoiraPlayback {
    val frames = ArrayList<UgoiraFrame>(specs.size)
    val delays = specs.map(UgoiraFrameSpec::delayMs)
    var decodedBytes = 0L
    var expandedBytes = 0L
    specs.forEach { spec ->
        currentCoroutineContext().ensureActive()
        val bytes = source.frame(spec)
        expandedBytes += bytes.size
        if (expandedBytes > UGOIRA_MAX_TOTAL_EXPANDED_BYTES) throw IOException("Pixiv ugoira archive exceeds expanded-byte limit")
        val bounds = ugoiraFrameBounds(bytes)
        val sampleSize = ugoiraFrameSampleSize(bounds.outWidth, bounds.outHeight, specs.size, sizeBucket)
        val bitmap = decodeUgoiraFrame(bytes, sampleSize, Bitmap.Config.HARDWARE)
            ?: decodeUgoiraFrame(bytes, sampleSize, Bitmap.Config.ARGB_8888)
            ?: throw IOException("Pixiv ugoira frame could not be decoded")
        decodedBytes += bitmap.allocationByteCount.toLong()
        if (decodedBytes > budget) {
            bitmap.recycle()
            throw IOException("Pixiv ugoira decoded frames exceed memory limit")
        }
        frames += UgoiraFrame(bitmap, spec.delayMs)
        if (frames.size == UGOIRA_INITIAL_FRAME_BATCH || frames.size % UGOIRA_FRAME_BATCH == 0) {
            currentCoroutineContext().ensureActive()
            publish(UgoiraPlayback(frames.toList(), delays, source.streamed))
        }
    }
    currentCoroutineContext().ensureActive()
    if (frames.isEmpty()) throw IOException("Pixiv ugoira zip could not be decoded")
    return UgoiraPlayback(frames.toList(), delays, source.streamed)
}

internal fun ugoiraExportFrames(zip: ZipFile, specs: List<UgoiraFrameSpec>): Sequence<UgoiraFrame> = sequence {
    specs.forEach { spec ->
        val bytes = readUgoiraFrame(zip, zip.frameEntry(spec), verify = false)
        val bounds = ugoiraFrameBounds(bytes)
        checkUgoiraFrameDimensions(bounds.outWidth, bounds.outHeight)
        val bitmap = decodeUgoiraFrame(bytes, sampleSize = 1, Bitmap.Config.ARGB_8888)
            ?: throw IOException("Pixiv ugoira frame could not be decoded")
        yield(UgoiraFrame(bitmap, spec.delayMs))
        bitmap.recycle()
    }
}

private fun ZipFile.frameEntry(spec: UgoiraFrameSpec): ZipEntry =
    getEntry(spec.fileName) ?: throw IOException("Pixiv ugoira frame is missing")

private fun ugoiraFrameBounds(bytes: ByteArray) = BitmapFactory.Options().apply {
    inJustDecodeBounds = true
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, this)
}

private fun decodeUgoiraFrame(bytes: ByteArray, sampleSize: Int, config: Bitmap.Config): Bitmap? = BitmapFactory.decodeByteArray(
    bytes, 0, bytes.size,
    BitmapFactory.Options().apply { inSampleSize = sampleSize; inPreferredConfig = config },
)

internal fun readUgoiraFrame(zip: ZipFile, entry: ZipEntry, verify: Boolean, checkActive: () -> Unit = {}): ByteArray {
    val bytes = readingUgoiraZip {
        zip.getInputStream(entry).use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(32 * 1024)
            while (true) {
                checkActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size().toLong() + count > UGOIRA_MAX_FRAME_EXPANDED_BYTES) {
                    throw IOException("Pixiv ugoira frame exceeds expanded-byte limit")
                }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    }
    if (verify) checkUgoiraFrameIntegrity(entry, bytes.size.toLong(), CRC32().apply { update(bytes) }.value)
    return bytes
}

internal suspend fun sampleUgoiraFrames(archive: File, specs: List<UgoiraFrameSpec>, count: Int, sizePx: Int, verify: Boolean): List<Bitmap> {
    if (specs.isEmpty() || count <= 0) return emptyList()
    val picked = ugoiraSampleIndices(specs, count)
    val context = currentCoroutineContext()
    return openCheckedUgoiraZip(archive, specs).use { zip ->
        val decoded = picked.distinct().associateWith { index ->
            val entry = zip.getEntry(specs[index].fileName) ?: return@associateWith null
            val bytes = readUgoiraFrame(zip, entry, verify) { context.ensureActive() }
            val bounds = ugoiraFrameBounds(bytes)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= sizePx) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }
        picked.mapNotNull { decoded[it] }
    }
}

internal fun ugoiraSampleIndices(specs: List<UgoiraFrameSpec>, count: Int): List<Int> {
    val ends = specs.map { maxOf(it.delayMs, 1).toLong() }.runningReduce(Long::plus)
    val total = ends.last()
    return List(count) { point -> ends.indexOfFirst { it > (point + 0.5) * total / count } }
}

private const val UGOIRA_INITIAL_FRAME_BATCH = 1
private const val UGOIRA_FRAME_BATCH = 8
