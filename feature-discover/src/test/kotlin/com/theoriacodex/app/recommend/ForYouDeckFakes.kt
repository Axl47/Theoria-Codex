package com.theoriacodex.app.recommend

import com.theoriacodex.app.codex.QuickSave
import com.theoriacodex.app.codex.QuickSaveRecord
import com.theoriacodex.app.codex.SaveSuggestions
import com.theoriacodex.app.feed.FeedCursor
import com.theoriacodex.app.related.RelatedPostsLoading
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.trails.TrailPage
import com.theoriacodex.app.trails.TrailPager
import com.theoriacodex.app.trails.TrailSpec
import com.theoriacodex.app.triage.HideRules
import com.theoriacodex.app.triage.HideTarget
import com.theoriacodex.app.triage.TriageActions
import com.theoriacodex.app.triage.TriageReversal
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ForYouBlacklistEntry
import com.theoriacodex.data.repository.ForYouLaneDialsRepository
import com.theoriacodex.data.repository.ForYouVerdictRepository
import com.theoriacodex.data.repository.InMemoryForYouLaneDialsRepository
import com.theoriacodex.data.repository.InMemoryForYouVerdictRepository
import com.theoriacodex.domain.adapter.CreatorBrowsing
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.SourceRunState
import com.theoriacodex.domain.orchestration.SourceRunStatus
import com.theoriacodex.domain.orchestration.UnifiedSearchResult
import com.theoriacodex.domain.vision.PictureLook
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import com.theoriacodex.domain.vision.DescriptionSearch
import com.theoriacodex.domain.vision.PictureLikeness
import com.theoriacodex.domain.vision.PictureTags
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex

internal val DECK_SOURCE = SourceKey.GELBOORU

internal const val RICH = "rich"

internal val VOCABULARY = List(10) { "word $it" }

internal fun lanePost(tag: String, page: Int, index: Int): Post = testPost(
    source = DECK_SOURCE,
    sourcePostId = "$tag-$page-$index",
    canonicalTags = if (tag == RICH) listOf(tag) + VOCABULARY else listOf(tag),
    creatorProfile = CreatorProfile(DECK_SOURCE, "artist", uploadsQuery = "user:artist"),
)

internal fun List<Post>.lanes(): List<String> = map { it.id.sourcePostId.substringBefore('-') }

internal fun laneId(tag: String): String = ForYouLane(DECK_SOURCE, listOf(tag), FeedCursor(Query.newest(DECK_SOURCE))).id

internal fun hiding(vararg tags: String): AppSettings = AppSettings().let { settings ->
    settings.copy(forYouBlacklistByProfile = mapOf(settings.activeProfileId to tags.map { ForYouBlacklistEntry(DECK_SOURCE, listOf(it)) }))
}

internal fun hidingCreator(creator: CreatorProfile): AppSettings =
    AppSettings().let { it.copy(hiddenCreatorsByProfile = mapOf(it.activeProfileId to listOf(creator))) }

internal class FakeForYouEngine(var tags: List<String>, private val pages: Int = 4, private val pageSize: Int = PAGE) : ForYouRouteEngine {
    var sources = listOf(DECK_SOURCE)
    var trending: List<String> = emptyList()
    val failing = mutableSetOf<String>()
    val failureReasons = mutableMapOf<String, SourceFailureReason>()
    var failLanes = false
    private val held = mutableMapOf<String, CompletableDeferred<Unit>>()

    var planGate: CompletableDeferred<Unit>? = null

    fun hold(vararg tags: String) = tags.forEach { held[it] = CompletableDeferred() }

    fun release(tag: String) {
        held.remove(tag)?.complete(Unit)
    }

    val requests = mutableListOf<String>()
    val planned = mutableListOf<ForYouFeedRequest>()
    var builds = 0
    var lastDeck: List<Post> = emptyList()
    override val codexSeeds = MutableStateFlow<CodexLaneSeed?>(null)

    var pendingSeed: CodexLaneSeed?
        get() = codexSeeds.value
        set(seed) {
            codexSeeds.value = seed
        }

    override fun takeCodexSeed(profileId: String): CodexLaneSeed? =
        codexSeeds.getAndUpdate { pending -> pending.takeUnless { it?.profileId == profileId } }?.takeIf { it.profileId == profileId }

    var mood: suspend (sentence: String, without: Set<String>) -> MoodLookup = { _, _ -> MoodLookup.Unreachable }

    override fun readsMoods(source: SourceKey): Boolean = true

