package com.theoriacodex.app.codex

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.query.IncludeTermMatcher
import com.theoriacodex.domain.tags.evidence
import com.theoriacodex.domain.tags.normalizeMatchToken
import com.theoriacodex.domain.tags.providedTags
import com.theoriacodex.domain.vision.PredictedTagIndex
import com.theoriacodex.domain.vision.saveVisualEvidence
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ln

class CodexSaveRelevance(posts: List<Post>, searchQuery: Query? = null, private val predicted: PredictedTagIndex = PredictedTagIndex.Empty) {
    private val search: Query? = searchQuery
        ?.let { query -> query.withIncludeTermGroups(query.effectiveIncludeTermGroups.filter { group -> group.terms.any { it.value.isNotBlank() } }) }
        ?.takeIf { it.includeTermGroups.isNotEmpty() }
    private val searchTags = search?.includeTags.orEmpty().map(::normalizeMatchToken).toSet()
    private val tags: Map<String, Double> = buildMap {
        for (post in posts) post.matchingTags(predicted).forEach { (token, weight) -> merge(token, weight, ::maxOf) }
        searchTags.forEach(::remove)
    }
    val hasSignals: Boolean = tags.isNotEmpty() || search != null

    fun score(savedPosts: List<Post>, rarity: TagRarity = TagRarity.Uniform): Double {
        val codex = SavedCodex(savedPosts) { it.matchingTags(predicted) }
        val matches = search?.let(::IncludeTermMatcher)?.let { matcher -> codex.matches(matcher.groupCount, matcher::matchedGroups) }
        return score(codex, rarity, matches)
    }

    fun scoreEach(library: SavedLibrary, visual: Map<String, Double>? = null): Map<String, Double> {
        val matches = search?.let(library::groupMatches)
        return library.codices.mapValues { (codexId, codex) ->
            score(codex, library.rarity, matches?.get(codexId), visual?.let { it[codexId] ?: 0.0 })
        }
    }

    private fun score(codex: SavedCodex, rarity: TagRarity, matches: GroupMatches?, visual: Double? = null): Double {
        if (codex.size == 0) return 0.0
        var tagMatches = 0.0
        var tagWeight = 0.0
        tags.forEach { (token, weight) ->
            val weighted = weight * rarity.weight(token)
            tagMatches += weighted * (codex.tagTotals[token] ?: 0.0)
            tagWeight += weighted
        }
        val tagDensity = if (tagWeight == 0.0) 0.0 else tagMatches / (codex.size + SMALL_CODEX_POSTS) / tagWeight
        val looks = visual?.let { (tagDensity + VISUAL_WEIGHT * it).coerceAtMost(maxOf(tagDensity, MAX_UNSEARCHED_SCORE)) } ?: tagDensity
        if (matches == null) return looks
        return WHOLE_QUERY_WEIGHT * matches.wholeQuery / codex.size +
            SEARCH_GROUP_WEIGHT * matches.groups / codex.size / matches.groupCount +
            INCIDENTAL_TAG_WEIGHT * looks
    }
}

class SavedLibrary(postsByCodex: Map<String, List<Post>>, val predicted: PredictedTagIndex = PredictedTagIndex.Empty) {
    internal val codices: Map<String, SavedCodex>
    val rarity: TagRarity
    val codexIds: Set<String> get() = codices.keys

    init {
        val tags: Map<PostId, Map<String, Double>> = postsByCodex.values.flatten().distinctBy(Post::id)
            .associate { it.id to it.matchingTags(predicted) }
        rarity = TagRarity.ofTags(tags.values)
        codices = postsByCodex.mapValues { (_, saved) -> SavedCodex(saved) { tags.getValue(it.id) } }
    }

    private val posts by lazy { codices.values.flatMap(SavedCodex::posts).distinctBy(Post::id) }
    private val matchesByQuery = ConcurrentHashMap<Query, Lazy<Map<String, GroupMatches>>>()

    internal fun groupMatches(query: Query): Map<String, GroupMatches> = matchesByQuery.getOrPut(query) {
        lazy {
            val matcher = IncludeTermMatcher(query)
            val matched = posts.associate { it.id to matcher.matchedGroups(it) }
            codices.mapValues { (_, codex) -> codex.matches(matcher.groupCount) { matched.getValue(it.id) } }
        }
    }.value
}

internal class SavedCodex(savedPosts: List<Post>, tagsOf: (Post) -> Map<String, Double>) {
    val posts = savedPosts.distinctBy(Post::id)
    val size: Int = posts.size
    val tagTotals: Map<String, Double> = HashMap<String, Double>().apply {
        posts.forEach { post -> tagsOf(post).forEach { (token, weight) -> merge(token, weight, Double::plus) } }
    }

    fun matches(groupCount: Int, matchedGroups: (Post) -> Int): GroupMatches {
        var wholeQuery = 0
        var groups = 0
        for (post in posts) {
            val matched = matchedGroups(post)
            if (matched == groupCount) wholeQuery++
            groups += matched
        }
        return GroupMatches(wholeQuery, groups, groupCount)
    }
}

internal class GroupMatches(val wholeQuery: Int, val groups: Int, val groupCount: Int)

private const val WHOLE_QUERY_WEIGHT = 0.75
private const val SEARCH_GROUP_WEIGHT = 0.20
private const val INCIDENTAL_TAG_WEIGHT = 0.05

private const val SMALL_CODEX_POSTS = 3

private const val VISUAL_WEIGHT = 0.3
private const val MAX_UNSEARCHED_SCORE = 0.99

fun codexVisualEvidence(best: Map<String, List<Float>>): Map<String, Double>? =
    best.takeIf { it.isNotEmpty() }?.mapValues { (_, likeness) -> saveVisualEvidence(likeness) }

class TagRarity private constructor(private val posts: Int, private val postsByTag: Map<String, Int>) {
    fun weight(token: String): Double = if (posts == 0) 1.0 else ln((posts + 1.0) / ((postsByTag[token] ?: 0) + 1.0))

    companion object {
        val Uniform = TagRarity(0, emptyMap())

        fun of(library: Collection<Post>, predicted: PredictedTagIndex = PredictedTagIndex.Empty): TagRarity =
            ofTags(library.distinctBy(Post::id).map { it.matchingTags(predicted) })

        internal fun ofTags(tagsByPost: Collection<Map<String, Double>>): TagRarity =
            TagRarity(tagsByPost.size, tagsByPost.flatMap { it.keys }.groupingBy { it }.eachCount())
    }
}

private fun Post.matchingTags(predicted: PredictedTagIndex): Map<String, Double> {
    val provided = providedTags(this).map(::normalizeMatchToken).filter(String::isNotBlank).associateWith { 1.0 }
    return predicted.evidence(id) + provided
}
