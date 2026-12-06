package com.theoriacodex.app.codex

import com.theoriacodex.app.tags.postActionTerms
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.tags.normalizeMatchToken
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import com.theoriacodex.domain.vision.PredictedTagUse
import com.theoriacodex.domain.vision.tokens
import java.util.IdentityHashMap

internal data class CodexTag(val tag: String, val key: String, val count: Int)

internal class CodexSourceTags(val posts: List<Post>) {
    internal val keys = TagKeys()
    internal val idsByPost = IdentityHashMap<Post, IntArray>(posts.size)
    internal val counts: IntArray

    init {
        posts.forEach { post -> if (post !in idsByPost) idsByPost[post] = keys.idsOf(sourceTagLabels(post)) }
        counts = IntArray(keys.size)
        posts.forEach { post -> idsByPost.getValue(post).forEach { id -> counts[id]++ } }
    }

    val chipTags: List<CodexTag> = keys.ranked(counts, counted = 1 until posts.size)

    fun covers(other: List<Post>): Boolean = other.size == posts.size && other.all { it in idsByPost }
}

internal class CodexTagIndex(val source: CodexSourceTags, private val predicted: PredictedTagIndex = PredictedTagIndex.Empty) {
    private val dictionary = source.keys.copy()
    private val predictedIds: Map<PostId, IntArray> = buildMap {
        source.posts.forEach { post ->
            if (post.id !in this) predicted[post.id]?.let { put(post.id, dictionary.idsOf(predictedTagLabels(it))) }
        }
    }

    val tags: List<CodexTag> = run {
        val counts = source.counts.copyOf(dictionary.size)
        source.posts.forEach { post ->
            val sourceIds = source.idsByPost.getValue(post)
            predictedIds[post.id]?.forEach { id -> if (!sourceIds.holds(id)) counts[id]++ }
        }
        dictionary.ranked(counts, counted = 1..Int.MAX_VALUE)
    }

    val chipTags: List<CodexTag> get() = source.chipTags

    fun label(key: String): String = dictionary.id(key)?.let(dictionary::label) ?: key

    fun missing(selected: Collection<String>): List<CodexTag> =
        selected.distinct().filter { dictionary.id(it) == null }.map { key -> CodexTag(key, key, 0) }

    fun filter(candidates: List<Post>, selected: Collection<String>): List<Post> {
        if (selected.isEmpty()) return candidates
        val wanted = selected.map(dictionary::id)
        return candidates.filter { post ->
            val sourceIds = source.idsByPost[post]
            if (sourceIds == null) {
                keysOf(post).containsAll(selected)
            } else {
                val predictedIds = predictedIds[post.id]
                wanted.all { id -> id != null && (sourceIds.holds(id) || predictedIds?.holds(id) == true) }
            }
        }
    }

    private fun keysOf(post: Post): Set<String> =
        (sourceTagLabels(post) + predicted[post.id]?.let(::predictedTagLabels).orEmpty()).mapTo(HashSet()) { it.first }
}

internal class TagKeys private constructor(
    private val ids: HashMap<String, Int>,
    private val entries: ArrayList<Entry>,
) {
    constructor() : this(HashMap(), ArrayList())

    val size: Int get() = entries.size

    fun id(key: String): Int? = ids[key]

    fun key(id: Int): String = entries[id].key

    fun label(id: Int): String = entries[id].label

    fun idsOf(labels: List<Pair<String, String>>): IntArray {
        val found = IntArray(labels.size)
        labels.forEachIndexed { index, (key, label) ->
            found[index] = ids.getOrPut(key) { entries.size.also { entries += Entry(key, label) } }
        }
        found.sort()
        var distinct = 0
        found.forEach { id -> if (distinct == 0 || found[distinct - 1] != id) found[distinct++] = id }
        return found.copyOf(distinct)
    }

    fun ranked(counts: IntArray, counted: IntRange): List<CodexTag> = (0 until size)
        .filter { id -> counts[id] in counted }
        .map { id -> CodexTag(label(id), key(id), counts[id]) }
        .sortedWith(compareByDescending<CodexTag> { it.count }.thenBy { it.tag.lowercase() })

    fun copy(): TagKeys = TagKeys(HashMap(ids), ArrayList(entries))

    class Entry(val key: String, val label: String)
}

private fun IntArray.holds(id: Int): Boolean = binarySearch(id) >= 0

private fun sourceTagLabels(post: Post): List<Pair<String, String>> = buildList {
    postActionTerms(post).forEach { term -> if (!term.value.startsWith("-")) add(term.value) }
    post.taxonomy.forEach { term -> if (!term.value.trim().startsWith("-")) term.translation?.let(::add) }
    post.creatorProfiles.forEach { creator -> add(creator.displayName) }
    if (post.creatorProfiles.isEmpty()) post.authorName?.let(::add)
}.mapNotNull { label -> normalizeMatchToken(label).takeIf(String::isNotBlank)?.let { it to label.trim() } }

private fun predictedTagLabels(tags: List<PredictedTag>): List<Pair<String, String>> =
    tags.tokens(PredictedTagUse.EVIDENCE).keys.filter(String::isNotBlank).map { it to it }

const val CODEX_TAG_CHIP_LIMIT = 12
