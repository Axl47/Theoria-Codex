package com.theoriacodex.app.creator

import com.theoriacodex.app.related.RelatedPostsLoading
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.model.AccountFeed
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

class FakeCreatorRouteEngine : CreatorRouteEngine {
    val openedCreators = mutableListOf<CreatorProfile>()
    val pageTokens = mutableListOf<String>()
    var openResults: List<Post> = emptyList()
    var openCanLoadMore = false
    var openError: String? = null
    var pageResults: List<Post> = emptyList()
    var pageError: String? = null
    var capabilityAvailable = true
    var supportedSources: Set<SourceKey>? = null
    var firstOpenStarted: CompletableDeferred<Unit>? = null
    var firstOpenRelease: CompletableDeferred<Unit>? = null
    var firstOpenResults: List<Post> = emptyList()

    override fun supports(creator: CreatorProfile): Boolean =
        capabilityAvailable && supportedSources?.contains(creator.source) != false

    override suspend fun load(creator: CreatorProfile, feed: AccountFeed, pageToken: String?): Page<Post> {
        if (pageToken != null) {
            pageTokens += pageToken
            pageError?.let { error(it) }
            return Page(pageResults, null)
        }
        openedCreators += creator
        openError?.let { error(it) }
        val started = firstOpenStarted
        val release = firstOpenRelease
        if (openedCreators.size == 1 && started != null && release != null) {
            withContext(NonCancellable) {
                started.complete(Unit)
                release.await()
            }
            return Page(firstOpenResults, null)
        }
        return Page(openResults, if (openCanLoadMore) "next" else null)
    }

    var seen: Set<String>? = null
    var seenGate: CompletableDeferred<Unit>? = null

    override suspend fun seenMarkKeys(members: List<CreatorProfile>): Set<String>? {
        seenGate?.await()
        return seen?.toSet()
    }

    override suspend fun resolvePost(postId: PostId): Post? = null
}

class CreatorRelatedLoader(private val results: suspend () -> List<Post>) : RelatedPostsLoading {
    val requests = mutableListOf<PostId>()
    override fun supports(source: SourceKey): Boolean = source == SourceKey.PIXIV
    override suspend fun load(seed: Post): List<Post> {
        requests += seed.id
        return results()
    }
}
