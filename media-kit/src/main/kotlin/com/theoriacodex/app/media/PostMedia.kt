package com.theoriacodex.app.media

import com.theoriacodex.app.source.presentation
import com.theoriacodex.app.source.referer
import com.theoriacodex.app.source.requestHeaders
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.gelbooru.normalizeGelbooruMediaUrl
import com.theoriacodex.sources.http.HostOutageTracker
import java.io.File

enum class PostMediaSelectionReason {
    EXPLICIT_MEDIA,
    FULL_MEDIA,
    PREVIEW_MEDIA,
}

data class PostMediaCandidate(
    val postId: PostId,
    val source: SourceKey,
    val ref: ImageRef,
    val url: String,
    val kind: PostMediaKind,
    val requestHeaders: Map<String, String>,
    val reason: PostMediaSelectionReason,
)

enum class MediaDeliveryActivation {
    PRIMARY,
    QUALITY_UPGRADE,

    ANIMATION_UPGRADE,
    FAILURE_FALLBACK,
}

data class MediaDeliveryCandidate(
    val location: String,
    val ref: ImageRef,
    val activation: MediaDeliveryActivation,
    val requestHeaders: Map<String, String>,
    val previewFallback: Boolean = false,
)

data class MediaDeliveryPlan(
    val candidates: List<MediaDeliveryCandidate>,
) {
    val primary: MediaDeliveryCandidate?
        get() = candidates.firstOrNull()

    fun upgradeIndicesAfter(displayedIndex: Int): List<Int> {
        if (candidates.getOrNull(displayedIndex)?.activation == MediaDeliveryActivation.ANIMATION_UPGRADE) {
            return emptyList()
        }
        val nextIndex = displayedIndex + 1
        return when (candidates.getOrNull(nextIndex)?.activation) {
            MediaDeliveryActivation.QUALITY_UPGRADE -> listOf(nextIndex)
            MediaDeliveryActivation.ANIMATION_UPGRADE -> (nextIndex..candidates.lastIndex).takeWhile { index ->
                candidates[index].activation == MediaDeliveryActivation.ANIMATION_UPGRADE
            }
            else -> emptyList()
        }
    }
}

val Post.stillPreview: ImageRef
    get() = preview.stillPosterOrNull() ?: preview

fun postStillImageCandidate(post: Post): PostMediaCandidate? {
    val candidate = previewImageCandidate(post) ?: return null
    val poster = candidate.ref.stillPosterOrNull() ?: return candidate
    return post.candidate(poster, requireNotNull(poster.url), candidate.reason)
}

private fun previewImageCandidate(post: Post): PostMediaCandidate? {
    val full = post.full
    if (post.id.source == SourceKey.PIXIV && full != null) {
        full.progressiveUrls.firstOrNull(String::isNotBlank)?.let { mediumUrl ->
            val aspectPreservingPreview = full.copy(
                url = mediumUrl,
                progressiveUrls = full.progressiveUrls.drop(1) + listOfNotNull(full.url),
            )
            return post.candidate(
                aspectPreservingPreview,
                mediumUrl,
                PostMediaSelectionReason.FULL_MEDIA,
            )
        }
    }
    return buildList {
        add(post.preview to PostMediaSelectionReason.PREVIEW_MEDIA)
        post.full?.let { add(it to PostMediaSelectionReason.FULL_MEDIA) }
        post.media.forEach { add(it to PostMediaSelectionReason.EXPLICIT_MEDIA) }
    }.firstNotNullOfOrNull { (ref, reason) ->
        ref.url
            ?.takeIf(String::isNotBlank)
            ?.takeUnless { mediaKind(ref) == PostMediaKind.VIDEO }
            ?.let { url -> post.candidate(ref, url, reason) }
    }
}

fun offlineStillFile(offline: Post): File? =
    (listOfNotNull(offline.preview, offline.full) + offline.media).firstNotNullOfOrNull { ref ->
        ref.localPath?.takeUnless { mediaKind(ref) in MOTION_KINDS }?.let(::File)?.takeIf { it.isFile && it.length() > 0L }
    }

private val MOTION_KINDS = setOf(PostMediaKind.VIDEO, PostMediaKind.UGOIRA)