    override suspend fun mood(request: ForYouFeedRequest, sentence: String, without: Set<String>): MoodLookup = mood(sentence, without)

    override suspend fun lastDeck(request: ForYouFeedRequest): List<Post> = lastDeck

    override fun availableSources(settings: AppSettings): List<SourceKey> = sources

    override suspend fun lanes(request: ForYouFeedRequest): List<ForYouLane> {
        builds++
        planGate?.await()
        check(!failLanes) { "down" }
        val hidden = request.blocked()
        val shown = { tags: List<String> -> !hidden.hidesSeed(DECK_SOURCE, tags) }
        val asleep = { tags: List<String> -> tags.matchesDial(DECK_SOURCE, request.snoozed) }
        planned += request
        val codex = request.codex?.lanes.orEmpty().map { it.tags }.filter(shown)
            .map { tags -> lane(tags).copy(codexId = request.codex?.codexId, codexName = request.codex?.name) }
        val (dozing, interests) = tags.map { it.split('+') }.filter(shown).partition(asleep)
        val (dozingTrend, trend) = trending.map(::listOf).filter(shown).partition(asleep)
        return codex + (interests.ifEmpty { trend } + dozing + dozingTrend.takeIf { interests.isEmpty() }.orEmpty()).map(::lane)
    }

    private fun lane(tags: List<String>): ForYouLane {
        val query = forYouSourceQuery(DECK_SOURCE, tags, SortMode.NEWEST)
        return ForYouLane(DECK_SOURCE, tags, FeedCursor(query, mapOf(DECK_SOURCE to query), pageTokens = mapOf(DECK_SOURCE to null)))
    }

    override suspend fun loadPage(continuation: FeedCursor, sources: Set<SourceKey>): UnifiedSearchResult {
        val tag = continuation.query.includeTags.joinToString("+")
        val page = continuation.pageTokens[DECK_SOURCE]?.toInt() ?: 0
        requests += "$tag:$page"
        held[tag]?.await()
        if (tag in failing) {
            return UnifiedSearchResult(emptyList(), emptyMap(), listOf(SourceRunStatus(DECK_SOURCE, SourceRunState.FAILED, failureReason = failureReasons[tag], errorMessage = "down")))
        }
        return UnifiedSearchResult(
            items = List(pageSize) { lanePost(tag, page, it) },
            nextPageTokens = mapOf(DECK_SOURCE to (page + 1).takeIf { it < pages }?.toString()),
            statuses = listOf(SourceRunStatus(DECK_SOURCE, SourceRunState.SUCCESS)),
        )
    }

    override suspend fun resolvePost(postId: PostId): Post? = null

    companion object {
        const val PAGE = 8
    }
}

internal class FakeTrails(
    var similar: List<Post>? = null,
    var creator: List<Post>? = null,
    var tag: List<Post>? = null,
) {
    val asked = mutableListOf<TrailRequest>()
    var gate: CompletableDeferred<Unit>? = null
    var pager: TrailPager? = null

    val related = object : RelatedPostsLoading {
        override fun supports(source: SourceKey): Boolean = similar != null
        override suspend fun load(seed: Post): List<Post> =
            open(TrailRequest.Similar(seed), animatedOnly = false)?.pager?.next()?.posts.orEmpty()
    }

    suspend fun open(request: TrailRequest, @Suppress("UNUSED_PARAMETER") animatedOnly: Boolean): TrailSpec? {
        asked += request
        gate?.await()
        return when (request) {
            is TrailRequest.Similar -> similar?.let { spec("Similar", null, it) }
            is TrailRequest.LibrarySimilar -> null
            is TrailRequest.Creator -> creator?.let { spec(request.creator.displayName, null, it) }
            is TrailRequest.Tag -> tag?.let { spec(request.tag, forYouSourceQuery(request.source, listOf(request.tag), SortMode.NEWEST), it) }
        }
    }

    private fun spec(label: String, query: Query?, posts: List<Post>) = TrailSpec(label, query, pager ?: TrailPager { TrailPage(posts, canLoadMore = false) })
}

internal class FakeDeckActions : TriageActions {
    val liked = mutableListOf<PostId>()
    val unliked = mutableListOf<PostId>()
    val hid = mutableListOf<HideTarget>()
    var failLike = false
    var likeGate: CompletableDeferred<Unit>? = null
    override val hidden = MutableStateFlow(HideRules())

