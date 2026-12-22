package com.theoriacodex.app.codex

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SearchTagType
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.tags.CREATOR_KEY_PREFIX
import com.theoriacodex.domain.tags.libraryEvidence
import com.theoriacodex.domain.tags.libraryPictureEvidence
import com.theoriacodex.domain.tags.matchIdentity
import com.theoriacodex.domain.tags.normalizeMatchToken
import com.theoriacodex.domain.tags.postTagTerms
import com.theoriacodex.domain.vision.PredictedTagIndex
import java.util.IdentityHashMap

internal data class CodexTag(val tag: String, val key: String, val count: Int)

internal class CodexSourceTags(
    val posts: List<Post>,
    val aliases: List<List<CreatorProfile>> = emptyList(),
    previous: CodexSourceTags? = null,
) {
    internal val keys: TagKeys = previous?.takeIf { it.aliases == aliases }?.keys?.copy() ?: TagKeys()
    internal val idsByPost: IdentityHashMap<Post, IntArray> = IdentityHashMap(posts.size)
    internal val counts: IntArray

    init {
        val reused: IdentityHashMap<Post, IntArray>? = previous?.takeIf { it.aliases == aliases }?.idsByPost
        posts.forEach { post ->
            if (post !in idsByPost) idsByPost[post] = reused?.get(post) ?: keys.idsOf(libraryEvidence(post, aliases::creatorKey))
        }
        counts = IntArray(keys.size)
        posts.forEach { post -> idsByPost.getValue(post).forEach { id -> counts[id]++ } }
    }

    internal val repeated: Set<Int> = repeatedCreatorNames()

    val chipTags: List<CodexTag> = keys.ranked(counts, counted = 1 until posts.size, repeated)

    private fun repeatedCreatorNames(): Set<Int> {
        val tagOfCreator = (0 until keys.size).filter { counts[it] > 0 }.mapNotNull { id -> keys.artistTagOf(id)?.let { id to it } }.toMap()
        if (tagOfCreator.isEmpty()) return emptySet()
        val tagIds = IntArray(keys.size) { tagOfCreator[it] ?: -1 }
        val together = IntArray(keys.size)
        posts.forEach { post ->
            val ids = idsByPost.getValue(post)
            ids.forEach { id -> if (tagIds[id] >= 0 && ids.holds(tagIds[id])) together[id]++ }
        }
        val covered = tagOfCreator.entries.filter { (creator, tag) -> together[creator] == minOf(counts[creator], counts[tag]) }
        val ambiguous = tagsOfSeveralTypes(covered.filter { (creator, tag) -> counts[creator] != counts[tag] }.mapTo(HashSet()) { it.value })
        return covered.filter { it.value !in ambiguous }
            .mapTo(HashSet()) { (creator, tag) -> if (counts[creator] > counts[tag]) tag else creator }
    }

    private fun tagsOfSeveralTypes(tags: Set<Int>): Set<Int> {
        val types = HashMap<Int, MutableSet<SearchTagType>>()
        val wanted = BooleanArray(keys.size) { it in tags }
        posts.forEach { post ->
            val held = idsByPost.getValue(post).filter(wanted::get).ifEmpty { return@forEach }
            val typed = post.taxonomy.map { it.toSearchTerm() }.filterNot(SearchTerm::isGeneralTag)
            val identities = (if (typed.isEmpty()) emptyList() else postTagTerms(post)).map { matchIdentity(post.id.source, it) }
            held.forEach { tag ->
                val found = types.getOrPut(tag, ::HashSet)
                if (typed.isEmpty()) found += SearchTagType.General
                else identities.filter { it.token == keys.key(tag) }.mapTo(found) { it.type }
            }
        }
        return types.filterValues { it.size > 1 }.keys
    }

    fun covers(other: List<Post>): Boolean = other.size == posts.size && other.all { it in idsByPost }
}

internal class CodexTagIndex(val source: CodexSourceTags, private val predicted: PredictedTagIndex = PredictedTagIndex.Empty) {
    private val dictionary = source.keys.copy()
    private val predictedIds: Map<PostId, IntArray> = buildMap {
        source.posts.forEach { post ->
            if (post.id !in this) predicted[post.id]?.let { put(post.id, dictionary.idsOf(libraryPictureEvidence(it))) }
        }
    }

    private val counts: IntArray = source.counts.copyOf(dictionary.size).also { counts ->
        source.posts.forEach { post ->
            val sourceIds = source.idsByPost.getValue(post)
            predictedIds[post.id]?.forEach { id -> if (!sourceIds.holds(id)) counts[id]++ }
        }
    }

    val tags: List<CodexTag> = dictionary.ranked(counts, counted = 1..Int.MAX_VALUE, source.repeated)

    val chipTags: List<CodexTag> get() = source.chipTags

    fun label(key: String): String = dictionary.id(key)?.let(dictionary::label) ?: key

    fun missing(selected: Collection<String>): List<CodexTag> {
        val listed = tags.mapTo(HashSet(), CodexTag::key)
        return selected.distinct().filter { it !in listed }.map { key -> CodexTag(label(key), key, dictionary.id(key)?.let(counts::get) ?: 0) }
    }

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
        (libraryEvidence(post, source.aliases::creatorKey) + predicted[post.id]?.let(::libraryPictureEvidence).orEmpty()).mapTo(HashSet()) { it.first }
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

    fun artistTagOf(id: Int): Int? {
        val profileId = key(id).takeIf { it.startsWith(CREATOR_KEY_PREFIX) }?.removePrefix(CREATOR_KEY_PREFIX)?.substringAfter(':') ?: return null
        val name = normalizeMatchToken(label(id))
        return ids[name].takeIf { normalizeMatchToken(profileId) == name }
    }

    fun ranked(counts: IntArray, counted: IntRange, hidden: Set<Int>): List<CodexTag> = (0 until size)
        .filter { id -> counts[id] in counted && id !in hidden }
        .map { id -> CodexTag(label(id), key(id), counts[id]) }
        .sortedWith(compareByDescending<CodexTag> { it.count }.thenBy { it.tag.lowercase() })

    fun copy(): TagKeys = TagKeys(HashMap(ids), ArrayList(entries))

    class Entry(val key: String, val label: String)
}

private fun IntArray.holds(id: Int): Boolean = binarySearch(id) >= 0

const val CODEX_TAG_CHIP_LIMIT = 12