fun postPlaybackMediaCandidate(post: Post): PostMediaCandidate? {
    return post.orderedPlayableRefs().firstNotNullOfOrNull { (ref, reason) ->
        (ref.localPath?.takeIf(String::isNotBlank) ?: ref.url?.takeIf(String::isNotBlank))
            ?.takeIf { mediaKind(ref) == PostMediaKind.VIDEO }
            ?.let { url -> post.candidate(ref, url, reason) }
    }
}

sealed interface PostMotion {
    data class Video(val location: String, val headers: Map<String, String>) : PostMotion

    data class Ugoira(val postId: PostId) : PostMotion
}

fun postMotion(post: Post): PostMotion? {
    if (isPixivUgoiraPost(post)) return PostMotion.Ugoira(post.id)
    val video = postPlaybackMediaCandidate(post) ?: return null
    val location = video.ref.feedPreviewLocation(metered = true) ?: return null
    return PostMotion.Video(normalizeMediaUrl(post.id.source, location) ?: location, video.requestHeaders)
}

fun HostOutageTracker.holdsMotion(post: Post): Boolean =
    isSiteRateLimited(post.id.source.referer()) ||
        postStillImageCandidate(post)?.let { isRateLimited(it.url) } == true ||
        (postMotion(post) as? PostMotion.Video)?.let { isRateLimited(it.location) } == true

val Post.fileComesFromDetails: Boolean
    get() = full?.hasAnyLocation() != true && (isVideo || (durationMs ?: 0L) > 0L)

val Post.awaitsVideoStream: Boolean
    get() = media.isEmpty() && fileComesFromDetails

fun postDownloadMediaCandidate(post: Post): PostMediaCandidate? {
    return post.orderedPlayableRefs().firstNotNullOfOrNull { (ref, reason) ->
        ref.url?.takeIf(String::isNotBlank)?.let { url -> post.candidate(ref, url, reason) }
    }
}

val Post.downloadablePages: List<ImageRef>
    get() = media.ifEmpty { listOfNotNull(full) }

fun postMediaItems(post: Post): List<ImageRef> =
    postOwnMediaItems(post).ifEmpty { listOf(normalizedMediaRef(post, post.preview)) }

fun postMediaIsPreviewStandIn(post: Post): Boolean = postOwnMediaItems(post).isEmpty()

private fun postOwnMediaItems(post: Post): List<ImageRef> {
    val explicitMedia = post.media.map { ref -> normalizedMediaRef(post, ref) }
        .filter(ImageRef::hasAnyLocation)
    if (explicitMedia.isNotEmpty()) return explicitMedia
    return listOfNotNull(post.full?.let { normalizedMediaRef(post, it) })
}

fun previewMediaDeliveryPlan(post: Post): MediaDeliveryPlan {
    val animatedFull = post.full?.takeIf(::isAnimatedImageMediaRef)
    val hasLocalAnimation = !animatedFull?.localPath.isNullOrBlank()
    val chosen = if (hasLocalAnimation) animatedFull else previewImageCandidate(post)?.ref
    val stillPoster = chosen?.stillPosterOrNull()
    val preferred = stillPoster ?: chosen
    val showsAnimation = chosen != null && isAnimatedImageMediaRef(chosen)
    val animationUpgrade = if (stillPoster != null) {
        chosen
    } else {
        animatedFull?.takeUnless { hasLocalAnimation || showsAnimation || it.url.isNullOrBlank() }
    }
    val refs = buildList {
        preferred?.let(::add)
        chosen?.let(::add)
        add(post.preview)
        post.full?.let(::add)
        post.media.firstOrNull()?.let(::add)
    }.distinct()
    return mediaDeliveryPlan(
        post = post,
        refs = refs,
        qualityUpgradeRefs = if (post.id.source.presentation().cardsStayOnPreview || showsAnimation) {
            emptySet()
        } else {
            refs.filterTo(linkedSetOf()) { ref -> ref != post.preview || ref == preferred }
        },
        preferredUrlFirst = preferred,
        animationUpgradeRef = animationUpgrade,
        nonUpgradeLocations = feedOriginalLocations(post),
        upgradesToSmallOriginal = post.hasSmallOriginal(),
    )
}

