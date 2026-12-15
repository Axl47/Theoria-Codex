package com.theoriacodex.app.creator

import com.theoriacodex.app.source.ExternalCreatorDeepLink
import com.theoriacodex.app.source.creatorBrowsing
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.withTimeoutOrNull

data class CreatorOpeningOutcome(val creator: CreatorProfile?, val resolvedPost: Post? = null)

class CreatorOpeningWorkflow(private val registry: SourceAdapterRegistry) {
    suspend fun fromPost(post: Post, availableSources: Set<SourceKey>): CreatorOpeningOutcome {
        val sources = registry.creatorBrowsing(availableSources)
        fun profile(post: Post): CreatorProfile? = post.creatorProfiles.firstNotNullOfOrNull {
            browseableCreatorProfile(it, sources)
        } ?: browseableCreatorProfile(post.creatorProfile, sources)
        profile(post)?.let { return CreatorOpeningOutcome(it) }
        if (post.id.source !in sources) return CreatorOpeningOutcome(null)
        val resolved = withTimeoutOrNull(15_000) {
            runCatchingPreservingCancellation { registry.adapterFor(post.id.source)?.resolvePost(post.id) }.getOrNull()
        }
        return CreatorOpeningOutcome(resolved?.let(::profile), resolved)
    }

    suspend fun fromDeepLink(link: ExternalCreatorDeepLink, availableSources: Set<SourceKey>): CreatorProfile? = withTimeoutOrNull(15_000) {
        runCatchingPreservingCancellation {
            registry.creatorBrowsing(availableSources).fromLink(link.source, link.creatorId)
        }.getOrNull()
    }
}
