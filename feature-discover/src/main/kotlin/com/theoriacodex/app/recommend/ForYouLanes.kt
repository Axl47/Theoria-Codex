package com.theoriacodex.app.recommend

import com.theoriacodex.app.feed.FeedCursor
import com.theoriacodex.app.search.TagCountCoordinator
import com.theoriacodex.app.search.TagSuggestionStore
import com.theoriacodex.app.source.inPresentationOrder
import com.theoriacodex.data.repository.ForYouLaneDialKey
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.coroutines.mapConcurrent
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.recommendation.CrossSourceTraining
import com.theoriacodex.domain.tags.isFileTag
import com.theoriacodex.domain.tags.normalizeMatchToken
import kotlin.random.Random
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class ForYouLanesLoader(
    private val registry: SourceAdapterRegistry,
    private val store: TagSuggestionStore,
    private val counts: TagCountCoordinator,
    private val tagAffinity: suspend (profileId: String) -> TagAffinityInputs,
    private val computation: CoroutineDispatcher,
    private val random: () -> Random?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun load(request: ForYouFeedRequest): List<ForYouLane> = withContext(computation) {
        val sources = request.plannedSources.inPresentationOrder()
        val profile = request.settings.activeProfileId
        val blocked = request.blocked()
        val hidden = { source: SourceKey, tags: List<String> -> blocked.hidesSeed(source, tags) }
        val asleep = { seed: LaneSeed -> seed.tags.matchesDial(seed.source, request.snoozed) }
        val codex = codexLanes(request.codex, sources, hidden, request)
        val owned = codex.mapTo(mutableSetOf()) { it.queryKey() }
        val free = { seed: LaneSeed -> seed.key() !in owned }
        val plans = interestSeeds(sources, profile, hidden, request.snoozed)
        val (dozing, interests) = plans.flatMap(SourcePlan::seeds).filter(free).partition(asleep)
        val (dozingTrend, trending) =
            if (interests.isEmpty()) trendingSeeds(sources, hidden, asleep).filter(free).partition(asleep) else Pair(emptyList(), emptyList())
        val awake = interests.ifEmpty { trending }.inTurnBySource().take(LANE_LIMIT)
        val awakeKeys = awake.mapTo(mutableSetOf()) { it.key() }
        val rediscovered = plans.mapNotNull(SourcePlan::faded).filter { free(it.seed) && it.seed.key() !in awakeKeys }
            .maxByOrNull(FadedSeed::strength)?.seed
            ?.takeIf { (source, tags) -> counts.fetch(source, tags)[tags.single()] != 0 }
        codex + (awake + listOfNotNull(rediscovered) + dozing + dozingTrend).distinctBy { it.key() }.map { (source, tags) -> lane(source, tags, request) }
    }

    private suspend fun codexLanes(
        seed: CodexLaneSeed?,
        sources: List<SourceKey>,
        hidden: (SourceKey, List<String>) -> Boolean,
        request: ForYouFeedRequest,
    ): List<ForYouLane> {
        val wanted = seed?.lanes.orEmpty().filter { it.source in sources && !hidden(it.source, it.tags) }
        val providerCounts = if (seed?.mood == true) emptyMap() else wanted.groupBy({ it.source }, { it.tags }).entries.toList()
            .mapConcurrent { (source, tags) -> source to counts.fetch(source, tags.flatten()) }.toMap()
        return wanted.filter { lane -> lane.tags.none { providerCounts[lane.source]?.get(it) == 0 } }
            .map { it.copy(tags = it.tags.take(termBudget(it.source, request.sortMode))) }.distinct()
            .map { lane(it.source, it.tags, request).copy(codexId = seed?.codexId, codexName = seed?.name) }
    }

    private fun termBudget(source: SourceKey, sort: SortMode): Int =
        registry.adapterFor(source)?.capabilities?.searchTermLimit?.budgetFor(sort) ?: Int.MAX_VALUE

    private suspend fun interestSeeds(
        sources: List<SourceKey>,
        profile: String,
        hidden: (SourceKey, List<String>) -> Boolean,
        snoozed: Set<ForYouLaneDialKey>,
    ): List<SourcePlan> {
        val affinity = tagAffinity(profile).agedTo(clock())
        if (affinity.liked.isEmpty() && affinity.keptBySource.isEmpty() && affinity.explicit.isEmpty()) return emptyList()
        val training = crossSourceTraining(affinity.liked, store)
        return sources.mapConcurrent { source -> availableInterests(source, training, affinity, snoozed, hidden) }
    }

    private suspend fun availableInterests(
        source: SourceKey,
        training: CrossSourceTraining,
        affinity: TagAffinityInputs,
        snoozed: Set<ForYouLaneDialKey>,
        hidden: (SourceKey, List<String>) -> Boolean,
    ): SourcePlan {
        val documents = training.documentsFor(source)
        val translate = { tag: String, into: SourceKey -> training.translate(tag, source, into) }
        val affinity = affinity.respellChosen { training.spellSaved(it, source) }
        val pictured = affinity.pictures.candidates.mapNotNull { token ->
            training.translate(token.replace(' ', '_'), SourceKey.DANBOORU, source)?.let { it to token }
        }.toMap()
        val picker = ForYouInterests.prepare(source, documents, affinity, translate, pictured)
        var unavailable = emptySet<String>()
        val dozing = mutableListOf<ForYouInterest>()
        for (round in 1..AVAILABILITY_ROUNDS) {
            val (asleep, awake) = picker.pick(unavailable, random()).partition { it.tags.matchesDial(source, snoozed) }
            dozing += asleep
            val providerCounts = counts.fetch(source, awake.flatMap { it.tags })
            val missing = awake.flatMap { it.tags }.filterTo(mutableSetOf()) { providerCounts[it] == 0 }
            if ((missing.isEmpty() && asleep.isEmpty()) || round == AVAILABILITY_ROUNDS) {
                val picked = awake.filter { it.tags.none(missing::contains) } + dozing.distinctBy { it.tags }
                val taken = unavailable + missing + picked.flatMap { it.tags }
                val sentAway = { tag: String -> listOf(tag).let { hidden(source, it) || it.matchesDial(source, snoozed) } }
                val faded = picker.fadedInterest({ it in taken || sentAway(it) || store.getCount(source, it) == 0 }, random())
                val seeds = picked.map { LaneSeed(source, it.tags) }.filterNot { hidden(it.source, it.tags) }
                return SourcePlan(seeds, faded?.let { FadedSeed(LaneSeed(source, listOf(it.tag)), it.strength) })
            }
            unavailable += missing + asleep.flatMap { it.tags }.filter { listOf(it).matchesDial(source, snoozed) }
        }
        return SourcePlan(emptyList(), null)
    }

    private suspend fun trendingSeeds(
        sources: List<SourceKey>,
        hidden: (SourceKey, List<String>) -> Boolean,
        asleep: (LaneSeed) -> Boolean,
    ): List<LaneSeed> = sources.mapConcurrent { source ->
        val seeds = trendingTags(source).filterNot { isFileTag(normalizeMatchToken(it)) }.map { LaneSeed(source, listOf(it)) }
            .filterNot { hidden(it.source, it.tags) }
        var awake = 0
        seeds.takeWhile { seed -> awake < TRENDING_LANES_PER_SOURCE && (asleep(seed) || ++awake > 0) }
    }.flatten()

    private suspend fun trendingTags(source: SourceKey): List<String> {
        store.awaitLoaded()
        val cached = store.getTrending(source = source, limit = TRENDING_LIMIT).filter(TagSuggestion::isRecommendationTagSuggestion)
        if (cached.isNotEmpty()) return cached.map { it.text }
        store.markTrendingRefreshed(source, clock())
        val fetched = runCatchingPreservingCancellation {
            withTimeoutOrNull(TRENDING_TIMEOUT_MS) { registry.adapterFor(source)?.trendingTags(limit = TRENDING_LIMIT).orEmpty() }.orEmpty()
        }.getOrDefault(emptyList())
        if (fetched.isNotEmpty()) store.replaceTrending(source, fetched)
        return fetched.ifEmpty { store.get(source = source, limit = TRENDING_LIMIT) }
            .filter(TagSuggestion::isRecommendationTagSuggestion).map { it.text }
    }

    private fun lane(source: SourceKey, tags: List<String>, request: ForYouFeedRequest): ForYouLane {
        val media = request.media.filter
        return ForYouLane(
            source, tags,
            FeedCursor(
                query = forYouBaseQuery(request.sortMode),
                queriesBySource = mapOf(source to forYouSourceQuery(source, tags, request.sortMode).copy(media = media)),
                weights = mapOf(source to 1.0),
                pageTokens = mapOf(source to null),
            ),
        )
    }
}

