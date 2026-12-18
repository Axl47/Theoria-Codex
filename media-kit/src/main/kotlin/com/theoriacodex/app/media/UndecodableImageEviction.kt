package com.theoriacodex.app.media

import android.graphics.ImageDecoder
import android.net.Uri
import coil.EventListener
import coil.disk.DiskCache
import coil.fetch.FetchResult
import coil.fetch.Fetcher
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

class UndecodableImageException(message: String, cause: Throwable? = null) : IOException(message, cause)

class UndecodableImageEviction private constructor(private val diskCache: DiskCache) : EventListener {
    private var fetched: UndecodableFetch? = null
    private var read: Read? = null

    override fun fetchEnd(request: ImageRequest, fetcher: Fetcher, options: Options, result: FetchResult?) {
        if (result == null) return
        fetched = fetcher as? UndecodableFetch
        read = Read(diskKey(request)?.let { key -> diskCache.openSnapshot(key)?.use(::writeOf) })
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
        val read = read
        if (read == null) {
            diskCache.remove(key)
            return
        }
        val failed = read.entry ?: return
        diskCache.openSnapshot(key)?.use { current -> if (writeOf(current) == failed) diskCache.remove(key) }
    }

    private fun diskKey(request: ImageRequest): String? =
        request.diskCacheKey ?: request.data.let { data -> data as? String ?: (data as? Uri)?.toString() }

    private fun writeOf(snapshot: DiskCache.Snapshot): EntryWrite? = try {
        val metadata = Files.readAttributes(snapshot.metadata.toNioPath(), BasicFileAttributes::class.java)
        EntryWrite(metadata.fileKey(), metadata.lastModifiedTime(), metadata.size())
    } catch (ignored: IOException) {
        null
    }

    private class Read(val entry: EntryWrite?)

    private data class EntryWrite(val file: Any?, val modified: FileTime, val bytes: Long)

    companion object {
        fun factory(diskCache: DiskCache, wrap: (EventListener) -> EventListener = { it }) =
            EventListener.Factory { wrap(UndecodableImageEviction(diskCache)) }
    }
}
