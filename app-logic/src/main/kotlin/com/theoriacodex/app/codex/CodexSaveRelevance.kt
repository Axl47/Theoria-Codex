package com.theoriacodex.app.codex

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.query.matchesIncludeTermGroups
import com.theoriacodex.domain.tags.evidence
import com.theoriacodex.domain.tags.normalizeMatchToken
import com.theoriacodex.domain.tags.providedTags
import com.theoriacodex.domain.vision.PredictedTagIndex
import com.theoriacodex.domain.vision.saveVisualEvidence
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ln

class CodexSaveRelevance(posts: List<Post>, searchQuery: Query? = null, private val predicted: PredictedTagIndex = PredictedTagIndex.Empty) {
    private val groupQueries = searchQuery?.effectiveIncludeTermGroups.orEmpty()
        .filter { group -> group.terms.any { it.value.isNotBlank() } }
        .map { group -> requireNotNull(searchQuery).copy(includeTermGroups = listOf(group)) }
    private val searchTags = groupQueries.flatMap { it.includeTags }.map(::normalizeMatchToken).toSet()
    private val tags: Map<String, Double> = buildMap {
        for (post in posts) post.matchingTags(predicted).forEach { (token, weight) -> merge(token, weight, ::maxOf) }
        searchTags.forEach(::remove)
    }
    val hasSignals: Boolean = tags.isNotEmpty() || groupQueries.isNotEmpty()

    fun score(savedPosts: List<Post>, rarity: TagRarity = TagRarity.Uniform): Double =
        score(SavedCodex(savedPosts) { it.matchingTags(predicted) }, rarity)

    fun scoreEach(library: SavedLibrary, visual: Map<String, Double>? = null): Map<String, Double> =
        library.codices.mapValues { (codexId, codex) -> score(codex, library.rarity, visual?.let { it[codexId] ?: 0.0 }) }

    private fun score(codex: SavedCodex, rarity: TagRarity, visual: Double? = null): Double {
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
        if (groupQueries.isEmpty()) return looks
        val matches = codex.matches(groupQueries)
        return WHOLE_QUERY_WEIGHT * matches.wholeQuery / codex.size +
            SEARCH_GROUP_WEIGHT * matches.groups / codex.size / groupQueries.size +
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
}

internal class SavedCodex(savedPosts: List<Post>, tagsOf: (Post) -> Map<String, Double>) {
    private val posts = savedPosts.distinctBy(Post::id)
    private val matchesByQuery = ConcurrentHashMap<List<Query>, Lazy<GroupMatches>>()
    val size: Int = posts.size
    val tagTotals: Map<String, Double> = HashMap<String, Double>().apply {
        posts.forEach { post -> tagsOf(post).forEach { (token, weight) -> merge(token, weight, Double::plus) } }
    }

    fun matches(groupQueries: List<Query>): GroupMatches = matchesByQuery.getOrPut(groupQueries) {
        lazy {
            var wholeQuery = 0
            var groups = 0
            for (post in posts) {
                val matched = groupQueries.count { post.matchesIncludeTermGroups(it) }
                if (matched == groupQueries.size) wholeQuery++
                groups += matched
            }
            GroupMatches(wholeQuery, groups)
        }
    }.value
}

internal class GroupMatches(val wholeQuery: Int, val groups: Int)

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
