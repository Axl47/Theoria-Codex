package com.theoriacodex.app.recommend

import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.LifetimeStatistics
import com.theoriacodex.data.repository.LikedPost
import com.theoriacodex.data.repository.LikesRepository
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.SavedSearchRepository
import com.theoriacodex.data.repository.SettingsRepository
import com.theoriacodex.data.repository.StatisticsRepository
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.recommendation.LikedTagDocument
import com.theoriacodex.domain.tags.normalizeMatchToken
import com.theoriacodex.domain.vision.PredictedTagIndex
import com.theoriacodex.domain.vision.PredictedTagUse
import com.theoriacodex.domain.vision.tokens
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.math.ln

data class TagAffinityInputs(
    val liked: List<LikedTagDocument> = emptyList(),
    val likedCounts: Map<String, Int> = emptyMap(),
    val likes: Int = 0,
    val keptInterest: Map<String, Double> = emptyMap(),
    val standing: Set<String> = emptySet(),
    val searched: Map<String, Double> = emptyMap(),
    val watchedByTag: Map<SourceKey, Map<String, Long>> = emptyMap(),
    val watchedBySource: Map<SourceKey, Long> = emptyMap(),
    val watchedTagFloors: Map<SourceKey, Long> = emptyMap(),
    val keptByTag: Map<SourceKey, Map<String, Int>> = emptyMap(),
    val keptBySource: Map<SourceKey, Int> = emptyMap(),
    val keptRecency: Map<SourceKey, Map<String, Double>> = keptByTag.mapValues { (_, tags) -> tags.mapValues { it.value.toDouble() } },
    val keptRecencyTotals: Map<SourceKey, Double>? = null,
    val pictures: PictureEvidence = PictureEvidence(),
    val asOfEpochMs: Long = 0L,
    val dating: DatedEvidence? = null,
) {
    val explicit: Set<String> = standing + searched.keys

    val interest: Map<String, Double> =
        (keptInterest.keys + explicit).associateWith { token -> (keptInterest[token] ?: 0.0) + EXPLICIT_WEIGHT * explicitScale(token) }

    fun explicitScale(token: String): Double = if (token in standing) 1.0 else searched[token] ?: 0.0

    fun agedTo(nowEpochMs: Long): TagAffinityInputs {
        if (nowEpochMs <= asOfEpochMs) return this
        dating?.let { return withDatedEvidence(it, nowEpochMs) }
        val factor = recencyWeight(nowEpochMs - asOfEpochMs)
        fun Map<String, Double>.aged() = mapValues { it.value * factor }
        return copy(
            keptInterest = keptInterest.aged(),
            searched = searched.aged().qualifyingSearches(),
            keptRecency = keptRecency.mapValues { (_, tags) -> tags.aged() },
            keptRecencyTotals = keptRecencyTotals?.mapValues { it.value * factor },
            pictures = pictures.copy(datedByTag = pictures.datedByTag.aged(), datedKept = pictures.datedKept?.times(factor)),
            asOfEpochMs = nowEpochMs,
        )
    }

    fun watchedShare(source: SourceKey, token: String): Double? = share(source, watchedAtLeast(source, token))

    fun watchedShareAtMost(source: SourceKey, token: String): Double? = share(source, watchedAtMost(source, token))

    fun lift(source: SourceKey, token: String): Double? {
        if (!hasHistory(source)) return null
        val keptShare = ((keptByTag[source]?.get(token) ?: 0) + LIFT_PSEUDO_COUNT) / ((keptBySource[source] ?: 0) + 1.0)
        return keptShare / watchedRate(source, token)
    }

    internal fun recentLift(source: SourceKey, token: String): Double {
        val total = (keptRecencyTotals ?: keptBySource)[source]?.toDouble() ?: 0.0
        return (keptRecency[source]?.get(token) ?: 0.0) / (total + 1.0) / watchedRate(source, token)
    }

    private fun watchedRate(source: SourceKey, token: String): Double =
        maxOf(watchedAtMost(source, token).toDouble(), LIFT_PSEUDO_COUNT) / (watchedBySource[source] ?: 0L)

    private fun watchedAtMost(source: SourceKey, token: String): Long = watchedByTag[source]?.get(token) ?: watchedTagFloors[source] ?: 0L

    private fun watchedAtLeast(source: SourceKey, token: String): Long =
        ((watchedByTag[source]?.get(token) ?: 0L) - (watchedTagFloors[source] ?: 0L)).coerceAtLeast(0L)

    private fun share(source: SourceKey, count: Long): Double? {
        val watched = watchedBySource[source] ?: 0L
        return if (watched < MIN_WATCHED_FOR_SHARE) null else count.toDouble() / watched
    }

    fun hasHistory(source: SourceKey): Boolean =
        (watchedBySource[source] ?: 0L) >= MIN_WATCHED_FOR_SHARE && (keptBySource[source] ?: 0) >= MIN_KEPT_FOR_LIFT

    companion object {
        val Empty = TagAffinityInputs()
    }
}

