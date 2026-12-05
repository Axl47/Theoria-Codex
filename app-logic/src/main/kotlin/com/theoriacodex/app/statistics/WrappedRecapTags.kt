package com.theoriacodex.app.statistics

import com.theoriacodex.app.recommend.TagAffinityInputs
import com.theoriacodex.app.recommend.affinity
import com.theoriacodex.app.recommend.isFileTag
import com.theoriacodex.app.recommend.isImageTextTag
import com.theoriacodex.app.recommend.trainingTagsFor
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.CreatorRole
import com.theoriacodex.domain.model.HITOMI_ARTIST_QUERY_PREFIX
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.canonicalHitomiArtistIdentity
import com.theoriacodex.domain.model.canonicalNhentaiArtistIdentity
import com.theoriacodex.domain.model.nhentaiArtistCreatorProfile
import com.theoriacodex.domain.tags.normalizeMatchToken

internal fun wrappedTagsSlide(library: YearLibrary, affinity: TagAffinityInputs): WrappedSlide.Tags? {
    val posts = library.rankedSavedPosts.mapNotNull(library.postsById::get)
    val tagsByPost = distinctiveTagsByPost(posts, affinity)
    val distinctive = rankTags(posts, tagsByPost, affinity, MIN_TAG_POSTS).take(TOP_TAGS)
    val quarters = posts.groupBy { post -> (library.date(library.savedAt.getValue(post.id)).monthValue - 1) / MONTHS_PER_QUARTER + 1 }
        .toSortedMap()
        .mapNotNull { (quarter, inQuarter) ->
            if (inQuarter.size < MIN_QUARTER_POSTS) return@mapNotNull null
            rankTags(inQuarter, tagsByPost, affinity, MIN_QUARTER_TAG_POSTS).firstOrNull()?.let { WrappedQuarterTag(quarter, it.tag, it.postCount) }
        }
    val creator = wrappedTopCreator(posts)
    if (distinctive.isEmpty() && creator == null && quarters.isEmpty()) return null
    return WrappedSlide.Tags(distinctive, creator, quarters)
}

internal fun wrappedTopTags(posts: List<Post>, affinity: TagAffinityInputs): List<WrappedTag> =
    rankTags(posts, distinctiveTagsByPost(posts, affinity), affinity, MIN_TAG_POSTS).take(TOP_TAGS)

private data class PostTag(val token: String, val display: String)

private fun distinctiveTagsByPost(posts: List<Post>, inputs: TagAffinityInputs): Map<PostId, List<PostTag>> {
    val savedShare = posts.groupBy { it.id.source }.mapValues { (_, inSource) -> savedTagShare(inSource) }
    val verdicts = HashMap<Pair<SourceKey, String>, Boolean>()
    return posts.associate { post ->
        val source = post.id.source
        post.id to distinctiveTags(post) { tag, token ->
            verdicts.getOrPut(source to token) { informativeFor(inputs, source, tag, token, savedShare[source].orEmpty()) }
        }
    }
}

private fun distinctiveTags(post: Post, informative: (tag: String, token: String) -> Boolean): List<PostTag> =
    trainingTags(post).mapNotNull { (tag, token) ->
        val keep = !isFileTag(token) && !isImageTextTag(token) && informative(tag, token)
        if (keep) PostTag(token, tag.trim().replace('_', ' ')) else null
    }.distinctBy(PostTag::token)

private fun trainingTags(post: Post): List<Pair<String, String>> =
    trainingTagsFor(post).map { tag -> tag to normalizeMatchToken(tag) }.filter { it.second.isNotBlank() }

private fun savedTagShare(posts: List<Post>): Map<String, Double> {
    if (posts.size < MIN_SOURCE_POSTS_FOR_SHARE) return emptyMap()
    return posts.flatMap { post -> trainingTags(post).map { it.second }.distinct() }
        .groupingBy { it }.eachCount()
        .mapValues { (_, count) -> count.toDouble() / posts.size }
}

private fun informativeFor(inputs: TagAffinityInputs, source: SourceKey, tag: String, token: String, savedShare: Map<String, Double>): Boolean {
    val affinity = inputs.affinity(source, tag, savedShare)
    if (affinity.universal) return false
    return if (inputs.hasHistory(source)) affinity.informative else (savedShare[token] ?: 0.0) <= MAX_COLD_SAVED_SHARE
}

