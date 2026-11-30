package com.theoriacodex.app.media

import coil.ImageLoader
import coil.decode.DecodeResult
import coil.decode.DecodeUtils
import coil.decode.Decoder
import coil.decode.ImageDecoderDecoder
import coil.decode.ImageSource
import coil.decode.isGif
import coil.annotation.ExperimentalCoilApi
import coil.fetch.SourceResult
import coil.request.Options
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

class FileBackedGifDecoder internal constructor(
    private val source: ImageSource,
    private val options: Options,
    private val patchableDirectory: File?,
    private val preparedFiles: PreparedGifFiles = sharedPreparedGifFiles,
) : Decoder {
    @OptIn(ExperimentalCoilApi::class)
    override suspend fun decode(): DecodeResult {
        val playsFromFile = source.metadata is PreparedGifMetadata || runInterruptible(Dispatchers.IO) {
            source.fileOrNull()?.toFile()?.let { file -> preparedFiles.prepare(file, patchableDirectory) } == true
        }
        return ImageDecoderDecoder(source, options, enforceMinimumFrameDelay = !playsFromFile).decode()
    }

    class Factory : Decoder.Factory {
        override fun create(result: SourceResult, options: Options, imageLoader: ImageLoader): Decoder? {
            if (!DecodeUtils.isGif(result.source.source())) return null
            return FileBackedGifDecoder(result.source, options, imageLoader.diskCache?.directory?.toFile())
        }
    }
}

@OptIn(ExperimentalCoilApi::class)
internal object PreparedGifMetadata : ImageSource.Metadata()

internal class PreparedGifFiles(
    private val capacity: Int = PREPARED_GIF_MEMORY_ENTRIES,
    private val patch: (File, Boolean) -> GifDelayPatch = ::patchTinyGifFrameDelays,
) {
    private val stamps = LinkedHashMap<String, GifFileStamp>(capacity, LOAD_FACTOR, true)
    private val fileLocks = Array(PREPARE_LOCK_STRIPES) { Any() }

    fun prepare(file: File, patchableDirectory: File?): Boolean {
        if (stamped(file)) return true
        return synchronized(fileLocks[Math.floorMod(file.path.hashCode(), PREPARE_LOCK_STRIPES)]) {
            stamped(file) || patchAndStamp(file, patchableDirectory)
        }
    }

    private fun stamped(file: File): Boolean = synchronized(stamps) { stamps[file.path] == GifFileStamp(file) }

    private fun patchAndStamp(file: File, patchableDirectory: File?): Boolean {
        val writable = patchableDirectory != null && file.isInside(patchableDirectory)
        val result = try {
            patch(file, writable)
        } catch (_: IOException) {
            return false
        }
        if (result != GifDelayPatch.CLEAN && result != GifDelayPatch.PATCHED) return false
        synchronized(stamps) {
            stamps[file.path] = GifFileStamp(file)
            while (stamps.size > capacity) stamps.remove(stamps.keys.first())
        }
        return true
    }
}

private data class GifFileStamp(val bytes: Long, val modifiedMs: Long) {
    constructor(file: File) : this(file.length(), file.lastModified())
}

private fun File.isInside(directory: File): Boolean =
    canonicalFile.toPath().startsWith(directory.canonicalFile.toPath())

internal val sharedPreparedGifFiles = PreparedGifFiles()
private const val PREPARED_GIF_MEMORY_ENTRIES = 512
private const val LOAD_FACTOR = 0.75f
private const val PREPARE_LOCK_STRIPES = 64