data class PictureEvidence(
    val keptByTag: Map<String, Double> = emptyMap(),
    val postsByTag: Map<String, Int> = emptyMap(),
    val kept: Int = 0,
    val baseRates: Map<String, Double> = emptyMap(),
    val datedByTag: Map<String, Double> = keptByTag,
    val datedKept: Double? = null,
) {
    val recentKept: Double get() = datedKept ?: kept.toDouble()

    val candidates: Set<String> get() = postsByTag.filterValues { it >= MIN_KEPT_FOR_TAG }.keys

    companion object {
        fun of(kept: Map<PostId, Double>, index: PredictedTagIndex): PictureEvidence {
            val seen = kept.filterKeys { index[it] != null }
            if (seen.isEmpty()) return PictureEvidence()
            val scores = HashMap<String, Double>()
            val dated = HashMap<String, Double>()
            val posts = HashMap<String, Int>()
            for ((id, weight) in seen) {
                index.evidence(id).forEach { (token, score) ->
                    scores.merge(token, score, Double::plus)
                    dated.merge(token, score * weight, Double::plus)
                    posts.merge(token, 1, Int::plus)
                }
            }
            return PictureEvidence(scores, posts, seen.size, index.baseRates, dated, seen.values.sum())
        }
    }
}

fun PredictedTagIndex.evidence(id: PostId): Map<String, Double> =
    get(id)?.tokens(PredictedTagUse.EVIDENCE).orEmpty().filterKeys { !isImageTextTag(it) && (baseRates[it] ?: 0.0) < UNIVERSAL_WATCHED_SHARE }

data class TagAffinity(
    val tag: String,
    val interest: Double,
    val score: Double,
    val universal: Boolean,
    val informative: Boolean = !universal,
    val proven: Boolean = false,
)

fun tagAffinityInputs(
    likes: List<LikedPost>,
    libraryPosts: List<Post>,
    savedTags: Collection<String>,
    savedSearches: List<SavedSearchEntry>,
    statistics: LifetimeStatistics,
    nowEpochMs: Long,
    predicted: PredictedTagIndex = PredictedTagIndex.Empty,
    saveDates: Map<PostId, Long> = emptyMap(),
): TagAffinityInputs = keptTagEvidence(likes, libraryPosts, savedTags, savedSearches, saveDates).withStatistics(statistics, predicted, nowEpochMs)

internal data class KeptPost(val id: PostId, val tokens: List<String>, val atEpochMs: Long?)

class DatedEvidence internal constructor(
    internal val posts: List<KeptPost>,
    internal val predicted: PredictedTagIndex,
    internal val searchDays: Map<String, Long>,
)

