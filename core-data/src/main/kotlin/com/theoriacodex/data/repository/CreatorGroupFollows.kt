package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.PostId
import java.util.UUID

suspend fun CreatorFollowsRepository.followMembers(members: List<CreatorProfile>) {
    settings.updateSettings { current ->
        val present = current.followedCreators.mapTo(mutableSetOf()) { it.creator.followKey() }
        val missing = members.filter { it.followKey() !in present }.distinctBy(CreatorProfile::followKey)
        if (missing.isEmpty()) current
        else {
            require(missing.all { !it.uploadsQuery.isNullOrBlank() }) { "Creator has no uploads query" }
            require(current.followedCreators.size + missing.size <= MAX_FOLLOWED_CREATORS) { "Follow limit reached (200 creators)" }
            current.copy(followedCreators = current.followedCreators + missing.map { FollowedCreator(it, UUID.randomUUID().toString()) })
        }
    }
}

suspend fun CreatorFollowsRepository.markShownMembers(members: List<CreatorProfile>, shown: Collection<PostId>) {
    members.forEach { member ->
        markShown(member, shown.filter { it.source == member.source }.map(PostId::sourcePostId))
    }
}

suspend fun CreatorFollowsRepository.linkCreators(base: CreatorProfile, other: CreatorProfile) {
    settings.updateSettings { current -> current.copy(creatorAliases = current.creatorAliases.linked(base, other)) }
}

suspend fun CreatorFollowsRepository.unlinkCreator(member: CreatorProfile) {
    settings.updateSettings { current -> current.copy(creatorAliases = current.creatorAliases.unlinked(member)) }
}

fun List<FollowedCreator>.allFollowed(members: List<CreatorProfile>): Boolean {
    val keys = mapTo(mutableSetOf()) { it.creator.followKey() }
    return members.all { it.followKey() in keys }
}

fun List<FollowedCreator>.distinctNewPostCount(): Int =
    flatMapTo(mutableSetOf()) { follow -> follow.newPostIds.map(PostId::markKey) }.size

fun AppSettings.followedUnitCount(): Int =
    followedCreators.mapTo(mutableSetOf()) { creatorGroupKey(creatorAliases.membersOf(it.creator)) }.size
