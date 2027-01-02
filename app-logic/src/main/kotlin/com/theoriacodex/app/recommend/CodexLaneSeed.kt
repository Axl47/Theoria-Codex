package com.theoriacodex.app.recommend

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.isFileTag
import com.theoriacodex.domain.tags.isImageTextTag
import com.theoriacodex.domain.tags.normalizeMatchToken

data class CodexLaneTag(val source: SourceKey, val tags: List<String>) {
    constructor(source: SourceKey, tag: String) : this(source, listOf(tag))
}

data class CodexLaneSeed(val profileId: String, val codexId: String, val name: String, val lanes: List<CodexLaneTag>)

fun codexLaneSeed(
    profileId: String,
    codexId: String,
    name: String,
    posts: List<Post>,
    enabledSources: Collection<SourceKey>,
    selectedSources: Set<SourceKey>,
): CodexLaneSeed? {
    val allowed = enabledSources.filter { selectedSources.isEmpty() || it in selectedSources }
    val bySource = posts.distinctBy(Post::id).groupBy { it.id.source }
    val lanes = allowed.mapNotNull { source ->
        val sourcePosts = bySource[source] ?: return@mapNotNull null
        val tags = rankedTags(sourcePosts).take(TAGS_PER_SOURCE)
        if (tags.isEmpty()) null else source to (sourcePosts.size to tags)
    }.sortedByDescending { (_, found) -> found.first }.take(SOURCE_LIMIT)
    val chosen = lanes.flatMap { (source, found) -> found.second.map { CodexLaneTag(source, it) } }
    return if (chosen.isEmpty()) null else CodexLaneSeed(profileId, codexId, name, chosen)
}

private fun rankedTags(posts: List<Post>): List<String> {
    val spelling = LinkedHashMap<String, String>()
    val counts = HashMap<String, Int>()
    posts.forEach { post ->
        trainingTagsFor(post).distinctBy(::normalizeMatchToken).forEach { tag ->
            val token = normalizeMatchToken(tag)
            spelling.putIfAbsent(token, tag)
            counts.merge(token, 1, Int::plus)
        }
    }
    return spelling.keys
        .filterNot { token -> token.isBlank() || isFileTag(token) || isImageTextTag(token) }
        .sortedByDescending { counts.getValue(it) }
        .map { spelling.getValue(it) }
}

private const val SOURCE_LIMIT = 2
private const val TAGS_PER_SOURCE = 2
