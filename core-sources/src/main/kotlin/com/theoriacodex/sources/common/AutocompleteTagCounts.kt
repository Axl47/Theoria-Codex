package com.theoriacodex.sources.common

import com.theoriacodex.domain.adapter.TagCount
import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.coroutines.mapConcurrent
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.sourceTagKey
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal suspend fun autocompleteTagCounts(
    source: SourceKey,
    tags: List<String>,
    onCounts: (Map<String, Int>) -> Unit = {},
    autocomplete: suspend (String, Int) -> List<TagSuggestion>,
): Map<String, Int> {
    val counts = linkedMapOf<String, Int>()
    countTagsOneByOne(source, tags, { found -> found.mapValues { it.value.count }.let { counts += it; onCounts(it) } }) { tag ->
        autocompleteTagCount(source, tag, autocomplete)
    }
    return counts
}

internal suspend fun autocompleteTagCount(
    source: SourceKey,
    tag: String,
    autocomplete: suspend (String, Int) -> List<TagSuggestion>,
): TagCount? = autocomplete(tag, 30).firstOrNull { sourceTagKey(source, it.text) == sourceTagKey(source, tag) }
    ?.count?.takeIf { it >= 0 }?.let { TagCount(it) }

internal suspend fun countTagsOneByOne(
    source: SourceKey,
    tags: List<String>,
    onCounts: (Map<String, TagCount>) -> Unit,
    count: suspend (String) -> TagCount?,
) {
    val publishing = Mutex()
    tags.map(String::trim).filter(String::isNotBlank).distinctBy { sourceTagKey(source, it) }.mapConcurrent(concurrency = 2) { tag ->
        count(tag)?.let { found -> publishing.withLock { onCounts(mapOf(tag to found)) } }
    }
}