private fun TagAffinityInputs.withDatedEvidence(dating: DatedEvidence, nowEpochMs: Long): TagAffinityInputs {
    val weights = dating.posts.map { post -> post to (post.atEpochMs?.let { recencyWeight(nowEpochMs - it) } ?: 1.0) }
    val keptInterest = HashMap<String, Double>()
    val keptRecency = HashMap<SourceKey, HashMap<String, Double>>()
    val keptRecencyTotals = HashMap<SourceKey, Double>()
    for ((post, weight) in weights) {
        val bySource = keptRecency.getOrPut(post.id.source, ::HashMap)
        keptRecencyTotals.merge(post.id.source, weight, Double::plus)
        post.tokens.forEach { token ->
            keptInterest.merge(token, weight, Double::plus)
            bySource.merge(token, weight, Double::plus)
        }
    }
    return copy(
        keptInterest = keptInterest,
        searched = dating.searchDays.mapValues { (_, day) -> recencyWeight(nowEpochMs - day) }.qualifyingSearches(),
        keptRecency = keptRecency,
        keptRecencyTotals = keptRecencyTotals,
        pictures = PictureEvidence.of(weights.associate { (post, weight) -> post.id to weight }, dating.predicted),
        asOfEpochMs = nowEpochMs,
        dating = dating,
    )
}

private data class KeptTagEvidence(
    val liked: List<LikedTagDocument>,
    val likedCounts: Map<String, Int>,
    val saved: Set<String>,
    val keptByTag: Map<SourceKey, Map<String, Int>>,
    val keptBySource: Map<SourceKey, Int>,
    val kept: List<KeptPost>,
)

private fun keptTagEvidence(
    likes: List<LikedPost>,
    libraryPosts: List<Post>,
    savedTags: Collection<String>,
    savedSearches: List<SavedSearchEntry>,
    saveDates: Map<PostId, Long>,
): KeptTagEvidence {
    val stored = libraryPosts.associateBy(Post::id)
    val likedPosts = likes.map { like ->
        val tags = (stored[like.postId]?.let(::trainingTagsFor).orEmpty() + like.tags).distinctBy(::normalizeMatchToken)
        KeptPost(like.postId, tags, maxOf(like.likedAtEpochMs, saveDates[like.postId] ?: like.likedAtEpochMs))
    }
    val liked = likedPosts.map { LikedTagDocument(it.id.source, it.tokens) }
    val likedIds = likes.mapTo(HashSet(), LikedPost::postId)
    val keptPosts = likedPosts + stored.values.filter { it.id !in likedIds }.map { KeptPost(it.id, trainingTagsFor(it), saveDates[it.id]) }
    val bySource = keptPosts.groupBy({ it.id.source }, { it.tokens })
    return KeptTagEvidence(
        liked = liked,
        likedCounts = liked.map(LikedTagDocument::tags).tokenCounts(),
        saved = (savedTags + savedSearches.flatMap { it.search.query.includeTags }).map(::normalizeMatchToken).toSet(),
        keptByTag = bySource.mapValues { (_, tags) -> tags.tokenCounts() },
        keptBySource = bySource.mapValues { (_, tags) -> tags.size },
        kept = keptPosts.map { it.copy(tokens = it.tokens.matchTokens()) },
    )
}

private fun KeptTagEvidence.withStatistics(statistics: LifetimeStatistics, predicted: PredictedTagIndex, nowEpochMs: Long): TagAffinityInputs {
    val searchDays = statistics.searchesByTag.entries.mapNotNull { (key, count) ->
        val day = statistics.searchedOn[key]?.takeIf { count >= MIN_SEARCHES_FOR_INTEREST } ?: return@mapNotNull null
        normalizeMatchToken(key.term.value) to day.startEpochMs()
    }.filter { it.first.isNotBlank() }.groupBy({ it.first }, { it.second }).mapValues { (_, days) -> days.max() }
    val watchedByTag = statistics.watchedByTag.entries.groupBy({ it.key.source }) { it }
        .mapValues { (_, entries) ->
            entries.groupingBy { normalizeMatchToken(it.key.tag) }.fold(0L) { total, entry -> total + entry.value }
        }
    return TagAffinityInputs(
        liked = liked,
        likedCounts = likedCounts,
        likes = liked.size,
        standing = saved.filterTo(mutableSetOf(), String::isNotBlank),
        watchedByTag = watchedByTag,
        watchedBySource = statistics.watchedBySource,
        watchedTagFloors = statistics.watchedTagFloors,
        keptByTag = keptByTag,
        keptBySource = keptBySource,
    ).withDatedEvidence(DatedEvidence(kept, predicted, searchDays), nowEpochMs)
}

