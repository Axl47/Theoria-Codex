package com.theoriacodex.data.checks

import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.data.repository.markKey
import com.theoriacodex.domain.model.CreatorProfile

fun creatorUnits(follows: List<FollowedCreator>, groups: List<List<CreatorProfile>> = emptyList()): List<CheckedUnit> {
    val position = HashMap<String, Pair<Int, Int>>()
    groups.forEachIndexed { group, profiles -> profiles.forEachIndexed { index, profile -> position.putIfAbsent(profile.followKey(), group to index) } }
    val units = LinkedHashMap<Any, MutableList<FollowedCreator>>()
    follows.forEach { follow ->
        val key: Any = position[follow.creator.followKey()]?.first?.let { "group$it" } ?: follow.membershipId
        units.getOrPut(key) { mutableListOf() } += follow
    }
    return units.values.map { members ->
        val ordered = members.sortedBy { position[it.creator.followKey()]?.second ?: 0 }
        val head = ordered.first()
        val primary = position[head.creator.followKey()]?.first?.let { groups[it].first() } ?: head.creator
        val pending = ordered.filter { it.unannounced }
        CheckedUnit(
            id = CheckUnitId("creator:${head.membershipId}"),
            kind = CheckUnitKind.CREATOR,
            title = primary.displayName,
            unread = ordered.flatMap { follow -> follow.newPostIds.map { it.markKey() } }.distinct().size,
            unannounced = pending.isNotEmpty(),
            comeback = pending.any { it.comeback },
            unannouncedThrough = pending.maxOfOrNull { it.addedAtEpochMs ?: 0L },
            witness = ordered.sortedBy { it.membershipId }.joinToString("|") { "${it.membershipId}:${digest(it.seenPostIds)}" },
            lastActivityAtEpochMs = ordered.mapNotNull { it.addedAtEpochMs ?: it.checkedAtEpochMs }.maxOrNull(),
            members = ordered.map { CheckMember(it.membershipId, it.creator.source) },
        )
    }
}

fun searchUnits(searches: List<SavedSearchEntry>, marks: Map<String, NewPostMarks>): List<CheckedUnit> =
    searches.map { search ->
        val own = marks[search.id] ?: NewPostMarks()
        CheckedUnit(
            id = searchUnitId(search.id),
            kind = CheckUnitKind.SEARCH,
            title = search.name,
            unread = own.newPostCount,
            unannounced = own.unannounced,
            comeback = own.unannounced && own.comeback,
            unannouncedThrough = own.addedAtEpochMs.takeIf { own.unannounced },
            witness = digest(own.seenPostIds),
            lastActivityAtEpochMs = own.addedAtEpochMs ?: own.checkedAtEpochMs,
            members = listOf(CheckMember(search.id, null)),
        )
    }

fun searchUnitId(id: String) = CheckUnitId("search:$id")
