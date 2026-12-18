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

fun interface UndecodableFetch {
    fun discardUndecodable()
}

class UndecodableImageException(message: String, cause: Throwable? = null) : IOException(message, cause)

class UndecodableImageEviction private constructor(private val diskCache: DiskCache) : EventListener {
    private var fetched: UndecodableFetch? = null

    override fun fetchEnd(request: ImageRequest, fetcher: Fetcher, options: Options, result: FetchResult?) {
        if (result != null) fetched = fetcher as? UndecodableFetch
    }

    override fun onError(request: ImageRequest, result: ErrorResult) {
        val failure = result.throwable
        val malformed = failure is UndecodableImageException || failure is ImageDecoder.DecodeException &&
            (failure.error == ImageDecoder.DecodeException.SOURCE_MALFORMED_DATA || failure.error == ImageDecoder.DecodeException.SOURCE_INCOMPLETE)
        if (!malformed && (failure is IOException || failure is HttpException)) return
        val key = request.diskCacheKey ?: request.data.let { data -> data as? String ?: (data as? Uri)?.toString() }
        try {
            key?.let(diskCache::remove)
        } catch (ignored: IOException) {
        }
        if (malformed) fetched?.discardUndecodable()
    }

    companion object {
        fun factory(diskCache: DiskCache, wrap: (EventListener) -> EventListener = { it }) =
            EventListener.Factory { wrap(UndecodableImageEviction(diskCache)) }
    }
}
