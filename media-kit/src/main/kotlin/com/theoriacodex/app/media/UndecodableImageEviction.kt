package com.theoriacodex.app.media

import android.graphics.ImageDecoder
import android.net.Uri
import coil.EventListener
import coil.disk.DiskCache
import coil.network.HttpException
import coil.request.ErrorResult
import coil.request.ImageRequest
import java.io.IOException

class UndecodableImageEviction(
    private val diskCache: DiskCache,
    private val spool: (ImageRequest) -> Unit = {},
) : EventListener {
    override fun onError(request: ImageRequest, result: ErrorResult) {
        if (!undecodable(result.throwable)) return
        val key = request.diskCacheKey ?: request.data.let { data -> data as? String ?: (data as? Uri)?.toString() }
        key?.let(diskCache::remove)
        spool(request)
    }

    private fun undecodable(failure: Throwable): Boolean = when (failure) {
        is ImageDecoder.DecodeException ->
            failure.error == ImageDecoder.DecodeException.SOURCE_MALFORMED_DATA || failure.error == ImageDecoder.DecodeException.SOURCE_INCOMPLETE
        is IOException, is HttpException -> false
        else -> true
    }
}
