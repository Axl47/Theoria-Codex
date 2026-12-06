package com.theoriacodex.data.checks

import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.domain.model.CreatorProfile

suspend fun UnitAlerts.engageCreator(
    follows: List<FollowedCreator>,
    groups: List<List<CreatorProfile>>,
    shown: List<CreatorProfile>,
) {
    val keys = shown.mapTo(mutableSetOf(), CreatorProfile::followKey)
    val memberships = follows.filter { it.creator.followKey() in keys }.mapTo(mutableSetOf(), FollowedCreator::membershipId)
    creatorUnits(follows, groups).firstOrNull { unit -> unit.members.any { it.key in memberships } }?.let { engage(it.id) }
}