private fun Map<String, Double>.qualifyingSearches(): Map<String, Double> = filterValues { it >= MIN_EXPLICIT_SEARCH_WEIGHT }

fun TagAffinityInputs.respellChosen(spell: (String) -> String?): TagAffinityInputs {
    fun respelled(tag: String) = spell(tag)?.let(::normalizeMatchToken)?.takeIf(String::isNotBlank) ?: tag
    return copy(
        standing = standing.mapTo(mutableSetOf(), ::respelled),
        searched = searched.entries.groupingBy { respelled(it.key) }.fold(0.0) { strongest, entry -> maxOf(strongest, entry.value) },
        dating = dating?.let { evidence ->
            DatedEvidence(
                evidence.posts, evidence.predicted,
                evidence.searchDays.entries.groupBy({ respelled(it.key) }, { it.value }).mapValues { (_, days) -> days.max() },
            )
        },
    )
}

class SharedTagAffinity internal constructor(
    private val byProfile: SharedFlow<Pair<String, TagAffinityInputs>>,
    scope: CoroutineScope,
    activeProfileIds: Flow<String> = byProfile.map { it.first },
) {
    val latest: StateFlow<TagAffinityInputs> = combine(
        activeProfileIds,
        byProfile.onStart { emit("" to TagAffinityInputs.Empty) },
    ) { active, (owner, inputs) ->
        if (owner == active) inputs else TagAffinityInputs.Empty
    }.distinctUntilChanged().stateIn(scope, SharingStarted.Lazily, TagAffinityInputs.Empty)

    suspend fun forProfile(profileId: String): TagAffinityInputs = byProfile.first { it.first == profileId }.second
}

@OptIn(ExperimentalCoroutinesApi::class)
fun shareTagAffinityInputs(
    scope: CoroutineScope,
    settings: SettingsRepository,
    likes: LikesRepository,
    codex: CodexRepository,
    savedSearches: SavedSearchRepository,
    statistics: StatisticsRepository,
    predicted: Flow<PredictedTagIndex> = flowOf(PredictedTagIndex.Empty),
    computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    clock: () -> Long = System::currentTimeMillis,
): SharedTagAffinity {
    val activeProfileIds = settings.observeSettings().map { it.activeProfileId }.distinctUntilChanged()
    val byProfile = activeProfileIds.flatMapLatest { profileId ->
        val watched = statistics.observeLifetime(profileId)
            .throttleLatest(TAG_AFFINITY_STATISTICS_PERIOD)
            .map {
                LifetimeStatistics(
                    watchedBySource = it.watchedBySource, watchedByTag = it.watchedByTag, watchedTagFloors = it.watchedTagFloors,
                    searchesByTag = it.searchesByTag, searchedOn = it.searchedOn,
                )
            }
            .distinctUntilChanged()
        val savedTags = settings.observeSettings()
            .map { it.favoriteTagsByProfile[profileId].orEmpty().flatMap { entry -> entry.tags } }.distinctUntilChanged()
        val library = codex.observeCodices().map { codices ->
            codices.mapNotNullTo(mutableSetOf()) { entry -> entry.codexId.takeIf { id -> ProfileLibraryIds.belongsTo(id, profileId) } }
        }.distinctUntilChanged().flatMapLatest { ids ->
            combine(codex.observeLibraryPosts(ids), codex.observeLibrarySaveDates(ids), ::Pair)
                .filter { (posts, saveDates) -> posts.all { it.id in saveDates } }
        }
        val kept = combine(savedTags, likes.observeLikes(profileId), library, savedSearches.observeSavedSearches()) {
                tags, liked, (posts, saveDates), searches ->
            keptTagEvidence(liked, posts, tags, searches, saveDates)
        }.distinctUntilChanged()
        combine(kept, watched, predicted) { evidence, statistics, index -> profileId to evidence.withStatistics(statistics, index, clock()) }
            .retryWhen { _, attempt ->
                emit(profileId to TagAffinityInputs.Empty)
                delay(retryDelayMs(attempt))
                true
            }
    }.retryWhen { _, attempt ->
        delay(retryDelayMs(attempt))
        true
    }
    return SharedTagAffinity(
        byProfile.distinctUntilChanged().flowOn(computationDispatcher).shareIn(scope, SharingStarted.Lazily, replay = 1),
        scope,
        activeProfileIds,
    )
}

