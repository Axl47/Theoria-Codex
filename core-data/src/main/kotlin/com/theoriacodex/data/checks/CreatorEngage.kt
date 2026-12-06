package com.theoriacodex.data.checks

import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.domain.model.CreatorProfile

fun creatorUnitId(
    follows: List<FollowedCreator>,
    groups: List<List<CreatorProfile>>,
    shown: List<CreatorProfile>,
): CheckUnitId? {
    val keys = shown.mapTo(mutableSetOf(), CreatorProfile::followKey)
    val memberships = follows.filter { it.creator.followKey() in keys }.mapTo(mutableSetOf(), FollowedCreator::membershipId)
    return creatorUnits(follows, groups).firstOrNull { unit -> unit.members.any { it.key in memberships } }?.id
}
