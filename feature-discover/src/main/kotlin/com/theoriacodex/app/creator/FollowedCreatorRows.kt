package com.theoriacodex.app.creator

import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.RemovedFollows
import com.theoriacodex.data.repository.creatorGroupKey
import com.theoriacodex.data.repository.distinctNewPostCount
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.data.repository.membersOf
import com.theoriacodex.domain.model.CreatorProfile

internal sealed interface FollowedCreatorRow {
    val key: String
    val members: List<CreatorProfile>
    val newPostCount: Int

    data class Followed(override val members: List<CreatorProfile>, val follows: List<FollowedCreator>) : FollowedCreatorRow {
        override val key: String get() = follows.first().membershipId
        override val newPostCount: Int get() = follows.distinctNewPostCount()
    }

    data class Vacated(override val members: List<CreatorProfile>, val removed: RemovedFollows) : FollowedCreatorRow {
        override val key: String get() = "vacated:${removed.items.first().follow.membershipId}"
        override val newPostCount: Int get() = removed.items.map { it.follow }.distinctNewPostCount()
    }
}

internal fun followedCreatorRows(
    follows: List<FollowedCreator>,
    aliases: List<List<CreatorProfile>>,
    removed: RemovedFollows?,
): List<FollowedCreatorRow> {
    val rows = mutableListOf<FollowedCreatorRow>()
    val grouped = mutableSetOf<String>()
    for (follow in follows) {
        val members = aliases.membersOf(follow.creator)
        if (!grouped.add(creatorGroupKey(members))) continue
        val ordered = members.mapNotNull { member -> follows.firstOrNull { it.creator.followKey() == member.followKey() } }
        rows += FollowedCreatorRow.Followed(members, ordered.ifEmpty { listOf(follow) })
    }
    val gone = removed?.takeIf { r -> r.items.none { item -> follows.any { it.creator.followKey() == item.follow.creator.followKey() } } }
    if (gone != null) {
        rows.add(gone.items.first().index.coerceIn(0, rows.size), FollowedCreatorRow.Vacated(aliases.membersOf(gone.primary), gone))
    }
    return rows.sortedByDescending(FollowedCreatorRow::newPostCount)
}
