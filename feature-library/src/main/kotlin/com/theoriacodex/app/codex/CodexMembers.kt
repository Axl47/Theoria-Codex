package com.theoriacodex.app.codex

import com.theoriacodex.app.media.MediaDurationCoordinator
import com.theoriacodex.app.media.knownMediaDurations
import com.theoriacodex.app.recommend.throttleLatest
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.StatisticsRepository
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SmartRule
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.LikenessSearch
import com.theoriacodex.domain.vision.PictureLikeness
import com.theoriacodex.domain.vision.PictureTags
import com.theoriacodex.domain.vision.PredictedTagIndex
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext

const val LOOK_ALIKE_LIMIT = 500
private val PREDICTIONS_PERIOD = 5.seconds
const val LOOK_ALIKE_LIKENESS = 0.85f
private const val SMART_COVER_LIMIT = 8

data class SmartCodexSummary(val count: Int, val coverPosts: List<Post>)

fun SmartCodexRule.collectionFilters() = CodexCollectionFilters(
    animatedOnly = animatedOnly,
    source = source,
    language = language,
    fullColorOnly = fullColorOnly,
)

sealed interface LookAlikes {
    data class Found(val ids: Set<PostId>) : LookAlikes

    data object NotReady : LookAlikes

    data object Failed : LookAlikes
}

internal fun smartCodexMembers(library: List<Post>, rule: SmartCodexRule, index: CodexTagIndex?, lookAlikes: LookAlikes?): List<Post>? {
    val anchored = when {
        rule.lookAlike == null -> library
        lookAlikes !is LookAlikes.Found -> return null
        else -> library.filter { it.id in lookAlikes.ids }
    }
    val filtered = filterCodexCollectionPosts(anchored, rule.collectionFilters())
    return if (rule.tags.isEmpty()) filtered else index?.let { it.filter(filtered, rule.tags.map(it.source.aliases::currentTagKey)) }
}

suspend fun lookAlikeIds(
    likeness: PictureLikeness,
    anchor: PostId,
    library: List<Post>,
    scope: LibraryScope,
    predicted: PredictedTagIndex,
    accept: (PostId) -> Boolean = { true },
): LookAlikes {
    val post = library.firstOrNull { it.id == anchor } ?: return LookAlikes.Found(emptySet())
    if (predicted[anchor] == null) return LookAlikes.NotReady
    val search = runCatchingPreservingCancellation { likeness.similar(post, scope, LOOK_ALIKE_LIMIT - 1, analyse = false) }.getOrNull()
    if (search !is LikenessSearch.Found) return if (likeness.ready.value) LookAlikes.Failed else LookAlikes.NotReady
    return LookAlikes.Found(
        search.matches.filter { it.likeness >= LOOK_ALIKE_LIKENESS }
            .mapNotNullTo(hashSetOf(anchor)) { match -> (listOf(match.postId) + match.copies).firstOrNull(accept) },
    )
}

internal suspend fun smartLookAlikes(
    likeness: PictureLikeness,
    rule: SmartCodexRule,
    library: List<Post>,
    index: CodexTagIndex?,
    scope: LibraryScope,
    predicted: PredictedTagIndex,
): LookAlikes? {
    val anchor = rule.lookAlike ?: return null
    val others = rule.copy(lookAlike = null).takeUnless { it == SmartCodexRule() }
    val passing = others?.let { smartCodexMembers(library, it, index, null) }?.mapTo(HashSet(), Post::id)
    return lookAlikeIds(likeness, anchor, library, scope, predicted) { passing == null || it in passing }
}

val Codex.readableSmartRule: SmartCodexRule? get() = (smartRule as? SmartRule.Readable)?.rule

