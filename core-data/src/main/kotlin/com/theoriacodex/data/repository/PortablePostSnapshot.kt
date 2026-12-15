package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import java.net.URI

fun portablePostSnapshot(post: Post): Post = post.copy(
    preview = portableBackupImage(post.preview),
    full = post.full?.let(::portableBackupImage)?.takeIf { it.url != null },
    media = post.media.map(::portableBackupImage),
    pageUrl = portablePageUrl(post.pageUrl),
    creatorProfile = post.creatorProfile?.let(::portableBackupCreator),
    creatorProfiles = post.creatorProfiles.map(::portableBackupCreator),
)

internal fun portableBackupCreator(creator: CreatorProfile): CreatorProfile =
    creator.copy(profileUrl = portablePageUrl(creator.profileUrl))

private fun portableBackupImage(image: ImageRef): ImageRef = image.copy(
    url = portableMediaUrl(image.url),
    localPath = null,
    thumbnailUrl = portableMediaUrl(image.thumbnailUrl),
    progressiveUrls = image.progressiveUrls.mapNotNull(::portableMediaUrl),
    fallbackUrls = image.fallbackUrls.mapNotNull(::portableMediaUrl),
    videoVariants = image.videoVariants.mapNotNull { variant ->
        portableMediaUrl(variant.url)?.let { variant.copy(url = it) }
    },
    streams = emptyList(),
)

fun isPortableSourcePostId(value: String): Boolean =
    value.length <= MAX_PORTABLE_POST_ID_LENGTH && PORTABLE_POST_ID.matches(value)

private const val MAX_PORTABLE_POST_ID_LENGTH = 512
private val PORTABLE_POST_ID = Regex("[A-Za-z0-9_-][A-Za-z0-9._~-]*")

fun portableMediaUrl(value: String?): String? = value?.takeIf { raw -> portableAddress(raw)?.let { it.rawQuery == null } == true }

private fun portablePageUrl(value: String?): String? = value?.let(::portablePageQueryUrl) ?: portableMediaUrl(value)

private fun portablePageQueryUrl(value: String): String? {
    val query = portableAddress(value)?.rawQuery ?: return null
    val kept = query.split('&').filter { it.substringBefore('=') in PAGE_QUERY_KEYS }
    val complete = kept.map { it.substringBefore('=') }.sorted() == PAGE_QUERY_KEYS.sorted() &&
        kept.all { PAGE_QUERY_VALUE.matches(it.substringAfter('=', "")) }
    return if (complete) "${value.substringBefore('?')}?${kept.joinToString("&")}" else null
}

private fun portableAddress(value: String): URI? = runCatching { URI(value) }.getOrNull()?.takeIf {
    it.scheme in setOf("https", "http") && !it.host.isNullOrBlank() && it.rawUserInfo == null && it.rawFragment == null
}

private val PAGE_QUERY_KEYS = listOf("page", "s", "id")
private val PAGE_QUERY_VALUE = Regex("[A-Za-z0-9_]+")