internal fun <T> Flow<T>.throttleLatest(period: Duration): Flow<T> = conflate().transform { value ->
    emit(value)
    delay(period)
}

private fun retryDelayMs(attempt: Long): Long = RETRY_BASE_MS shl attempt.coerceAtMost(RETRY_MAX_DOUBLINGS).toInt()

internal val TAG_AFFINITY_STATISTICS_PERIOD = 5.seconds
private const val RETRY_BASE_MS = 1_000L
private const val RETRY_MAX_DOUBLINGS = 6L

fun tagAffinities(post: Post, inputs: TagAffinityInputs, feedShare: Map<String, Double> = emptyMap()): List<TagAffinity> =
    post.canonicalTags.ifEmpty { post.rawTags }
        .filter(String::isNotBlank)
        .distinctBy(::normalizeMatchToken)
        .map { tag -> inputs.affinity(post.id.source, tag, feedShare) }
        .sortedWith(compareByDescending(TagAffinity::proven).thenByDescending(TagAffinity::score))

fun TagAffinityInputs.affinity(source: SourceKey, tag: String, feedShare: Map<String, Double> = emptyMap()): TagAffinity {
    val token = normalizeMatchToken(tag)
    val interest = interest[token] ?: 0.0
    val watched = watchedShare(source, token)
    val likedShare = if (likes >= MIN_LIKES_FOR_SHARE) (likedCounts[token] ?: 0).toDouble() / likes else 0.0
    val chosen = token in explicit
    val common = if (watched != null) watched >= UNIVERSAL_WATCHED_SHARE else likedShare > UNIVERSAL_LIKED_SHARE && !chosen
    val universal = common || (feedShare[token] ?: 0.0) >= UNIVERSAL_FEED_SHARE
    val offerable = !universal && (chosen || !(isImageTextTag(token) || isFileTag(token)))
    val lift = lift(source, token) ?: return TagAffinity(
        tag, interest, (interest + UNKNOWN_TAG_INTEREST) * (1.0 - (watched ?: 0.0)), universal, informative = offerable,
        proven = offerable && chosen,
    )
    val kept = keptByTag[source]?.get(token) ?: 0
    val proven = chosen || (kept >= MIN_KEPT_FOR_TAG && lift >= MIN_INFORMATIVE_LIFT)
    val (score, worthOffering) = historyScore(source, token, kept, proven, watched ?: 0.0)
    return TagAffinity(tag, interest, score, universal, informative = offerable && worthOffering, proven = offerable && proven)
}

fun TagAffinityInputs.pictureAffinity(source: SourceKey, booruToken: String, sourceToken: String): TagAffinity {
    val kept = pictures.keptByTag[booruToken] ?: 0.0
    val posts = pictures.postsByTag[booruToken] ?: 0
    val token = normalizeMatchToken(sourceToken)
    val watched = watchedShare(source, token)
    val watchedAtMost = watchedShareAtMost(source, token) ?: 0.0
    val baseRate = pictures.baseRates[booruToken] ?: 0.0
    val universal = maxOf(watched ?: 0.0, baseRate) >= UNIVERSAL_WATCHED_SHARE || posts > UNIVERSAL_LIKED_SHARE * pictures.kept
    val floor = LIFT_PSEUDO_COUNT / maxOf(watchedBySource[source] ?: 0L, MIN_WATCHED_FOR_SHARE)
    val denominator = maxOf(watchedAtMost, baseRate, floor)
    val lift = (kept + LIFT_PSEUDO_COUNT) / (pictures.kept + 1.0) / denominator
    val recent = pictures.datedByTag[booruToken] ?: 0.0
    val recentLift = recent / (pictures.recentKept + 1.0) / denominator
    val proven = !universal && !isImageTextTag(booruToken) && !isFileTag(booruToken) && pictures.kept >= MIN_KEPT_FOR_LIFT && posts >= MIN_KEPT_FOR_TAG &&
        lift >= if (watched != null) MIN_INFORMATIVE_LIFT else COLD_PICTURE_LIFT
    return TagAffinity(sourceToken, interest = kept, score = evidenceScore(recentLift, recent), universal, informative = proven, proven = proven)
}

