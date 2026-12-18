package com.theoriacodex.app.media

import android.graphics.ImageDecoder
import android.net.Uri
import coil.EventListener
import coil.disk.DiskCache
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.network.HttpException
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.Options
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

fun interface UndecodableFetch {
    fun discardUndecodable()
}

class UndecodableImageException(message: String) : IOException(message)

class UndecodableImageEviction private constructor(private val diskCache: DiskCache) : EventListener {
    private var fetched: UndecodableFetch? = null
    private var read: EntryWrite? = null

    override fun fetchEnd(request: ImageRequest, fetcher: Fetcher, options: Options, result: FetchResult?) {
        if (result == null) return
        fetched = fetcher as? UndecodableFetch
        val fromFile = (result as? SourceResult)?.source?.fileOrNull() != null
        read = if (fromFile) diskKey(request)?.let(::currentWrite) else null
    }

    override fun onError(request: ImageRequest, result: ErrorResult) {
        val failure = result.throwable
        val malformed = failure is UndecodableImageException || failure is ImageDecoder.DecodeException &&
            (failure.error == ImageDecoder.DecodeException.SOURCE_MALFORMED_DATA || failure.error == ImageDecoder.DecodeException.SOURCE_INCOMPLETE)
        if (!malformed && (failure is IOException || failure is HttpException)) return
        try {
            diskKey(request)?.let(::removeFailed)
        } catch (ignored: IOException) {
        }
        if (malformed) fetched?.discardUndecodable()
    }

    private fun removeFailed(key: String) {
        val failed = read ?: return
        diskCache.openSnapshot(key)?.use { current -> if (writeOf(current) == failed) diskCache.remove(key) }
    }

    private fun currentWrite(key: String): EntryWrite? = try {
        diskCache.openSnapshot(key)?.use(::writeOf)
    } catch (ignored: IOException) {
        null
    }

    private fun diskKey(request: ImageRequest): String? =
        request.diskCacheKey ?: request.data.let { data -> data as? String ?: (data as? Uri)?.toString() }

    private fun writeOf(snapshot: DiskCache.Snapshot): EntryWrite {
        val metadata = Files.readAttributes(snapshot.metadata.toNioPath(), BasicFileAttributes::class.java)
        return EntryWrite(metadata.fileKey(), metadata.lastModifiedTime(), metadata.size())
    }

    private data class EntryWrite(val fileKey: Any?, val modified: FileTime, val bytes: Long)

    companion object {
        fun factory(diskCache: DiskCache, wrap: (EventListener) -> EventListener = { it }) =
            EventListener.Factory { wrap(UndecodableImageEviction(diskCache)) }
    }
}