    override suspend fun like(post: Post): TriageReversal? {
        likeGate?.await()
        check(!failLike)
        liked += post.id
        return { unliked += post.id }
    }

    override suspend fun hide(target: HideTarget): TriageReversal? {
        hid += target
        return { hid -= target }
    }
}

internal class FakeDeckQuickSave : QuickSave {
    val saved = mutableListOf<PostId>()
    var fromForYou = false
    override val lastQuickSave: StateFlow<QuickSaveRecord?> = MutableStateFlow(null)

    override suspend fun quickSave(post: Post, codexId: String, query: Query?, fromForYou: Boolean): QuickSaveRecord {
        this.fromForYou = fromForYou
        saved += post.id
        return QuickSaveRecord(post, codexId, "Skies", inserted = 1, savedAtEpochMs = 0L)
    }

    override suspend fun saveToNew(post: Post, name: String, profileId: String, query: Query?, fromForYou: Boolean) =
        quickSave(post, "new:$name", query, fromForYou)

    override suspend fun undoQuickSave(record: QuickSaveRecord) {
        saved -= record.post.id
    }

    override fun suggestions(post: Post, query: Query?, limit: Int): Flow<SaveSuggestions> = flowOf(SaveSuggestions.Empty)
}

internal fun deckWiring(
    scope: CoroutineScope,
    trails: FakeTrails = FakeTrails(),
    actions: FakeDeckActions = FakeDeckActions(),
    quickSave: FakeDeckQuickSave = FakeDeckQuickSave(),
    verdicts: ForYouVerdictRepository = InMemoryForYouVerdictRepository(),
    copiesOf: (Post) -> Set<PostId> = { setOf(it.id) },
    pictures: PictureTags = PictureTags.None,
    clock: () -> Long = AtomicLong()::incrementAndGet,
    reconnections: Flow<Unit> = emptyFlow(),
    dials: ForYouLaneDialsRepository = InMemoryForYouLaneDialsRepository(),
    related: RelatedPostsLoading = trails.related,
    likeness: PictureLikeness = PictureLikeness.None,
    descriptions: DescriptionSearch = DescriptionSearch.None,
) = ForYouDeckWiring(
    actions, quickSave, trails::open, related, scope, reconnections, fetchContext = EmptyCoroutineContext, verdicts = verdicts,
    copiesOf = copiesOf, clock = clock, pictures = pictures, dials = dials, likeness = likeness, descriptions = descriptions,
)

internal class FakePictureTags(
    ready: Boolean = true,
    private val predicted: Map<String, List<PredictedTag>> = emptyMap(),
    vocabularyLoaded: Boolean = true,
) : PictureTags {
    private val vocabulary = PredictedTagIndex(baseRates = VOCABULARY.associateWith { 0.01 })
    override val ready = MutableStateFlow(ready)
    override val library = MutableStateFlow(if (vocabularyLoaded) vocabulary else PredictedTagIndex())
    private val seen = HashMap<PostId, List<PredictedTag>>()
    val asked = mutableListOf<String>()
    var held: CompletableDeferred<Unit>? = null
    var unseen: Set<String> = emptySet()
    var blind = false
    private var looking = 0
    var mostLooking = 0

    fun release() = held?.complete(Unit)

    override suspend fun loadedLibrary(): PredictedTagIndex = vocabulary.also { library.value = it }

    override suspend fun look(post: Post): PictureLook {
        if (!ready.value || blind) return PictureLook.Blind
        looking += 1
        mostLooking = maxOf(mostLooking, looking)
        try {
            if (post.id.sourcePostId in unseen) return PictureLook.Unseen
            held?.await()
        } finally {
            looking -= 1
        }
        asked += post.id.sourcePostId
        val tags = predicted[post.id.sourcePostId].orEmpty()
        seen[post.id] = tags
        return PictureLook.Seen(tags)
    }

    override fun known(id: PostId): List<PredictedTag>? = seen[id]
}

internal fun seen(tag: String) = listOf(PredictedTag(tag, 0.9f, PredictedTag.Kind.GENERAL))

internal fun deckEnvironment(
    settings: AppSettings = AppSettings(),
    grid: Boolean = false,
    kept: Set<PostId> = emptySet(),
    creatorBrowsing: CreatorBrowsing = CreatorBrowsing.Empty,
    media: ForYouMedia = ForYouMedia.Any,
) = ForYouEnvironment(settings, selectedSources = emptySet(), SortMode.NEWEST, media, grid, kept, creatorBrowsing)