private fun rankTags(
    posts: List<Post>,
    tagsByPost: Map<PostId, List<PostTag>>,
    inputs: TagAffinityInputs,
    minPosts: Int,
): List<WrappedTag> {
    val byToken = posts.flatMap { post -> tagsByPost[post.id].orEmpty().map { tag -> tag to post.id.source } }.groupBy { it.first.token }
    return byToken.mapNotNull { (token, uses) ->
        if (uses.size < minPosts) return@mapNotNull null
        val bySource = uses.groupBy({ it.second }, { it.first })
        val dominant = bySource.entries.sortedWith(
            compareByDescending<Map.Entry<SourceKey, List<PostTag>>> { it.value.size }.thenBy { it.key.id },
        ).first()
        val lift = bySource.keys.mapNotNull { inputs.lift(it, token) }.maxOrNull() ?: 1.0
        RankedTag(WrappedTag(dominant.value.map(PostTag::display).mostCommon(), dominant.key, uses.size), uses.size * lift.coerceIn(1.0, MAX_LIFT_WEIGHT), token)
    }.sortedWith(
        compareByDescending<RankedTag> { it.weight }.thenByDescending { it.tag.postCount }.thenBy { it.token },
    ).map(RankedTag::tag)
}

private data class RankedTag(val tag: WrappedTag, val weight: Double, val token: String)

private data class CreatorMention(
    val key: String,
    val name: String,
    val source: SourceKey,
    val profile: CreatorProfile,
    val realProfile: Boolean,
)

internal fun wrappedTopCreator(posts: List<Post>): WrappedCreator? {
    val mentions = posts.flatMap(::postCreatorMentions)
    val winner = mentions.groupBy(CreatorMention::key).entries
        .filter { it.value.size >= MIN_CREATOR_POSTS }
        .sortedWith(compareByDescending<Map.Entry<String, List<CreatorMention>>> { it.value.size }.thenBy { it.key })
        .firstOrNull() ?: return null
    val bySource = winner.value.groupBy(CreatorMention::source).entries
        .sortedWith(compareByDescending<Map.Entry<SourceKey, List<CreatorMention>>> { it.value.size }.thenBy { it.key.id })
        .first()
    val chosenProfile = bySource.value.firstOrNull(CreatorMention::realProfile)?.profile
        ?: winner.value.firstOrNull(CreatorMention::realProfile)?.profile
        ?: bySource.value.first().profile
    return WrappedCreator(
        name = winner.value.map(CreatorMention::name).mostCommon(),
        postCount = winner.value.size,
        source = chosenProfile.source,
        profile = chosenProfile,
    )
}

private fun postCreatorMentions(post: Post): List<CreatorMention> {
    val real = post.creatorProfiles.filter { it.role == CreatorRole.ARTIST }.mapNotNull { profile ->
        val name = profile.displayName.trim().takeIf(String::isNotBlank) ?: return@mapNotNull null
        val nameToken = normalizedArtistToken(profile.source, name)
        val distinctAccountId = profile.profileId?.trim()?.takeIf {
            it.isNotBlank() && normalizedArtistToken(profile.source, it) != nameToken
        }
        val key = if (distinctAccountId != null) "id:${profile.source.id}:${distinctAccountId.lowercase()}" else "name:$nameToken"
        CreatorMention(key, name, profile.source, profile, realProfile = true)
    }
    val realNameTokens = real.mapTo(HashSet()) { normalizedArtistToken(it.source, it.name) }
    val terms = post.taxonomy.filter { it.facet == SearchFacet.ARTIST }.mapNotNull { term ->
        val name = term.value.trim().takeIf(String::isNotBlank) ?: return@mapNotNull null
        val token = normalizedArtistToken(post.id.source, name)
        if (token in realNameTokens) return@mapNotNull null
        CreatorMention("name:$token", name, post.id.source, artistTermCreatorProfile(post.id.source, name), realProfile = false)
    }
    return (real + terms).distinctBy(CreatorMention::key)
}

private fun normalizedArtistToken(source: SourceKey, value: String): String = when (source) {
    SourceKey.NHENTAI -> canonicalNhentaiArtistIdentity(value) ?: normalizeMatchToken(value)
    SourceKey.HITOMI -> canonicalHitomiArtistIdentity(value) ?: normalizeMatchToken(value)
    else -> normalizeMatchToken(value)
}

private fun artistTermCreatorProfile(source: SourceKey, name: String): CreatorProfile = when (source) {
    SourceKey.HITOMI -> canonicalHitomiArtistIdentity(name)?.let { identity ->
        CreatorProfile(source, name, profileId = identity, uploadsQuery = "$HITOMI_ARTIST_QUERY_PREFIX$identity")
    } ?: CreatorProfile(source, name)
    SourceKey.NHENTAI -> nhentaiArtistCreatorProfile(name) ?: CreatorProfile(source, name)
    else -> CreatorProfile(source, name, uploadsQuery = name)
}

private fun List<String>.mostCommon(): String =
    groupingBy { it }.eachCount().entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .first().key

private const val TOP_TAGS = 5
private const val MIN_TAG_POSTS = 3
private const val MIN_QUARTER_POSTS = 5
private const val MIN_QUARTER_TAG_POSTS = 2
private const val MIN_CREATOR_POSTS = 2
private const val MONTHS_PER_QUARTER = 3
private const val MAX_LIFT_WEIGHT = 4.0
private const val MIN_SOURCE_POSTS_FOR_SHARE = 4
private const val MAX_COLD_SAVED_SHARE = 0.5
