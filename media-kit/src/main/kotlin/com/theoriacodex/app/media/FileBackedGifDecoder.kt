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

internal class PreparedGifFiles(private val capacity: Int = PREPARED_GIF_MEMORY_ENTRIES) {
    private val stamps = LinkedHashMap<String, GifFileStamp>(capacity, LOAD_FACTOR, true)

    fun prepare(file: File, patchableDirectory: File?): Boolean {
        val stamp = GifFileStamp(file)
        if (synchronized(stamps) { stamps[file.path] == stamp }) return true
        val writable = patchableDirectory != null && file.isInside(patchableDirectory)
        val patch = try {
            patchTinyGifFrameDelays(file, writable)
        } catch (_: IOException) {
            return false
        }
        if (patch != GifDelayPatch.CLEAN && patch != GifDelayPatch.PATCHED) return false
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