@OptIn(ExperimentalCoroutinesApi::class)
class CodexMembers(
    private val repository: CodexRepository,
    private val aliases: Flow<List<List<CreatorProfile>>>,
    private val pictureTags: PictureTags,
    private val likeness: PictureLikeness,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    suspend fun posts(codexId: String, sort: CodexSortMode = CodexSortMode.NEWEST_SAVED): List<Post> = withContext(dispatcher) {
        if (ProfileLibraryIds.isSmartCodex(codexId)) smartPosts(codexId, sort) else repository.observeCodexPosts(codexId, sort.storeOrder).first()
    }

    suspend fun sortedPosts(
        codexId: String,
        sort: CodexSortMode,
        statisticsProfileId: String,
        statistics: StatisticsRepository,
        durations: MediaDurationCoordinator,
    ): List<Post> = withContext(dispatcher) {
        val posts = posts(codexId, sort)
        val usage = if (sort.usesUsage) statistics.codexPostUsage(statisticsProfileId, codexId) else emptyMap()
        val lengths = if (sort.usesDuration) knownMediaDurations(posts, durations.settledStates(posts)) else emptyMap()
        sortCodexPosts(posts, sort, usage, lengths)
    }

    private suspend fun smartPosts(codexId: String, sort: CodexSortMode): List<Post> {
        val codices = repository.observeCodices().first()
        val rule = codices.firstOrNull { it.codexId == codexId }?.readableSmartRule ?: return emptyList()
        val scope = ProfileLibraryIds.libraryScope(ProfileLibraryIds.ownerOf(codexId), codices.map(Codex::codexId))
        val library = libraryPosts(repository.observeLibrary(scope).first(), sort)
        val predicted = pictureTags.loadedLibrary()
        val index = if (rule.tags.isEmpty()) null else CodexTagIndex(CodexSourceTags(library, aliases.first()), predicted)
        return smartCodexMembers(library, rule, index, smartLookAlikes(likeness, rule, library, index, scope, predicted)).orEmpty()
    }

    fun summaries(profileId: String): Flow<Map<String, SmartCodexSummary>> =
        repository.observeCodices().retryingLibraryRead()
            .map { codices -> SmartScope.of(profileId, codices) }
            .distinctUntilChanged()
            .flatMapLatest { smart -> if (smart.rules.isEmpty()) flowOf(emptyMap()) else evaluate(smart) }
            .onEach { lastKnown[profileId] = it }
            .onStart { lastKnown[profileId]?.let { emit(it) } }
            .flowOn(dispatcher)

    private fun evaluate(smart: SmartScope): Flow<Map<String, SmartCodexSummary>> {
        var previous: CodexSourceTags? = null
        val needsIndex = smart.rules.values.any { it?.tags?.isNotEmpty() == true }
        return combine(
            repository.observeLibrary(smart.scope).retryingLibraryRead(),
            aliases.distinctUntilChanged(),
            combine(pictureTags.library, likeness.revision, ::Pair).throttleLatest(PREDICTIONS_PERIOD),
            likeness.ready,
        ) { rows, links, (predicted, _), _ -> Triple(libraryPosts(rows, CodexSortMode.NEWEST_SAVED), links, predicted) }
            .mapLatest { (library, links, predicted) ->
                val index = if (needsIndex) indexOf(library, links, predicted, previous).also { previous = it.source } else null
                smart.rules.mapValues { (_, rule) -> summarize(library, rule, index, smart.scope, predicted) }
            }
    }

    private fun indexOf(library: List<Post>, links: List<List<CreatorProfile>>, predicted: PredictedTagIndex, previous: CodexSourceTags?): CodexTagIndex {
        val reusable = previous?.takeIf { it.aliases == links }
        val source = reusable?.takeIf { it.covers(library) } ?: CodexSourceTags(library, links, reusable)
        return CodexTagIndex(source, predicted)
    }

    private suspend fun summarize(
        library: List<Post>,
        rule: SmartCodexRule?,
        index: CodexTagIndex?,
        scope: LibraryScope,
        predicted: PredictedTagIndex,
    ): SmartCodexSummary {
        val lookAlikes = rule?.let { smartLookAlikes(likeness, it, library, index, scope, predicted) }
        val members = rule?.let { smartCodexMembers(library, it, index, lookAlikes) }.orEmpty()
        return SmartCodexSummary(members.size, members.take(SMART_COVER_LIMIT))
    }
}

private val lastKnown = ConcurrentHashMap<String, Map<String, SmartCodexSummary>>()

private data class SmartScope(val rules: Map<String, SmartCodexRule?>, val scope: LibraryScope) {
    companion object {
        fun of(profileId: String, codices: List<Codex>) = SmartScope(
            rules = codices.filter { ProfileLibraryIds.isSmartCodex(it.codexId) && ProfileLibraryIds.belongsTo(it.codexId, profileId) }
                .associate { it.codexId to it.readableSmartRule },
            scope = ProfileLibraryIds.libraryScope(profileId, codices.map(Codex::codexId)),
        )
    }
}
