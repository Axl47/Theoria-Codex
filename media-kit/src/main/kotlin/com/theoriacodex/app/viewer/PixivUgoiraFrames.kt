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
    val decoding = UgoiraFrameDecoding()
    var decodedBytes = 0L
    specs.forEach { spec ->
        currentCoroutineContext().ensureActive()
        val bitmap = decoding.decode(source.frame(spec), Bitmap.Config.HARDWARE, Bitmap.Config.ARGB_8888) { width, height ->
            ugoiraFrameSampleSize(width, height, specs.size, sizeBucket)
        }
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

internal class UgoiraFrameDecoding {
    private var expandedBytes = 0L

    fun decode(bytes: ByteArray, vararg configs: Bitmap.Config, sampleSize: (width: Int, height: Int) -> Int = { _, _ -> 1 }): Bitmap =
        decodeOrNull(bytes, *configs, sampleSize = sampleSize) ?: throw IOException("Pixiv ugoira frame could not be decoded")

    fun decodeOrNull(bytes: ByteArray, vararg configs: Bitmap.Config, sampleSize: (width: Int, height: Int) -> Int): Bitmap? {
        expandedBytes += bytes.size
        if (expandedBytes > UGOIRA_MAX_TOTAL_EXPANDED_BYTES) throw IOException("Pixiv ugoira archive exceeds expanded-byte limit")
        val bounds = ugoiraFrameBounds(bytes)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        checkUgoiraFrameDimensions(bounds.outWidth, bounds.outHeight)
        val sample = sampleSize(bounds.outWidth, bounds.outHeight)
        return configs.firstNotNullOfOrNull { config -> decodeUgoiraFrame(bytes, sample, config) }
    }
}

internal fun ZipFile.frameEntry(spec: UgoiraFrameSpec): ZipEntry =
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
    val decoding = UgoiraFrameDecoding()
    return openCheckedUgoiraZip(archive, specs).use { zip ->
        val decoded = picked.distinct().associateWith { index ->
            val entry = zip.getEntry(specs[index].fileName) ?: return@associateWith null
            decoding.decodeOrNull(readUgoiraFrame(zip, entry, verify) { context.ensureActive() }, Bitmap.Config.ARGB_8888) { width, height ->
                var sample = 1
                while (maxOf(width, height) / (sample * 2) >= sizePx) sample *= 2
                sample
            }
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
