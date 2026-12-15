package com.theoriacodex.app.media

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.VideoQuality
import com.theoriacodex.domain.model.VideoVariant
import com.theoriacodex.domain.model.chooseVideoQuality

fun ImageRef.withVideoQuality(quality: VideoQuality, metered: Boolean, height: Int? = null): ImageRef {
    if (!localPath.isNullOrBlank() || videoVariants.isEmpty()) return this
    val variants = videoVariants.filter { it.url.isNotBlank() }.distinctBy(VideoVariant::url)
    val selected = if (height != null) {
        variants.firstOrNull { it.height == height }
    } else {
        chooseVideoQuality(variants, quality, metered, VideoVariant::height, compareBy<VideoVariant> { it.original }.thenBy { it.height ?: 0 })
    }
    return selected?.let { copy(url = it.url, mime = it.mime ?: mime) } ?: this
}

fun ImageRef.feedPreviewMedia(metered: Boolean): ImageRef =
    if (metered) withVideoQuality(VideoQuality.DATA_SAVER, metered = true) else this

fun ImageRef.playbackLocation(): String? =
    localPath?.takeIf(String::isNotBlank) ?: url?.takeIf(String::isNotBlank)

fun ImageRef.feedPreviewLocation(metered: Boolean): String? =
    feedPreviewMedia(metered).playbackLocation()

fun blockedAnimationExport(
    settings: com.theoriacodex.data.repository.CacheSettings, metered: Boolean, roaming: Boolean,
): Boolean = metered && !settings.downloadsOverMetered || roaming && !settings.downloadsOverRoaming
