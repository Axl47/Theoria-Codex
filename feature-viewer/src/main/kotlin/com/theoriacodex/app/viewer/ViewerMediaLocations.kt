package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.isGifMediaRef
import com.theoriacodex.app.media.viewerMediaDeliveryPlan
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post

internal fun viewerPrefetchImageLocation(post: Post, media: ImageRef): String? {
    return viewerMediaDeliveryPlan(post, media).primary?.location
}

internal fun viewerPrefetchThumbnailLocation(media: ImageRef, pageLocation: String): String? =
    media.thumbnailUrl?.takeIf { thumbnail ->
        thumbnail.startsWith("http", ignoreCase = true) && thumbnail != pageLocation
    }

internal fun viewerSharperRendition(media: ViewerMediaState): String? {
    val renditions = media.ref.progressiveUrls
    val shown = renditions.indexOf(media.displayLocation)
    return if (shown < 0) null else renditions.getOrNull(shown + 1)?.takeIf { it.isNotBlank() && it != media.ref.url }
}

internal fun viewerGifLocations(post: Post, media: ImageRef): List<String> {
    return viewerMediaDeliveryPlan(post, media).candidates
        .filter { candidate -> isGifMediaRef(candidate.ref) }
        .map { candidate -> candidate.location }
}

internal fun viewerPageLocation(post: Post, media: ImageRef, kind: ViewerMediaKind): String? = when (kind) {
    ViewerMediaKind.GIF -> viewerGifLocations(post, media).firstOrNull()
    ViewerMediaKind.VIDEO -> null
    else -> viewerPrefetchImageLocation(post, media)
}
