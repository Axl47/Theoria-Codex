package com.theoriacodex.app.codex

import androidx.compose.runtime.compositionLocalOf
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.data.repository.groupOf
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.tags.CreatorKey

val LocalCodexCreatorAliases = compositionLocalOf<List<List<CreatorProfile>>> { emptyList() }

internal fun List<List<CreatorProfile>>.creatorKey(creator: CreatorProfile): CreatorKey {
    val primary = groupOf(creator)?.first() ?: creator
    return CreatorKey(primary.followKey(), primary.displayName)
}
