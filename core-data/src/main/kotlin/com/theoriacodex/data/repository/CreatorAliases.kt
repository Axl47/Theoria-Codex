package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.CreatorProfile

const val MAX_ALIAS_MEMBERS = 8
const val MAX_ALIAS_GROUPS = 100

fun creatorGroupKey(members: List<CreatorProfile>): String =
    members.joinToString("") { member -> member.followKey().let { key -> "${key.length}:$key" } }

fun normalizeCreatorAliases(groups: List<List<CreatorProfile>>): List<List<CreatorProfile>> {
    val kept = mutableListOf<List<CreatorProfile>>()
    for (incoming in groups) {
        val members = incoming.filter { !it.uploadsQuery.isNullOrBlank() }.distinctBy(CreatorProfile::followKey)
        if (members.size !in 2..MAX_ALIAS_MEMBERS) continue
        val keys = members.mapTo(mutableSetOf(), CreatorProfile::followKey)
        val overlapping = kept.filter { group -> group.any { it.followKey() in keys } }
        if (overlapping.isEmpty()) {
            kept += members
            continue
        }
        val union = (overlapping.flatten() + members).distinctBy(CreatorProfile::followKey)
        if (union.size > MAX_ALIAS_MEMBERS) continue
        val at = kept.indexOf(overlapping.first())
        kept.removeAll(overlapping.toSet())
        kept.add(at.coerceAtMost(kept.size), union)
    }
    return kept.take(MAX_ALIAS_GROUPS)
}

fun List<List<CreatorProfile>>.groupOf(creator: CreatorProfile): List<CreatorProfile>? {
    val key = creator.followKey()
    return firstOrNull { group -> group.any { it.followKey() == key } }
}

fun List<List<CreatorProfile>>.membersOf(creator: CreatorProfile): List<CreatorProfile> =
    groupOf(creator) ?: listOf(creator)

fun List<List<CreatorProfile>>.linked(base: CreatorProfile, other: CreatorProfile): List<List<CreatorProfile>> {
    require(!base.uploadsQuery.isNullOrBlank() && !other.uploadsQuery.isNullOrBlank()) { "Profile cannot be linked" }
    val baseGroup = membersOf(base)
    val otherGroup = membersOf(other)
    if (baseGroup.any { it.followKey() == other.followKey() }) return this
    val union = (baseGroup + otherGroup).distinctBy(CreatorProfile::followKey)
    require(union.size <= MAX_ALIAS_MEMBERS) { "A creator can link up to $MAX_ALIAS_MEMBERS profiles" }
    val absorbed = (baseGroup + otherGroup).mapTo(mutableSetOf(), CreatorProfile::followKey)
    val rest = filter { group -> group.none { it.followKey() in absorbed } }
    val at = indexOfFirst { group -> group.any { it.followKey() == base.followKey() } }
    val result = normalizeCreatorAliases(
        if (at < 0) rest + listOf(union) else rest.toMutableList().apply { add(minOf(at, size), union) },
    )
    require(result.any { group -> group.any { it.followKey() == base.followKey() } }) {
        "You can link up to $MAX_ALIAS_GROUPS creators"
    }
    return result
}

fun List<List<CreatorProfile>>.unlinked(member: CreatorProfile): List<List<CreatorProfile>> {
    val key = member.followKey()
    return normalizeCreatorAliases(map { group -> group.filter { it.followKey() != key } })
}
