package com.theoriacodex.app.statistics

import com.theoriacodex.app.recommend.TagAffinityInputs
import com.theoriacodex.app.recommend.affinity
import com.theoriacodex.app.recommend.isFileTag
import com.theoriacodex.app.recommend.isImageTextTag
import com.theoriacodex.app.recommend.trainingTagsFor
import com.theoriacodex.data.repository.LifetimeStatistics
import com.theoriacodex.domain.model.CreatorRole
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.normalizeMatchToken

internal fun wrappedTagsSlide(library: YearLibrary, statistics: LifetimeStatistics, affinity: TagAffinityInputs): WrappedSlide.Tags? {
    val posts = library.rankedSavedPosts.mapNotNull(library.postsById::get)
    val tagsByPost = distinctiveTagsByPost(posts, affinity)
    val distinctive = rankTags(posts, tagsByPost, affinity, MIN_TAG_POSTS).take(TOP_TAGS)
    val watched = topWatchedSource(statistics)
    val saved = topSavedSource(library)
    val contrast = if (watched != null && saved != null && watched != saved) WrappedSourceContrast(watched, saved) else null
    val quarters = posts.groupBy { post -> (library.date(library.savedAt.getValue(post.id)).monthValue - 1) / MONTHS_PER_QUARTER + 1 }
        .toSortedMap()
        .mapNotNull { (quarter, inQuarter) ->
            if (inQuarter.size < MIN_QUARTER_POSTS) return@mapNotNull null
            rankTags(inQuarter, tagsByPost, affinity, MIN_QUARTER_TAG_POSTS).firstOrNull()?.let { WrappedQuarterTag(quarter, it.tag, it.postCount) }
        }
    val creator = wrappedTopCreator(posts)
    if (distinctive.isEmpty() && creator == null && contrast == null && quarters.isEmpty()) return null
    return WrappedSlide.Tags(distinctive, creator, contrast, quarters)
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

internal fun wrappedTopCreator(posts: List<Post>): WrappedCreator? {
    val names = posts.flatMap { post ->
        val artists = post.creatorProfiles.filter { it.role == CreatorRole.ARTIST }.map { it.displayName } +
            post.taxonomy.filter { it.facet == SearchFacet.ARTIST }.map { it.value }
        artists.map(String::trim).filter(String::isNotBlank).distinctBy(::normalizeMatchToken)
    }
    return names.groupBy(::normalizeMatchToken).entries
        .filter { it.value.size >= MIN_CREATOR_POSTS }
        .sortedWith(compareByDescending<Map.Entry<String, List<String>>> { it.value.size }.thenBy { it.key })
        .firstOrNull()?.let { WrappedCreator(it.value.mostCommon(), it.value.size) }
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
