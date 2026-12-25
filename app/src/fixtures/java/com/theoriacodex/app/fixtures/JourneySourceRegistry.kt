package com.theoriacodex.app.fixtures

import com.theoriacodex.app.search.keptByMedia
import com.theoriacodex.domain.adapter.CreatorPostsSourceAdapter
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.adapter.RelatedPostsSourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.adapter.SourceCapabilities
import com.theoriacodex.domain.adapter.TagCount
import com.theoriacodex.domain.adapter.TagKind
import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.adapter.TypedTagCountLookupSourceAdapter
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.UnifiedSearchOrchestrator
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred

class JourneySourceRegistry(
    postsBySource: Map<SourceKey, List<Post>>,
    private val pageSize: Int,
    val providerShaped: Map<SourceKey, ProviderShapedSource> = emptyMap(),
    private val annotateListing: suspend (List<Post>) -> List<Post> = { it },
) : SourceAdapterRegistry {
    data class Request(val source: SourceKey, val query: Query, val pageToken: String?)
    val requests = CopyOnWriteArrayList<Request>()
    @Volatile var failingSources: Set<SourceKey> = emptySet()
    @Volatile var creatorPostsGate: CompletableDeferred<Unit>? = null
    @Volatile var resolveGate: CompletableDeferred<Unit>? = null
    @Volatile var wordCounts: Map<String, Int> = emptyMap()
    val resolveRequests = CopyOnWriteArrayList<PostId>()
    private val adapters: Map<SourceKey, SourceAdapter> = postsBySource.mapValues { (source, posts) ->
        providerShaped[source]?.adapter(source) ?: FixtureAdapter(source, posts)
    }
    override fun availableSources() = adapters.keys
    override fun adapterFor(sourceKey: SourceKey): SourceAdapter? = adapters[sourceKey]
    override fun unifiedOrchestrator() =
        UnifiedSearchOrchestrator(adapters, annotateListing = annotateListing, keptByMedia = List<Post>::keptByMedia)

    private inner class FixtureAdapter(override val sourceKey: SourceKey, private val posts: List<Post>) :
        SourceAdapter, CreatorPostsSourceAdapter, RelatedPostsSourceAdapter, TypedTagCountLookupSourceAdapter {
        override val capabilities = SourceCapabilities(
            true, true, true, true, true,
            mediaLinksExpire = sourceKey != SourceKey.PIXIV && sourceKey != SourceKey.NHENTAI,
            listingOmitsPages = sourceKey == SourceKey.NHENTAI || sourceKey == SourceKey.HITOMI,
            supportsGroupedIncludeTagsServerSide = true,
        )
        override suspend fun search(query: Query, pageToken: String?): Page<Post> {
            requests += Request(sourceKey, query, pageToken)
            failIfAsked()
            val eligible = posts.filter { post ->
                val tags = post.canonicalTags.toSet()
                query.effectiveIncludeTermGroups.all { group -> group.terms.any { it.value in tags } } &&
                    query.excludeTags.none(tags::contains)
            }
            return page(eligible, pageToken)
        }
        override suspend fun searchCreatorPosts(creator: CreatorProfile, pageToken: String?): Page<Post> {
            creatorPostsGate?.await()
            failIfAsked()
            return page(posts.filter { it.creatorProfile?.uploadsQuery == creator.uploadsQuery }.ifEmpty { posts }, pageToken)
        }
        override suspend fun relatedPosts(seed: PostId, limit: Int) = posts.filterNot { it.id == seed }.take(limit)
        override suspend fun resolvePost(id: PostId): Post? {
            resolveRequests += id
            resolveGate?.await()
            return posts.firstOrNull { it.id == id }
        }
        override suspend fun fetchTagCounts(tags: List<String>) = wordCounts.filterKeys(tags::contains)
        override suspend fun fetchTagCountsWithKinds(tags: List<String>, onCounts: (Map<String, TagCount>) -> Unit) =
            onCounts(fetchTagCounts(tags).mapValues { TagCount(it.value, TagKind.GENERAL) })
        override suspend fun trendingTags(limit: Int) = suggestions().take(limit)
        override suspend fun autocompleteTags(prefix: String, limit: Int) =
            suggestions().filter { it.text.contains(prefix, ignoreCase = true) }.take(limit)
        private fun failIfAsked() {
            if (sourceKey in failingSources) throw IOException("Fixture source unavailable")
        }
        private fun suggestions() = posts.flatMap(Post::canonicalTags).groupingBy { it }.eachCount()
            .map { (tag, count) -> TagSuggestion(tag, "tag", count) }
        private fun page(items: List<Post>, pageToken: String?): Page<Post> {
            val offset = pageToken?.toInt() ?: 0
            val next = (offset + pageSize).takeIf { it < items.size }?.toString()
            return Page(items.drop(offset).take(pageSize), next)
        }
    }
}
