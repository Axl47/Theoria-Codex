package com.theoriacodex.app.viewer

import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import androidx.core.graphics.scale
import com.theoriacodex.app.media.AnimationExportDestination
import com.theoriacodex.app.media.AnimationSourceFailure
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.ZipFile
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal typealias UgoiraExportFrames = (borrow: (UgoiraFrame) -> Unit) -> Unit

internal typealias UgoiraMp4Encoder = (UgoiraExportFrames, FileDescriptor, () -> Unit) -> Unit

internal suspend fun saveUgoiraMp4(
    destination: AnimationExportDestination,
    fileName: String,
    marker: String?,
    archive: File,
    specs: List<UgoiraFrameSpec>,
    encode: UgoiraMp4Encoder,
): Uri {
    val context = currentCoroutineContext()
    val checkActive = { context.ensureActive() }
    return openCheckedUgoiraZip(archive, specs).use { zip ->
        destination.save(fileName, marker, checkActive) { descriptor ->
            encode({ borrow -> forEachUgoiraExportFrame(zip, specs, checkActive, borrow) }, descriptor, checkActive)
        }
    }
}

private fun forEachUgoiraExportFrame(
    zip: ZipFile,
    specs: List<UgoiraFrameSpec>,
    checkActive: () -> Unit,
    borrow: (UgoiraFrame) -> Unit,
) {
    val decoding = UgoiraFrameDecoding()
    specs.forEach { spec ->
        checkActive()
        val bitmap = try {
            decoding.decode(readUgoiraFrame(zip, zip.frameEntry(spec), verify = true, checkActive), Bitmap.Config.ARGB_8888)
        } catch (unreadable: IOException) {
            throw AnimationSourceFailure(unreadable)
        }
        try {
            borrow(UgoiraFrame(bitmap, spec.delayMs))
        } finally {
            bitmap.recycle()
        }
    }
}

internal fun encodeUgoiraMp4(
    frames: UgoiraExportFrames,
    outputFileDescriptor: FileDescriptor,
    checkActive: () -> Unit = {},
) {
    UgoiraMp4Writer(outputFileDescriptor, checkActive).use { writer ->
        frames(writer::write)
        writer.finish()
    }
}

private class UgoiraMp4Writer(
    private val descriptor: FileDescriptor,
    private val checkActive: () -> Unit,
) : AutoCloseable {
    private var output: UgoiraMuxerOutput? = null
    private var codec: MediaCodec? = null
    private var encoding: UgoiraEncoding? = null

    fun write(frame: UgoiraFrame) = (encoding ?: start(frame.bitmap)).write(frame)

    fun finish() = (encoding ?: throw IOException("Pixiv ugoira has no frames")).finish()

    override fun close() {
        AutoCloseable { output?.close() }.use {
            codec?.let { codec -> AutoCloseable(codec::release).use { runCatching { codec.stop() } } }
        }
    }

    private fun start(first: Bitmap): UgoiraEncoding {
        val width = normalizedVideoDimension(first.width)
        val height = normalizedVideoDimension(first.height)
        val bitRate = (width * height * UGOIRA_BITRATE_PER_PIXEL).coerceIn(UGOIRA_MIN_BITRATE, UGOIRA_MAX_BITRATE)
        val mediaFormat = MediaFormat.createVideoFormat(UGOIRA_MP4_MIME_TYPE, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, UGOIRA_EXPORT_FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        val muxerOutput = UgoiraMuxerOutput(MediaMuxer(descriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)).also { output = it }
        val encoder = MediaCodec.createEncoderByType(UGOIRA_MP4_MIME_TYPE).also { codec = it }
        encoder.configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()
        return UgoiraEncoding(encoder, muxerOutput, width, height, checkActive).also { encoding = it }
    }
}

private class UgoiraEncoding(
    private val codec: MediaCodec,
    private val output: UgoiraMuxerOutput,
    private val width: Int,
    private val height: Int,
    private val checkActive: () -> Unit,
) {
    private val bufferInfo = MediaCodec.BufferInfo()
    private val argb = IntArray(width * height)
    private val yuv = UgoiraYuvFrame(width, height)
    private var presentationTimeUs = 0L

    fun write(frame: UgoiraFrame) {
        checkActive()
        val sizedBitmap = if (frame.bitmap.width != width || frame.bitmap.height != height) {
            frame.bitmap.scale(width, height, filter = true)
        } else {
            frame.bitmap
        }
        try {
            sizedBitmap.getPixels(argb, 0, width, 0, 0, width, height)
            yuv.convert(argb)
            repeat(delayToFrameRepeat(frame.delayMs)) {
                val inputIndex = awaitInput()
                val inputImage = codec.getInputImage(inputIndex)
                    ?: throw IOException("Video encoder did not return input image")
                inputImage.use { writeYuvToImage(yuv, it) }
                codec.queueInputBuffer(inputIndex, 0, width * height * 3 / 2, presentationTimeUs, 0)
                presentationTimeUs += UGOIRA_FRAME_DURATION_US
            }
        } finally {
            if (sizedBitmap !== frame.bitmap) {
                sizedBitmap.recycle()
            }
        }
    }

    fun finish() {
        codec.queueInputBuffer(awaitInput(), 0, 0, presentationTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        var reachedEnd = false
        while (!reachedEnd) {
            checkActive()
            reachedEnd = drain(UGOIRA_CODEC_TIMEOUT_US)
        }
    }

    private fun drain(timeoutUs: Long) = drainEncoder(codec, bufferInfo, timeoutUs, output::onFormatChanged, output::onEncodedSample)

    private fun awaitInput() = awaitInputBuffer(codec, checkActive) { drain(timeoutUs = 0) }
}

private fun drainEncoder(
    codec: MediaCodec,
    bufferInfo: MediaCodec.BufferInfo,
    timeoutUs: Long,
    onFormatChanged: (MediaFormat) -> Unit,
    onEncodedSample: (ByteBuffer, MediaCodec.BufferInfo) -> Unit,
): Boolean {
    while (true) {
        val outputIndex = codec.dequeueOutputBuffer(bufferInfo, timeoutUs)
        when {
            outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
            outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                onFormatChanged(codec.outputFormat)
            }
            outputIndex >= 0 -> {
                val encodedData = codec.getOutputBuffer(outputIndex)
                    ?: throw IOException("Video encoder returned null output buffer")
                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    bufferInfo.size = 0
                }
                if (bufferInfo.size > 0) {
                    onEncodedSample(encodedData, bufferInfo)
                }
                val reachedEnd = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                codec.releaseOutputBuffer(outputIndex, false)
                if (reachedEnd) {
                    return true
                }
            }
        }
    }
}

