package com.theoriacodex.app.recommend

import com.theoriacodex.app.feed.FeedCursor
import com.theoriacodex.app.feed.nextPage
import com.theoriacodex.app.post.FileMirrorIndex
import com.theoriacodex.app.search.NoOpTagSuggestionStore
import com.theoriacodex.app.search.TagSuggestionStore
import com.theoriacodex.app.source.PostResolutionFlights
import com.theoriacodex.app.source.inPresentationOrder
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.FirstPageStore
import com.theoriacodex.data.repository.StatisticsRepository
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.UnifiedSearchResult
import kotlin.random.Random
import kotlinx.coroutines.CoroutineDispatcher
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers

class ForYouCoordinator(
    private val registry: SourceAdapterRegistry,
    private val statisticsRepository: StatisticsRepository,
    tagAffinity: suspend (profileId: String) -> TagAffinityInputs,
    tagSuggestionStore: TagSuggestionStore = NoOpTagSuggestionStore,
    computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val postResolutions: PostResolutionFlights = PostResolutionFlights(),
    private val fileMirrors: FileMirrorIndex = FileMirrorIndex(),
    private val deckStore: FirstPageStore? = null,
    private val deckWritable: (profileId: String) -> Boolean = { true },
    random: () -> Random? = { Random.Default },
    clock: () -> Long = System::currentTimeMillis,
) : ForYouRouteEngine {
    private val pendingCodexSeed = AtomicReference<CodexLaneSeed?>(null)
    private val lanes = ForYouLanesLoader(registry, tagSuggestionStore, tagAffinity, computationDispatcher, random, clock)

    override fun availableSources(settings: AppSettings): List<SourceKey> =
        settings.runtime.enabledSources.intersect(registry.availableSources()).inPresentationOrder()

    fun launchCodexLane(seed: CodexLaneSeed) = pendingCodexSeed.set(seed)

    override fun takeCodexSeed(profileId: String): CodexLaneSeed? = pendingCodexSeed.getAndSet(null)?.takeIf { it.profileId == profileId }

    override suspend fun lanes(request: ForYouFeedRequest): List<ForYouLane> = lanes.load(request)

    override suspend fun loadPage(continuation: FeedCursor, sources: Set<SourceKey>): UnifiedSearchResult =
        registry.unifiedOrchestrator().nextPage(continuation, sources).also { page ->
            fileMirrors.learn(page.items)
            page.items.forEach { post ->
                runCatchingPreservingCancellation { statisticsRepository.recordPostAvailable(post) }
            }
        }

    override suspend fun resolvePost(postId: PostId): Post? {
        val adapter = registry.adapterFor(postId.source) ?: return null
        return postResolutions.resolve(postId) { adapter.resolvePost(postId) }
    }

    override suspend fun lastDeck(request: ForYouFeedRequest): List<Post> = deckStore?.load(request.deckKey()).orEmpty().also(fileMirrors::learn)

    override suspend fun rememberDeck(request: ForYouFeedRequest, posts: List<Post>) {
        deckStore?.save(request.deckKey(), posts) { deckWritable(request.settings.activeProfileId) }
    }
}
