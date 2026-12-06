package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import java.util.UUID

data class GroupFollowChange(val members: List<CreatorProfile>, val removed: RemovedFollows?)

suspend fun CreatorFollowsRepository.toggleFollow(creator: CreatorProfile, visiblePosts: List<Post>): GroupFollowChange =
    changeFollow(creator, visiblePosts, unfollowOnly = false)

suspend fun CreatorFollowsRepository.unfollowGroup(creator: CreatorProfile): GroupFollowChange =
    changeFollow(creator, emptyList(), unfollowOnly = true)

private suspend fun CreatorFollowsRepository.changeFollow(
    creator: CreatorProfile,
    visiblePosts: List<Post>,
    unfollowOnly: Boolean,
): GroupFollowChange {
    var change = GroupFollowChange(listOf(creator), null)
    settings.updateSettings { current ->
        val members = current.creatorAliases.membersOf(creator)
        val keys = members.mapTo(mutableSetOf(), CreatorProfile::followKey)
        val followed = current.followedCreators
        change = GroupFollowChange(members, null)
        when {
            followed.allFollowed(members) || unfollowOnly -> {
                val items = followed.mapIndexedNotNull { index, follow -> if (follow.creator.followKey() in keys) RemovedFollow(follow, index) else null }
                if (items.isEmpty()) current
                else {
                    change = GroupFollowChange(members, RemovedFollows(items))
                    current.copy(followedCreators = followed.filterIndexed { index, _ -> items.none { it.index == index } })
                }
            }
            members.size > 1 -> current.copy(followedCreators = followed + members.missingFollows(followed))
            else -> current.copy(followedCreators = followed + creator.seededFollow(followed, visiblePosts))
        }
    }
    return change
}

private fun List<CreatorProfile>.missingFollows(followed: List<FollowedCreator>): List<FollowedCreator> {
    val present = followed.mapTo(mutableSetOf()) { it.creator.followKey() }
    val missing = filter { it.followKey() !in present }.distinctBy(CreatorProfile::followKey)
    require(missing.all { !it.uploadsQuery.isNullOrBlank() }) { "Creator has no uploads query" }
    require(followed.size + missing.size <= MAX_FOLLOWED_CREATORS) { "Follow limit reached (200 creators)" }
    return missing.map { FollowedCreator(it, UUID.randomUUID().toString()) }
}

private fun CreatorProfile.seededFollow(followed: List<FollowedCreator>, visiblePosts: List<Post>): List<FollowedCreator> {
    require(!uploadsQuery.isNullOrBlank()) { "Creator has no uploads query" }
    require(followed.size < MAX_FOLLOWED_CREATORS) { "Follow limit reached (200 creators)" }
    val ids = visiblePosts.filter { it.id.source == source }.map { it.id.sourcePostId }.distinct().take(MAX_NEW_POST_MARK_IDS)
    return listOf(FollowedCreator(this, UUID.randomUUID().toString(), ids, ids))
}

internal suspend fun CreatorFollowsRepository.followMembers(members: List<CreatorProfile>) {
    settings.updateSettings { current ->
        val missing = members.missingFollows(current.followedCreators)
        if (missing.isEmpty()) current else current.copy(followedCreators = current.followedCreators + missing)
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
