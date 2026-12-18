package com.theoriacodex.app.creator

import com.theoriacodex.domain.adapter.CreatorBrowsing
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post

fun browseableCreatorProfile(
    profile: CreatorProfile?,
    creatorBrowsing: CreatorBrowsing,
): CreatorProfile? = profile?.takeIf(creatorBrowsing::supports)

data class CreatorProfileAction(
    val label: String,
    val profile: CreatorProfile?,
)

fun creatorProfileActions(
    post: Post,
    creatorBrowsing: CreatorBrowsing,
): List<CreatorProfileAction> {
    if (post.id.source !in creatorBrowsing) return emptyList()

    val explicitProfiles = post.creatorProfiles
        .mapNotNull { profile -> browseableCreatorProfile(profile, creatorBrowsing) }
        .distinct()
    if (explicitProfiles.isNotEmpty()) {
        return explicitProfiles.map { profile ->
            CreatorProfileAction(
                label = profile.displayName.trim(),
                profile = profile,
            )
        }.filter { action -> action.label.isNotBlank() }
    }

    if (post.creatorProfiles.isNotEmpty()) return emptyList()
    val fallbackLabel = post.creatorProfile?.displayName
        ?.trim()
        ?.takeIf(String::isNotBlank)
        ?: post.authorName?.trim()?.takeIf(String::isNotBlank)
        ?: return emptyList()
    return listOf(CreatorProfileAction(label = fallbackLabel, profile = null))
}

