package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.isVideoMediaRef
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.isExtensionSource

data class MediaLookupSources(val expiringLinks: Set<SourceKey>, val omittedPages: Set<SourceKey>) {
    companion object {
        val None = MediaLookupSources(expiringLinks = emptySet(), omittedPages = emptySet())
    }
}

fun SourceKey.hasRefreshableRemoteMedia(sources: MediaLookupSources): Boolean = isExtensionSource() || this in sources.expiringLinks

fun requiresLazyMediaResolution(post: Post, sources: MediaLookupSources): Boolean {
    val mediaRefs = post.media + listOfNotNull(post.full)
    if (listsStandInVideo(post)) return true
    if (mediaRefs.any { ref -> ref.streams.isNotEmpty() }) return false
    if (post.id.source.hasRefreshableRemoteMedia(sources) && mediaRefs.any { ref -> ref.isRemoteVideo() }) return true
    if (post.id.source in sources.omittedPages && post.namesFewerPagesThanItHas()) return true
    return mediaRefs.all { ref -> ref.url.isNullOrBlank() && ref.localPath.isNullOrBlank() }
}

fun listsStandInVideo(post: Post): Boolean = post.media.any(ImageRef::isStandInVideo)

fun ImageRef.isStandInVideo(): Boolean = isStandIn && isRemoteVideo()

private fun ImageRef.isRemoteVideo(): Boolean = isVideoMediaRef(this) && localPath.isNullOrBlank() && !url.isNullOrBlank()

private fun Post.namesFewerPagesThanItHas(): Boolean =
    (mediaCount ?: 0) > media.size.coerceAtLeast(if (full != null) 1 else 0)
