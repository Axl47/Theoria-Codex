package com.theoriacodex.domain.model

import com.theoriacodex.domain.encoding.percentEncode

const val NHENTAI_ARTIST_QUERY_PREFIX = "artist:"

fun canonicalNhentaiArtistIdentity(value: String): String? = value
    .trim()
    .removePrefix("-")
    .replace('_', ' ')
    .replace(NHENTAI_ARTIST_WHITESPACE, " ")
    .trim()
    .lowercase()
    .takeIf(String::isNotBlank)

fun nhentaiArtistCreatorProfile(displayName: String): CreatorProfile? {
    val identity = canonicalNhentaiArtistIdentity(displayName) ?: return null
    val slug = identity.replace(NHENTAI_ARTIST_WHITESPACE, "-").percentEncode()
    val escaped = identity.replace("\\", "\\\\").replace("\"", "\\\"")
    val quoted = if (identity.any(Char::isWhitespace)) "\"$escaped\"" else escaped
    return CreatorProfile(
        source = SourceKey.NHENTAI,
        displayName = displayName.trim(),
        profileId = identity,
        profileUrl = "https://nhentai.net/artist/$slug/",
        uploadsQuery = "$NHENTAI_ARTIST_QUERY_PREFIX$quoted",
    )
}

private val NHENTAI_ARTIST_WHITESPACE = Regex("\\s+")
