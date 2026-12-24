package com.theoriacodex.app.media

import android.content.Context
import coil.annotation.ExperimentalCoilApi
import coil.ImageLoader
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Precision
import com.theoriacodex.app.media.spool.PROGRESSIVE_GIF_PARAMETER
import com.theoriacodex.app.media.spool.ProgressiveGif
import com.theoriacodex.app.source.requestHeaders
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.http.RateLimitInterceptor.UnrecordedRateLimits
import java.io.File

object MediaRequestFactory {
    fun imageRequest(
        context: Context,
        url: String,
        sourceKey: SourceKey,
        crossfade: Boolean,
        allowHardware: Boolean = false,
        staticAnimatedWebPFrame: Boolean = false,
        controllableAnimatedWebP: Boolean = false,
        targetWidthPx: Int? = null,
        targetHeightPx: Int? = null,
        progressiveGif: ProgressiveGif? = null,
        isCardRetry: Boolean = false,
    ): ImageRequest {
        val builder = ImageRequest.Builder(context)
            .data(normalizeMediaUrl(sourceKey, url) ?: url)
            .crossfade(crossfade)
            .allowHardware(allowHardware)
            .animatedWebPDecodeMode(
                when {
                    staticAnimatedWebPFrame -> AnimatedWebPDecodeMode.STATIC_FIRST_FRAME
                    controllableAnimatedWebP -> AnimatedWebPDecodeMode.CONTROLLABLE
                    else -> null
                },
            )
        if (targetWidthPx != null && targetHeightPx != null) {
            builder
                .size(targetWidthPx.coerceAtLeast(1), targetHeightPx.coerceAtLeast(1))
                .precision(Precision.INEXACT)
        }
        sourceKey.requestHeaders().forEach { (name, value) ->
            builder.addHeader(name, value)
        }
        progressiveGif?.let { kind -> builder.setParameter(PROGRESSIVE_GIF_PARAMETER, kind, memoryCacheKey = null) }
        if (isCardRetry) builder.tag(UnrecordedRateLimits::class.java, UnrecordedRateLimits)
        return builder.build()
    }
}

fun copyCachedMediaBytes(
    context: Context,
    sourceKey: SourceKey,
    url: String,
    destination: File,
    maxBytes: Long = Long.MAX_VALUE,
): Boolean = copyCachedImageEntry(context.imageLoader, normalizeMediaUrl(sourceKey, url) ?: url, destination, maxBytes)

@OptIn(ExperimentalCoilApi::class)
internal fun copyCachedImageEntry(imageLoader: ImageLoader, key: String, destination: File, maxBytes: Long): Boolean =
    imageLoader.diskCache?.openSnapshot(key)?.use { snapshot ->
        val cached = snapshot.data.toFile()
        if (cached.length() !in 1..maxBytes) return@use false
        cached.copyTo(destination, overwrite = true)
        true
    } ?: false

fun ImageRequest.Builder.staticAnimatedWebPFrame(enabled: Boolean): ImageRequest.Builder {
    return animatedWebPDecodeMode(
        if (enabled) AnimatedWebPDecodeMode.STATIC_FIRST_FRAME else null,
    )
}

fun ImageRequest.Builder.animatedWebPDecodeMode(
    mode: AnimatedWebPDecodeMode?,
): ImageRequest.Builder {
    return if (mode != null) {
        setParameter(
            key = ANIMATED_WEBP_DECODE_MODE_PARAMETER,
            value = mode,
            memoryCacheKey = mode.memoryCacheKey,
        )
    } else {
        removeParameter(ANIMATED_WEBP_DECODE_MODE_PARAMETER)
    }
}
