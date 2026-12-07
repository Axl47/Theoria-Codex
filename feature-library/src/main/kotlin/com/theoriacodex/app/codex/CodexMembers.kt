package com.theoriacodex.app.codex

import com.theoriacodex.app.recommend.TAG_AFFINITY_STATISTICS_PERIOD
import com.theoriacodex.app.recommend.throttleLatest
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.ProfileLibraryIds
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

const val LOOK_ALIKE_LIMIT = 500
const val LOOK_ALIKE_LIKENESS = 0.85f
private const val SMART_COVER_LIMIT = 8

data class SmartCodexSummary(val count: Int?, val coverPosts: List<Post>)

fun SmartCodexRule.collectionFilters() = CodexCollectionFilters(
    animatedOnly = animatedOnly,
    source = source,
    language = language,
    fullColorOnly = fullColorOnly,
)

internal fun smartCodexMembers(library: List<Post>, rule: SmartCodexRule, index: CodexTagIndex?, lookAlikes: Set<PostId>?): List<Post>? {
    val anchored = when {
        rule.lookAlike == null -> library
        lookAlikes == null -> return null
        else -> library.filter { it.id in lookAlikes }
    }
    val filtered = filterCodexCollectionPosts(anchored, rule.collectionFilters())
    return if (rule.tags.isEmpty()) filtered else index?.filter(filtered, rule.tags)
}

suspend fun lookAlikeIds(likeness: PictureLikeness, anchor: PostId, library: List<Post>, scope: LibraryScope): Set<PostId>? {
    val post = library.firstOrNull { it.id == anchor } ?: return emptySet()
    val search = runCatchingPreservingCancellation { likeness.similar(post, scope, LOOK_ALIKE_LIMIT, analyse = false) }.getOrNull()
    return (search as? LikenessSearch.Found)?.matches?.filter { it.likeness >= LOOK_ALIKE_LIKENESS }?.mapTo(hashSetOf(anchor)) { it.postId }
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
    suspend fun posts(codexId: String): List<Post> {
        if (!ProfileLibraryIds.isSmartCodex(codexId)) return repository.observeCodexPosts(codexId, CodexSortMode.NEWEST_SAVED).first()
        val codices = repository.observeCodices().first()
        val rule = codices.firstOrNull { it.codexId == codexId }?.readableSmartRule ?: return emptyList()
        val scope = ProfileLibraryIds.libraryScope(ProfileLibraryIds.ownerOf(codexId), codices.map(Codex::codexId))
        val library = libraryPosts(repository.observeLibrary(scope).first(), CodexSortMode.NEWEST_SAVED)
        val index = if (rule.tags.isEmpty()) null else CodexTagIndex(CodexSourceTags(library, aliases.first()), pictureTags.library.value)
        val lookAlikes = rule.lookAlike?.let { lookAlikeIds(likeness, it, library, scope) }
        return smartCodexMembers(library, rule, index, lookAlikes).orEmpty()
    }

    fun summaries(profileId: String): Flow<Map<String, SmartCodexSummary>> =
        repository.observeCodices()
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
            repository.observeLibrary(smart.scope),
            aliases.distinctUntilChanged(),
            pictureTags.library.throttleLatest(TAG_AFFINITY_STATISTICS_PERIOD),
            likeness.ready,
        ) { rows, links, predicted, _ -> Triple(libraryPosts(rows, CodexSortMode.NEWEST_SAVED), links, predicted) }
            .mapLatest { (library, links, predicted) ->
                val index = if (needsIndex) indexOf(library, links, predicted, previous).also { previous = it.source } else null
                smart.rules.mapValues { (_, rule) -> summarize(library, rule, index, smart.scope) }
            }
    }

    private fun indexOf(library: List<Post>, links: List<List<CreatorProfile>>, predicted: PredictedTagIndex, previous: CodexSourceTags?): CodexTagIndex {
        val reusable = previous?.takeIf { it.aliases == links }
        val source = reusable?.takeIf { it.covers(library) } ?: CodexSourceTags(library, links, reusable)
        return CodexTagIndex(source, predicted)
    }

    private suspend fun summarize(library: List<Post>, rule: SmartCodexRule?, index: CodexTagIndex?, scope: LibraryScope): SmartCodexSummary {
        if (rule == null) return SmartCodexSummary(null, emptyList())
        val lookAlikes = rule.lookAlike?.let { lookAlikeIds(likeness, it, library, scope) }
        val members = smartCodexMembers(library, rule, index, lookAlikes)
        return SmartCodexSummary(members?.size, members.orEmpty().take(SMART_COVER_LIMIT))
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
