package com.theoriacodex.app.creator

import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey

fun encodeCreatorNavigationIdentity(creator: CreatorProfile): List<String> = listOf(
    creator.source.id,
    creator.displayName,
    creator.profileId.orEmpty(),
    creator.profileUrl.orEmpty(),
    creator.uploadsQuery.orEmpty(),
)

fun decodeCreatorNavigationIdentity(values: List<String>): CreatorProfile? {
    if (values.size != IDENTITY_FIELDS) return null
    val source = SourceKey.parse(values[0]) ?: return null
    return CreatorProfile(
        source = source,
        displayName = values[1],
        profileId = values[2].takeIf(String::isNotBlank),
        profileUrl = values[3].takeIf(String::isNotBlank),
        uploadsQuery = values[4].takeIf(String::isNotBlank),
    )
}

private const val IDENTITY_FIELDS = 5