internal const val FEED_SMALL_ORIGINAL_MAX_EDGE_PX = 1_280

private fun ImageRef.stillPosterOrNull(): ImageRef? {
    if (!isAnimatedImageMediaRef(this) || !localPath.isNullOrBlank() || url.isNullOrBlank()) return null
    val poster = thumbnailUrl?.takeIf { it.isNotBlank() && it != url } ?: return null
    return ImageRef(url = poster, localPath = null, mime = null)
}

private fun Post.hasSmallOriginal(): Boolean {
    val longEdge = maxOf(width ?: return false, height ?: return false)
    return longEdge in 1..FEED_SMALL_ORIGINAL_MAX_EDGE_PX
}

private fun feedOriginalLocations(post: Post): Set<String> =
    listOfNotNull(post.full, post.media.firstOrNull())
        .filter { ref -> ref.progressiveUrls.any(String::isNotBlank) }
        .mapNotNullTo(hashSetOf()) { ref -> normalizeMediaUrl(post.id.source, ref.url) }

fun viewerMediaDeliveryPlan(post: Post, media: ImageRef): MediaDeliveryPlan {
    val mediaIndex = post.media.indexOf(media)
    val samePageFallbacks = if (mediaIndex <= 0) {
        listOfNotNull(post.full, post.preview)
    } else {
        emptyList()
    }
    return mediaDeliveryPlan(
        post = post,
        refs = listOf(media) + samePageFallbacks,
        qualityUpgradeRefs = setOf(media),
        preferredUrlFirst = null,
        previewFallbackRef = post.preview.takeIf { it != media },
    )
}

private fun mediaDeliveryPlan(
    post: Post,
    refs: List<ImageRef>,
    qualityUpgradeRefs: Set<ImageRef>,
    preferredUrlFirst: ImageRef?,
    animationUpgradeRef: ImageRef? = null,
    nonUpgradeLocations: Set<String> = emptySet(),
    upgradesToSmallOriginal: Boolean = false,
    previewFallbackRef: ImageRef? = null,
): MediaDeliveryPlan {
    val seen = linkedSetOf<String>()
    val candidates = buildList {
        refs.forEach refsLoop@ { ref ->
            if (mediaKind(ref) == PostMediaKind.VIDEO) return@refsLoop
            val normalizedRef = normalizedMediaRef(post, ref)
            val isAnimationUpgrade = ref == animationUpgradeRef
            val locations = imageLocations(normalizedRef, isAnimationUpgrade, urlFirst = ref == preferredUrlFirst)
            locations.forEach locationsLoop@ { (rawLocation, isFallbackCopy) ->
                val location = normalizeMediaUrl(post.id.source, rawLocation)
                    ?.takeIf(String::isNotBlank)
                    ?: return@locationsLoop
                if (!isLikelyImageLocation(normalizedRef.mime, location) || !seen.add(location)) {
                    return@locationsLoop
                }
                val activation = mediaDeliveryActivation(
                    isFirstCandidate = isEmpty(),
                    isAnimationUpgrade = isAnimationUpgrade,
                    isQualityUpgrade = ref in qualityUpgradeRefs &&
                        !isFallbackCopy &&
                        (normalizedRef.hasLighterRenditions() || upgradesToSmallOriginal) &&
                        normalizedRef.localPath.isNullOrBlank() &&
                        location !in nonUpgradeLocations,
                )
                add(
                    MediaDeliveryCandidate(
                        location = location,
                        ref = normalizedRef,
                        activation = activation,
                        requestHeaders = post.id.source.requestHeaders(),
                        previewFallback = ref == previewFallbackRef,
                    )
                )
            }
        }
    }
    return MediaDeliveryPlan(candidates)
}

private fun mediaDeliveryActivation(
    isFirstCandidate: Boolean,
    isAnimationUpgrade: Boolean,
    isQualityUpgrade: Boolean,
): MediaDeliveryActivation = when {
    isFirstCandidate -> MediaDeliveryActivation.PRIMARY
    isAnimationUpgrade -> MediaDeliveryActivation.ANIMATION_UPGRADE
    isQualityUpgrade -> MediaDeliveryActivation.QUALITY_UPGRADE
    else -> MediaDeliveryActivation.FAILURE_FALLBACK
}

