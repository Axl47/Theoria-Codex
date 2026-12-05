package com.theoriacodex.app.codex

import com.theoriacodex.app.tags.TagCount
import com.theoriacodex.app.tags.normalizedTagFilterText
import com.theoriacodex.app.tags.postActionTerms
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.tags.normalizeMatchToken
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import com.theoriacodex.domain.vision.PredictedTagUse
import com.theoriacodex.domain.vision.tokens
import java.util.IdentityHashMap

internal class CodexSourceTags(val posts: List<Post>) {
    internal val keys = TagKeys()
    internal val idsByPost = IdentityHashMap<Post, IntArray>(posts.size)

    init {
        posts.forEach { post -> if (post !in idsByPost) idsByPost[post] = keys.idsOf(sourceTagLabels(post)) }
    }
}

internal class CodexTagIndex(val source: CodexSourceTags, private val predicted: PredictedTagIndex = PredictedTagIndex.Empty) {
    private val dictionary = source.keys.copy()
    private val predictedIds: Map<PostId, IntArray> = buildMap {
        source.posts.forEach { post ->
            if (post.id !in this) predicted[post.id]?.let { put(post.id, dictionary.idsOf(predictedTagLabels(it))) }
        }
    }

    val tags: List<TagCount> = ranked(counted = 1..Int.MAX_VALUE) { post -> merged(post) }

    val chipTags: List<TagCount> = ranked(counted = 1 until source.posts.size) { post -> source.idsByPost.getValue(post) }

    fun label(key: String): String = dictionary.id(key)?.let(dictionary::label) ?: key

    fun missing(selected: Collection<String>): List<TagCount> {
        val from = source.posts.firstOrNull() ?: return emptyList()
        return selected.filter { dictionary.id(it) == null }.map { key -> TagCount(key, key, 0, from) }
    }

    fun normalizedLabel(tag: TagCount): String = dictionary.id(tag.key)?.let(dictionary::normalizedLabel) ?: tag.tag.normalizedTagFilterText()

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

    private fun merged(post: Post): IntArray {
        val sourceIds = source.idsByPost.getValue(post)
        val predictedIds = predictedIds[post.id] ?: return sourceIds
        return (sourceIds + predictedIds).distinct().toIntArray()
    }

    private fun ranked(counted: IntRange, idsOf: (Post) -> IntArray): List<TagCount> {
        val counts = IntArray(dictionary.size)
        val firstPost = arrayOfNulls<Post>(dictionary.size)
        source.posts.forEach { post ->
            idsOf(post).forEach { id ->
                counts[id]++
                if (firstPost[id] == null) firstPost[id] = post
            }
        }
        return (0 until dictionary.size)
            .filter { id -> counts[id] in counted }
            .map { id -> TagCount(dictionary.label(id), dictionary.key(id), counts[id], checkNotNull(firstPost[id])) }
            .sortedWith(compareByDescending<TagCount> { it.count }.thenBy { it.tag.lowercase() })
    }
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

    fun normalizedLabel(id: Int): String = entries[id].normalizedLabel

    fun idsOf(labels: List<Pair<String, String>>): IntArray {
        val found = IntArray(labels.size)
        var count = 0
        labels.forEach { (key, label) ->
            val id = ids.getOrPut(key) { entries.size.also { entries += Entry(key, label, label.normalizedTagFilterText()) } }
            found[count++] = id
        }
        return found.copyOf(count).distinct().sorted().toIntArray()
    }

    fun copy(): TagKeys = TagKeys(HashMap(ids), ArrayList(entries))

    class Entry(val key: String, val label: String, val normalizedLabel: String)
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
