package com.theoriacodex.app.tags

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SearchTerm

data class TagCount(val tag: String, val count: Int, val from: Post)

fun topTags(
    posts: List<Post>,
    limit: Int,
    counted: IntRange,
    includeTerm: (SearchTerm) -> Boolean,
): List<TagCount> {
    val counts = linkedMapOf<String, TagCount>()
    posts.forEach { post ->
        postActionTerms(post).filter(includeTerm).map(SearchTerm::value).filter(String::isNotBlank).distinct().forEach { tag ->
            counts[tag] = counts[tag]?.let { it.copy(count = it.count + 1) } ?: TagCount(tag, 1, post)
        }
    }
    return counts.values
        .filter { it.count in counted }
        .sortedByDescending(TagCount::count)
        .take(limit)
}