private data class ImageLocation(val location: String, val isFallbackCopy: Boolean = false)

private fun imageLocations(ref: ImageRef, isAnimationUpgrade: Boolean, urlFirst: Boolean): List<ImageLocation> =
    if (isAnimationUpgrade) animatedImageLocations(ref) else orderedImageLocations(ref, urlFirst)

private fun orderedImageLocations(ref: ImageRef, urlFirst: Boolean): List<ImageLocation> = buildList {
    ref.localPath?.takeIf(String::isNotBlank)?.let { add(ImageLocation(it)) }
    val renditions = ref.progressiveUrls.filter(String::isNotBlank).map(::ImageLocation)
    val url = ref.url?.takeIf(String::isNotBlank)?.let { listOf(ImageLocation(it)) }.orEmpty()
    addAll(if (urlFirst) url + renditions else renditions + url)
    ref.fallbackUrls.filter(String::isNotBlank).mapTo(this) { ImageLocation(it, isFallbackCopy = true) }
}

private fun animatedImageLocations(ref: ImageRef): List<ImageLocation> = buildList {
    ref.url?.takeIf(String::isNotBlank)?.let { add(ImageLocation(it)) }
    (ref.progressiveUrls + ref.fallbackUrls)
        .filter(String::isNotBlank)
        .filterNot { location -> location.fileExtension() in STATIC_IMAGE_EXTENSIONS }
        .mapTo(this, ::ImageLocation)
}

private fun ImageRef.hasLighterRenditions(): Boolean = progressiveUrls.any(String::isNotBlank)

private fun String.fileExtension(): String =
    substringBefore('?').substringBefore('#').trim().lowercase().substringAfterLast('.', "")

fun isLikelyImageLocation(mime: String?, location: String): Boolean {
    val normalizedMime = mime?.trim()?.lowercase()
    if (normalizedMime?.startsWith("image/") == true) return true
    if (normalizedMime?.startsWith("video/") == true) return false
    return location.fileExtension() in IMAGE_EXTENSIONS
}

fun normalizeMediaUrl(source: SourceKey, location: String?): String? =
    if (source == SourceKey.GELBOORU) normalizeGelbooruMediaUrl(location) else location

private fun normalizedMediaRef(post: Post, ref: ImageRef): ImageRef {
    if (post.id.source != SourceKey.GELBOORU) return ref
    return ref.copy(
        url = normalizeMediaUrl(post.id.source, ref.url),
        progressiveUrls = ref.progressiveUrls.mapNotNull { normalizeMediaUrl(post.id.source, it) },
        fallbackUrls = ref.fallbackUrls.mapNotNull { normalizeMediaUrl(post.id.source, it) },
    )
}

private fun Post.orderedPlayableRefs(): List<Pair<ImageRef, PostMediaSelectionReason>> = buildList {
    media.forEach { add(it to PostMediaSelectionReason.EXPLICIT_MEDIA) }
    full?.let { add(it to PostMediaSelectionReason.FULL_MEDIA) }
    add(preview to PostMediaSelectionReason.PREVIEW_MEDIA)
}

private fun Post.candidate(
    ref: ImageRef,
    url: String,
    reason: PostMediaSelectionReason,
): PostMediaCandidate {
    val normalizedRef = normalizedMediaRef(this, ref)
    return PostMediaCandidate(
        postId = id,
        source = id.source,
        ref = normalizedRef,
        url = normalizeMediaUrl(id.source, url) ?: url,
        kind = mediaKind(normalizedRef),
        requestHeaders = id.source.requestHeaders(),
        reason = reason,
    )
}

private fun ImageRef.hasAnyLocation(): Boolean = !url.isNullOrBlank() || !localPath.isNullOrBlank() || streams.isNotEmpty()

private val IMAGE_EXTENSIONS = setOf("gif", "png", "webp", "jpg", "jpeg", "bmp", "heic", "heif", "avif")
private val STATIC_IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "bmp", "avif", "heic", "heif")
