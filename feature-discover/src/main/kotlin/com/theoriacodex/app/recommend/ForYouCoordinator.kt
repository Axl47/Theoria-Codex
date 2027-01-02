package com.theoriacodex.app.recommend

import com.theoriacodex.app.feed.FeedCursor
import com.theoriacodex.app.feed.nextPage
import com.theoriacodex.app.post.FileMirrorIndex
import com.theoriacodex.app.search.NoOpTagSuggestionStore
import com.theoriacodex.app.search.TagCountCoordinator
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
import com.theoriacodex.domain.model.foldedByFile
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.UnifiedSearchResult
import kotlin.random.Random
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate

class ForYouCoordinator(
    private val registry: SourceAdapterRegistry,
    private val statisticsRepository: StatisticsRepository,
    tagAffinity: suspend (profileId: String) -> TagAffinityInputs,
    tagCounts: TagCountCoordinator,
    tagSuggestionStore: TagSuggestionStore = NoOpTagSuggestionStore,
    computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val postResolutions: PostResolutionFlights = PostResolutionFlights(),
    private val fileMirrors: FileMirrorIndex = FileMirrorIndex(),
    private val deckStore: FirstPageStore? = null,
    private val deckWritable: (profileId: String) -> Boolean = { true },
    random: () -> Random? = { Random.Default },
    clock: () -> Long = System::currentTimeMillis,
) : ForYouRouteEngine {
    private val pendingCodexSeed = MutableStateFlow<CodexLaneSeed?>(null)
    private val lanes = ForYouLanesLoader(registry, tagSuggestionStore, tagCounts, tagAffinity, computationDispatcher, random, clock)
    private val moods = MoodTags(registry, computationDispatcher)

    override fun availableSources(settings: AppSettings): List<SourceKey> =
        settings.runtime.enabledSources.intersect(registry.availableSources()).inPresentationOrder()

    override val codexSeeds: StateFlow<CodexLaneSeed?> get() = pendingCodexSeed

    fun launchCodexLane(seed: CodexLaneSeed) {
        pendingCodexSeed.value = seed
    }

    override fun takeCodexSeed(profileId: String): CodexLaneSeed? =
        pendingCodexSeed.getAndUpdate { pending -> pending.takeUnless { it?.profileId == profileId } }?.takeIf { it.profileId == profileId }

    override fun readsMoods(source: SourceKey): Boolean = moods.reads(source)

    override suspend fun mood(request: ForYouFeedRequest, sentence: String, without: Set<String>): MoodLookup =
        moods.find(request, sentence, without)

    override suspend fun lanes(request: ForYouFeedRequest): List<ForYouLane> = lanes.load(request)

    override suspend fun loadPage(continuation: FeedCursor, sources: Set<SourceKey>): UnifiedSearchResult =
        registry.unifiedOrchestrator().nextPage(continuation, sources).let { it.copy(items = it.items.foldedByFile().posts) }.also { page ->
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
