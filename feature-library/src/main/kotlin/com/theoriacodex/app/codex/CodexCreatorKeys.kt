package com.theoriacodex.app.codex

import androidx.compose.runtime.compositionLocalOf
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.data.repository.groupOf
import com.theoriacodex.data.repository.identityKey
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.tags.CREATOR_KEY_PREFIX
import com.theoriacodex.domain.tags.CreatorKey

val LocalCodexCreatorAliases = compositionLocalOf<List<List<CreatorProfile>>> { emptyList() }

internal fun List<List<CreatorProfile>>.creatorKey(creator: CreatorProfile): CreatorKey {
    val primary = groupOf(creator)?.first() ?: creator
    return CreatorKey(primary.identityKey(), primary.displayName)
}

internal fun List<List<CreatorProfile>>.currentTagKey(key: String): String {
    val followKey = key.removePrefix(CREATOR_KEY_PREFIX).takeIf { it != key } ?: return key
    val group = firstOrNull { members -> members.any { it.followKey() == followKey } } ?: return key
    return CREATOR_KEY_PREFIX + creatorKey(group.first()).key
}