private fun writeYuvToImage(frame: UgoiraYuvFrame, image: Image) {
    if (image.planes.size < 3) {
        throw IOException("Video encoder input image is missing YUV planes")
    }
    frame.planes.zip(image.planes).forEach { (source, plane) ->
        source.copyTo(plane.buffer, plane.rowStride, plane.pixelStride)
    }
}

internal class UgoiraPlane(private val width: Int, height: Int) {
    val bytes = ByteArray(width * height)

    fun copyTo(target: ByteBuffer, rowStride: Int, pixelStride: Int) {
        val interleavedRow = if (pixelStride == 1) null else ByteArray((width - 1) * pixelStride + 1)
        for (start in bytes.indices step width) {
            val rowOffset = start / width * rowStride
            target.position(rowOffset)
            if (interleavedRow == null) {
                target.put(bytes, start, width)
            } else {
                target.get(interleavedRow)
                for (x in 0 until width) interleavedRow[x * pixelStride] = bytes[start + x]
                target.position(rowOffset)
                target.put(interleavedRow)
            }
        }
    }
}

internal class UgoiraYuvFrame(private val width: Int, private val height: Int) {
    private val y = UgoiraPlane(width, height)
    private val u = UgoiraPlane(width / 2, height / 2)
    private val v = UgoiraPlane(width / 2, height / 2)
    val planes = listOf(y, u, v)

    fun convert(argb: IntArray) {
        val luma = y.bytes
        for (index in luma.indices) {
            val color = argb[index]
            val r = (color shr 16) and 0xFF
            val g = (color shr 8) and 0xFF
            val b = color and 0xFF
            luma[index] = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte()
        }
        var chroma = 0
        for (row in 0 until height step 2) {
            for (index in row * width until (row + 1) * width step 2) {
                val color = argb[index]
                val r = (color shr 16) and 0xFF
                val g = (color shr 8) and 0xFF
                val b = color and 0xFF
                u.bytes[chroma] = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).toByte()
                v.bytes[chroma] = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).toByte()
                chroma++
            }
        }
    }
}

private fun awaitInputBuffer(codec: MediaCodec, checkActive: () -> Unit, drainOutput: () -> Unit): Int {
    while (true) {
        checkActive()
        drainOutput()
        val inputIndex = codec.dequeueInputBuffer(UGOIRA_CODEC_TIMEOUT_US)
        if (inputIndex >= 0) {
            return inputIndex
        }
    }
}

private fun normalizedVideoDimension(input: Int): Int {
    val candidate = if (input % 2 == 0) input else input - 1
    return max(candidate, 2)
}

private fun delayToFrameRepeat(delayMs: Int): Int {
    val normalizedDelay = delayMs.coerceAtLeast(UGOIRA_MIN_DELAY_MS)
    return ((normalizedDelay.toFloat() * UGOIRA_EXPORT_FPS.toFloat()) / 1000f)
        .roundToInt()
        .coerceAtLeast(1)
}

internal fun ugoiraMp4FileName(postId: String, title: String?): String {
    val normalizedTitle = title
        ?.sanitizeFileComponent()
        ?.takeIf { it.isNotBlank() }
        ?: "pixiv_$postId"
    return "${normalizedTitle}_$postId.mp4"
}

private fun String.sanitizeFileComponent(): String {
    val cleaned = trim()
        .replace(Regex("[^A-Za-z0-9._-]+"), "_")
        .trim('_')
    return cleaned.ifBlank { "pixiv" }
}

internal class UgoiraMuxerOutput(private val muxer: MediaMuxer) : AutoCloseable {
    private var started = false
    private var trackIndex = -1

    override fun close() {
        AutoCloseable(muxer::release).use { muxer.stop() }
    }

    fun onFormatChanged(outputFormat: MediaFormat) {
        if (!started) {
            trackIndex = muxer.addTrack(outputFormat)
            muxer.start()
            started = true
        }
    }

    fun onEncodedSample(encodedData: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (!started || trackIndex < 0) return
        if (info.size <= 0) return
        encodedData.position(info.offset)
        encodedData.limit(info.offset + info.size)
        muxer.writeSampleData(trackIndex, encodedData, info)
    }
}

private const val UGOIRA_MP4_MIME_TYPE = "video/avc"
private const val UGOIRA_EXPORT_FPS = 30
private const val UGOIRA_FRAME_DURATION_US = 1_000_000L / UGOIRA_EXPORT_FPS
private const val UGOIRA_CODEC_TIMEOUT_US = 10_000L
private const val UGOIRA_MIN_DELAY_MS = 16
private const val UGOIRA_BITRATE_PER_PIXEL = 6
private const val UGOIRA_MIN_BITRATE = 900_000
private const val UGOIRA_MAX_BITRATE = 12_000_000