internal fun evidenceScore(recentLift: Double, recent: Double): Double = ln(maxOf(recentLift, MIN_INFORMATIVE_LIFT)) * ln(1.0 + recent)

private fun TagAffinityInputs.historyScore(
    source: SourceKey,
    token: String,
    kept: Int,
    proven: Boolean,
    watched: Double,
): Pair<Double, Boolean> {
    val score = evidenceScore(recentLift(source, token), keptRecency[source]?.get(token) ?: 0.0) + EXPLICIT_BONUS * explicitScale(token)
    if (proven) return score to true
    val tooRareToJudge = kept < MIN_KEPT_FOR_TAG && watched * (keptBySource[source] ?: 0) < MIN_KEPT_FOR_TAG
    return if (tooRareToJudge) -watched to true else score to false
}

fun feedTagShare(posts: List<Post>): Map<String, Double> {
    if (posts.size < MIN_FEED_POSTS) return emptyMap()
    return posts.map { it.canonicalTags.ifEmpty { it.rawTags } }.tokenCounts().mapValues { (_, count) -> count.toDouble() / posts.size }
}

private fun List<String>.matchTokens(): List<String> = map(::normalizeMatchToken).filter(String::isNotBlank).distinct()

private fun List<List<String>>.tokenCounts(): Map<String, Int> = flatMap { it.matchTokens() }.groupingBy { it }.eachCount()

const val EXPLICIT_WEIGHT = 3.0

private const val EXPLICIT_BONUS = 3.0
private const val MIN_SEARCHES_FOR_INTEREST = 2

private const val UNKNOWN_TAG_INTEREST = 0.5
private const val MIN_WATCHED_FOR_SHARE = 20L
private const val UNIVERSAL_WATCHED_SHARE = 0.5
private const val MIN_LIKES_FOR_SHARE = 4
private const val UNIVERSAL_LIKED_SHARE = 0.85
private const val MIN_FEED_POSTS = 10

fun isImageTextTag(token: String): Boolean = token in IMAGE_TEXT_TAGS || IMAGE_TEXT_ENDINGS.any(token::endsWith)

private val IMAGE_TEXT_TAGS = setOf("artist name", "character name", "copyright name", "signature", "watermark", "web address", "dated")
private val IMAGE_TEXT_ENDINGS = listOf(" username", " logo", " watermark")

fun isFileTag(token: String): Boolean =
    token in FILE_TAGS || FILE_TAG_PREFIXES.any(token::startsWith) || FILE_TAG_ENDINGS.any(token::endsWith) ||
        (token.startsWith("bad ") && token.endsWith(" id"))

private val FILE_TAGS = setOf(
    "2d", "3d", "3dcg", "3d animation", "3d model", "cgi", "render", "source filmmaker", "sfm", "mmd", "blender", "koikatsu",
    "animated", "animation", "gif", "webm", "mp4", "video", "loop", "looping animation", "ugoira", "うごイラ", "60fps",
    "sound", "audio", "has audio", "no audio", "no sound", "sound effects", "voice acted", "voice acting",
    "lowres", "highres", "absurdres", "incredibly absurdres", "4k", "huge filesize", "tagme", "commentary", "translated",
    "partially translated", "md5 mismatch", "duplicate",
)
private val FILE_TAG_PREFIXES = listOf("animated ", "audible ", "longer than ", "shorter than ")
private val FILE_TAG_ENDINGS = listOf(" (medium)", " (software)", " (artwork)", " commentary", " request")
private const val MIN_KEPT_FOR_LIFT = 20
private const val MIN_KEPT_FOR_TAG = 2
private const val MIN_INFORMATIVE_LIFT = 2.0

private const val COLD_PICTURE_LIFT = 4.0

private const val LIFT_PSEUDO_COUNT = 0.5
private const val UNIVERSAL_FEED_SHARE = 0.9