private data class LaneSeed(val source: SourceKey, val tags: List<String>) {
    fun key() = laneKey(source, tags)
}

private data class FadedSeed(val seed: LaneSeed, val strength: Double)

private data class SourcePlan(val seeds: List<LaneSeed>, val faded: FadedSeed?)

internal data class LaneKey(val source: SourceKey, val tags: Set<String>)

internal fun ForYouLane.queryKey() = laneKey(source, tags)

private fun laneKey(source: SourceKey, tags: List<String>) = LaneKey(source, tags.mapTo(mutableSetOf(), ::normalizeMatchToken))

private fun List<LaneSeed>.inTurnBySource(): List<LaneSeed> {
    val groups = groupBy { it.source }.values.toList()
    return (0 until (groups.maxOfOrNull { it.size } ?: 0)).flatMap { index -> groups.mapNotNull { it.getOrNull(index) } }
}

private fun forYouBaseQuery(sort: SortMode): Query = Query(
    mode = QueryMode.Unified, includeTags = emptyList(), excludeTags = emptyList(),
    sort = sort, dateRange = null,
)

private const val LANE_LIMIT = 6

private const val AVAILABILITY_ROUNDS = 3
private const val TRENDING_LANES_PER_SOURCE = 3
private const val TRENDING_LIMIT = 20
private const val TRENDING_TIMEOUT_MS = 4_000L
