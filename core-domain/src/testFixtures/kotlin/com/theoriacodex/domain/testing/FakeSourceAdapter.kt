package com.theoriacodex.domain.testing

import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.SourceCapabilities
import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import java.util.concurrent.CopyOnWriteArrayList

val fakeCapabilities = SourceCapabilities(
    supportsSortNewest = true,
    supportsSortPopular = true,
    supportsSortTop = true,
    supportsSortRandom = true,
    supportsExcludeTagsServerSide = true,
    mediaLinksExpire = false,
    listingOmitsPages = false,
)

data class FakeSearch(val query: Query, val pageToken: String?)

open class FakeSourceAdapter(
    override val sourceKey: SourceKey,
    override val capabilities: SourceCapabilities = fakeCapabilities,
    var onSearch: suspend (Query, String?) -> Page<Post> = { _, _ -> Page(emptyList(), null) },
    var onTrending: suspend (Int) -> List<TagSuggestion> = { emptyList() },
    var onAutocomplete: suspend (String, Int) -> List<TagSuggestion> = { _, _ -> emptyList() },
    var onResolve: suspend (PostId) -> Post? = { null },
) : SourceAdapter {
    val searches: MutableList<FakeSearch> = CopyOnWriteArrayList()
    val trendingLimits: MutableList<Int> = CopyOnWriteArrayList()
    val autocompletes: MutableList<String> = CopyOnWriteArrayList()
    val resolvedIds: MutableList<PostId> = CopyOnWriteArrayList()

    override suspend fun search(query: Query, pageToken: String?): Page<Post> {
        searches += FakeSearch(query, pageToken)
        return onSearch(query, pageToken)
    }

    override suspend fun trendingTags(limit: Int): List<TagSuggestion> {
        trendingLimits += limit
        return onTrending(limit)
    }

    override suspend fun autocompleteTags(prefix: String, limit: Int): List<TagSuggestion> {
        autocompletes += prefix
        return onAutocomplete(prefix, limit)
    }

    override suspend fun resolvePost(id: PostId): Post? {
        resolvedIds += id
        return onResolve(id)
    }
}
