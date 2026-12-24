package com.theoriacodex.app.triage

import com.theoriacodex.app.recommend.TagAffinityInputs
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.identityKey
import com.theoriacodex.data.repository.membersOf
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.recommendation.artistTag
import com.theoriacodex.domain.tags.normalizeMatchToken

sealed interface HideTarget {
    data class Tag(val source: SourceKey, val tag: String) : HideTarget
    data class Creator(val creator: CreatorProfile, val accounts: List<CreatorProfile> = listOf(creator)) : HideTarget
}

data class HideRules(
    val tags: Map<SourceKey, Set<String>> = emptyMap(),
    val creators: List<CreatorProfile> = emptyList(),
    val links: List<List<CreatorProfile>> = emptyList(),
) {
    private val accounts = creators.flatMap(links::membersOf)
    private val creatorKeys = accounts.mapTo(HashSet(), CreatorProfile::identityKey)

    val artistTags: Map<SourceKey, Set<String>> = accounts.mapNotNull { account -> account.artistTag?.let { account.source to it } }
        .groupBy({ it.first }) { it.second }.mapValues { it.value.toSet() }

    fun hides(creator: CreatorProfile): Boolean = creatorKeys.isNotEmpty() && creator.identityKey() in creatorKeys

    operator fun plus(target: HideTarget): HideRules = when (target) {
        is HideTarget.Tag -> copy(tags = tags + (target.source to tags[target.source].orEmpty() + normalizeMatchToken(target.tag)))
        is HideTarget.Creator -> copy(creators = creators + target.accounts)
    }

    operator fun minus(target: HideTarget): HideRules = when (target) {
        is HideTarget.Tag -> {
            val left = tags[target.source].orEmpty() - normalizeMatchToken(target.tag)
            copy(tags = if (left.isEmpty()) tags - target.source else tags + (target.source to left))
        }
        is HideTarget.Creator -> copy(creators = creators - target.accounts.toSet())
    }
}

fun AppSettings.hideRules(): HideRules = HideRules(
    tags = forYouBlacklistByProfile[activeProfileId].orEmpty().filter { it.tags.size == 1 }
        .groupBy({ it.source }) { normalizeMatchToken(it.tags.single()) }.mapValues { it.value.toSet() },
    creators = hiddenCreatorsByProfile[activeProfileId].orEmpty(),
    links = creatorAliases,
)

fun hideTargets(post: Post, affinity: TagAffinityInputs, hidden: HideRules, query: Query?, creatorFeed: List<Post> = emptyList()): List<HideTarget> {
    val creators = post.creditedCreators()
    val skipped = query?.let { it.includeTags + it.excludeTags }.orEmpty() + hidden.tags[post.id.source].orEmpty() +
        creators.map(CreatorProfile::displayName)
    return hideCandidates(post, affinity, skipped).map { HideTarget.Tag(post.id.source, it) } +
        creators.filterNot { hidden.hides(it) || it.leads(query) }.map { HideTarget.Creator(it, hidden.links.membersOf(it)) }
            .distinctBy(HideTarget.Creator::accounts).filterNot { it.madeAll(creatorFeed) }.take(CREATOR_CANDIDATE_LIMIT)
}

private fun CreatorProfile.leads(query: Query?): Boolean {
    val name = normalizeMatchToken(displayName)
    val uploads = normalizeMatchToken(uploadsQuery ?: "user:$displayName")
    return query?.includeTerms.orEmpty().any { normalizeMatchToken(it.value) == if (it.facet == SearchFacet.ARTIST) name else uploads }
}

private fun HideTarget.Creator.madeAll(posts: List<Post>): Boolean {
    val own = HideRules(creators = accounts)
    return posts.isNotEmpty() && posts.all { it.hiddenBy(own) }
}

internal fun Post.creditedCreators(): List<CreatorProfile> = creatorProfiles
    .ifEmpty { listOfNotNull(creatorProfile ?: authorName?.let { CreatorProfile(id.source, it.trim()) }) }
    .filter { it.displayName.isNotBlank() }

private const val CREATOR_CANDIDATE_LIMIT = 2
