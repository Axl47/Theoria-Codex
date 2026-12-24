package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.CreatorProfileStorageRecord
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey

internal fun List<List<CreatorProfile>>.toAliasRecords(): List<List<CreatorProfileStorageRecord>>? =
    takeIf(List<*>::isNotEmpty)?.map(List<CreatorProfile>::toCreatorRecords)

internal fun List<CreatorProfile>.toCreatorRecords(): List<CreatorProfileStorageRecord> =
    map { CreatorProfileStorageRecord(it.source.id, it.displayName, it.profileId, it.profileUrl, it.uploadsQuery) }

internal fun List<List<CreatorProfileStorageRecord>>?.isStrictAliasList(): Boolean {
    if (orEmpty().size > MAX_ALIAS_GROUPS || orEmpty().any { it.size > MAX_ALIAS_MEMBERS }) return false
    val groups = orEmpty().map { group ->
        group.map { record ->
            SourceKey.parse(record.source)?.let { CreatorProfile(it, record.displayName, record.profileId, record.profileUrl, record.uploadsQuery) }
        }
    }
    if (groups.any { group -> group.any { it == null } }) return false
    val strict = groups.map { it.filterNotNull() }
    return strict == normalizeCreatorAliases(strict)
}

internal fun List<List<CreatorProfileStorageRecord>>?.toAliasGroups(): List<List<CreatorProfile>> =
    orEmpty().map(List<CreatorProfileStorageRecord>::toCreators)

internal fun List<CreatorProfileStorageRecord>.toCreators(): List<CreatorProfile> = mapNotNull { record ->
    val source = SourceKey.parse(record.source) ?: return@mapNotNull null
    CreatorProfile(source, record.displayName, record.profileId, record.profileUrl, record.uploadsQuery)
}
