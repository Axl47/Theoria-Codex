package com.theoriacodex.app.codex

import com.theoriacodex.app.media.AnimatedDurationRange
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.search.filterSearchResults
import com.theoriacodex.app.search.matchesAnimatedFilter
import com.theoriacodex.domain.model.CodexLanguageFilter
import com.theoriacodex.domain.model.FeedCards
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.sourceTagKey

data class CodexCollectionFilters(
    val animatedOnly: Boolean = false,
    val animatedDurationRange: AnimatedDurationRange = AnimatedDurationRange.Full,
    val source: SourceKey? = null,
    val language: CodexLanguageFilter = CodexLanguageFilter.ANY,
    val fullColorOnly: Boolean = false,
) {
    val isActive: Boolean
        get() = animatedOnly || !animatedDurationRange.isFullRange || source != null ||
            language != CodexLanguageFilter.ANY || fullColorOnly
}

fun filterCodexCollectionPosts(
    posts: List<Post>,
    filters: CodexCollectionFilters,
    knownDurationMsByPostId: Map<PostId, Long> = emptyMap(),
): List<Post> {
    if (!filters.isActive) return posts
    return filterSearchResults(
        results = posts,
        filters = SearchVisibilityFilters(
            animatedOnly = filters.animatedOnly,
            animatedDurationRange = filters.animatedDurationRange,
        ),
        likedPostIds = emptySet(),
        savedPostIds = emptySet(),
        knownDurationMsByPostId = knownDurationMsByPostId,
    ).filter { post -> matchesTraits(post, filters) }
}

fun FeedCards.under(filters: CodexCollectionFilters): List<Post> = if (!filters.isActive) posts else preferring { post ->
    matchesTraits(post, filters) && filters.animatedDurationRange.mayHold(post) &&
        (!filters.animatedOnly || matchesAnimatedFilter(post))
}

private fun matchesTraits(post: Post, filters: CodexCollectionFilters): Boolean =
    (filters.source == null || post.id.source == filters.source) &&
        matchesLanguage(post, filters.language) &&
        (!filters.fullColorOnly || post.hasTag(FULL_COLOR_TAG))

fun supportsCodexLanguageFilter(posts: List<Post>): Boolean = posts.any(Post::hasLanguage)

fun supportsCodexFullColorFilter(posts: List<Post>): Boolean = posts.any { it.hasTag(FULL_COLOR_TAG) }

private fun Post.hasLanguage(): Boolean =
    taxonomy.any { term -> term.facet == SearchFacet.LANGUAGE } || hasAnyTag(CODEX_LANGUAGE_TAGS)

private fun matchesLanguage(post: Post, language: CodexLanguageFilter): Boolean {
    val tag = language.tag ?: return true
    val target = sourceTagKey(post.id.source, tag)
    return post.taxonomy.any { term ->
        term.facet == SearchFacet.LANGUAGE && sourceTagKey(post.id.source, term.value) == target
    } || post.canonicalTags.any { value -> sourceTagKey(post.id.source, value) == target }
}

private fun Post.hasTag(tag: String): Boolean = hasAnyTag(listOf(tag))

private fun Post.hasAnyTag(tags: List<String>): Boolean {
    val targets = tags.mapTo(HashSet()) { sourceTagKey(id.source, it) }
    return taxonomy.any { term -> sourceTagKey(id.source, term.value) in targets } ||
        canonicalTags.any { value -> sourceTagKey(id.source, value) in targets }
}

private val CODEX_LANGUAGE_TAGS = CodexLanguageFilter.entries.mapNotNull(CodexLanguageFilter::tag)
private const val FULL_COLOR_TAG = "full color"
