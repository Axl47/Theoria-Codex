package com.theoriacodex.app.codex

import com.theoriacodex.data.repository.CacheRepository
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.LibrarySnapshot
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.vision.PictureLikeness
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapLatest

data class CodexCollectionPresentation(
    val itemCounts: Map<String, Int> = emptyMap(),
    val coverCandidates: Map<String, List<CodexCoverCandidate>> = emptyMap(),
)

data class CodexActionOptions(
    val tags: Map<SourceKey, List<CodexSearchTagOption>> = emptyMap(),
)

class CodexCollectionSource(
    private val repository: CodexRepository,
    private val storageDirectory: File,
    private val cacheRepository: CacheRepository,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    fun observeSaveRelevance(
        codexIds: Set<String>, posts: List<Post>, searchQuery: Query? = null,
    ): Flow<Map<String, Double>> {
        if (codexIds.isEmpty()) return flowOf(emptyMap())
        val relevance = CodexSaveRelevance(posts, searchQuery)
        if (!relevance.hasSignals) return flowOf(emptyMap())
        return observeSavedLibrary(codexIds).map { relevance.scoreEach(SavedLibrary(it)) }.flowOn(Dispatchers.Default)
    }

    fun observeSavedLibrary(codexIds: Set<String>): Flow<Map<String, List<Post>>> {
        if (codexIds.isEmpty()) return flowOf(emptyMap())
        val memberships = combine(codexIds.sorted().map { id ->
            repository.observeSavedPostIds(setOf(id))
                .map { saved -> id to saved }
                .catch { emit(id to emptySet()) }
        }) { pairs -> pairs.toMap() }
        val posts = repository.observeLibraryPosts(codexIds).catch { emit(emptyList()) }
        return combine(posts, memberships) { saved, members ->
            val byId = saved.associateBy(Post::id)
            members.mapValues { (_, ids) -> ids.mapNotNull(byId::get) }
        }.flowOn(Dispatchers.Default)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeSavedLibrary(activeProfileId: Flow<String>, codexIds: Set<String>): Flow<Map<String, List<Post>>> =
        activeProfileId.flatMapLatest { profileId ->
            val scope = ProfileLibraryIds.libraryScope(profileId, codexIds)
            val elsewhere = codexIds.filterTo(linkedSetOf()) { ProfileLibraryIds.holdsItems(it) && it !in scope.codexIds }
            val active = repository.observeLibrarySnapshot(scope).catch { emit(LibrarySnapshot.Empty) }
            combine(active, observeSavedLibrary(elsewhere)) { snapshot, others ->
                codexIds.associateWith { id -> snapshot.postsByCodex[id] ?: others[id].orEmpty() }
            }
        }.flowOn(Dispatchers.Default)

    fun observeContainingCodexIds(codexIds: Set<String>, posts: List<Post>): Flow<Set<String>> {
        if (codexIds.isEmpty() || posts.isEmpty()) return flowOf(emptySet())
        val incomingIds = posts.mapTo(linkedSetOf(), Post::id)
        return combine(codexIds.sorted().map { id ->
            repository.observeSavedPostIds(setOf(id))
                .map { saved -> id to saved.containsAll(incomingIds) }
                .catch { emit(id to false) }
        }) { matches -> matches.filter { it.second }.mapTo(linkedSetOf()) { it.first } }
            .flowOn(dispatcher)
    }

    fun observe(codexIds: Set<String>): Flow<CodexCollectionPresentation> =
        combine(repository.observeCodexSummaries(codexIds.filterNotTo(linkedSetOf(), ProfileLibraryIds::isSmartCodex)), cacheRepository.observeNamedThumbnailRevisions()) { summaries, revision ->
            val thumbnails = storageDirectory.resolve("cache/thumbnails").listFiles().orEmpty().toList()
            CodexCollectionPresentation(
                itemCounts = summaries.associate { it.codexId to it.itemCount },
                coverCandidates = summaries.associate { summary ->
                    summary.codexId to resolveCodexCoverCandidates(storageDirectory, summary.coverPosts, thumbnails)
                } + listOf(FOLLOWED_CODEX_ID, SAVED_SEARCHES_CODEX_ID).associateWith {
                    resolveNamedCodexCoverCandidates(storageDirectory, it, revision, thumbnails)
                },
            )
        }.flowOn(dispatcher)

    fun observeSmart(members: CodexMembers, profileId: String): Flow<CodexCollectionPresentation> =
        members.summaries(profileId).map { summaries ->
            val thumbnails = storageDirectory.resolve("cache/thumbnails").listFiles().orEmpty().toList()
            CodexCollectionPresentation(
                itemCounts = summaries.mapValues { (_, summary) -> summary.count },
                coverCandidates = summaries.mapValues { (_, summary) -> resolveCodexCoverCandidates(storageDirectory, summary.coverPosts, thumbnails) },
            )
        }.flowOn(dispatcher)

    fun observeActionOptions(codexId: String, availableSources: Set<SourceKey>): Flow<CodexActionOptions> =
        repository.observeCodexPosts(codexId, CodexSortMode.NEWEST_SAVED).map { posts ->
            val sources = codexSearchSourceOptions(posts, availableSources)
            CodexActionOptions(sources.associate { it.source to codexSearchTagOptions(posts, it.source) })
        }.flowOn(Dispatchers.Default)

    fun observeCleaningMatches(targetId: String, comparisonIds: List<String>): Flow<Map<String, Set<PostId>>> {
        if (comparisonIds.isEmpty()) return flowOf(emptyMap())
        return combine((listOf(targetId) + comparisonIds).map(repository::observeCodexItems)) { lists ->
            codexCleaningMatches(lists.first(), comparisonIds.zip(lists.drop(1)).toMap())
        }.flowOn(dispatcher).catch { emit(emptyMap()) }
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
fun observeCodexCleaningCopies(
    repository: CodexRepository,
    likeness: PictureLikeness,
    targetId: String,
    comparisonIds: List<String>,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
): Flow<Map<String, Set<PostId>>> {
    if (comparisonIds.isEmpty()) return flowOf(emptyMap())
    val items = combine((listOf(targetId) + comparisonIds).map(repository::observeCodexItems)) { }
    return combine(items, likeness.ready, likeness.revision) { _, _, _ -> }
        .mapLatest { codexCleaningCopies(likeness, targetId, comparisonIds) }
        .flowOn(dispatcher)
        .catch { emit(emptyMap()) }
}

suspend fun codexCleaningCopies(likeness: PictureLikeness, targetId: String, comparisonIds: Collection<String>): Map<String, Set<PostId>> =
    runCatchingPreservingCancellation {
        likeness.copyCandidates(ProfileLibraryIds.ownerOf(targetId), targetId, comparisonIds.toSet())
    }.getOrDefault(emptyMap())

internal fun codexCleaningMatches(target: List<CodexItem>, comparisons: Map<String, List<CodexItem>>): Map<String, Set<PostId>> {
    val targetIds = target.mapTo(hashSetOf(), CodexItem::postId)
    return comparisons.mapValues { (_, items) -> items.mapTo(hashSetOf(), CodexItem::postId).apply { retainAll(targetIds) } }
}

fun codexCleaningReviewPosts(target: List<Post>, comparisons: List<List<CodexItem>>, copies: Set<PostId> = emptySet()): List<Post> {
    val held = comparisons.flatMapTo(hashSetOf()) { items -> items.map(CodexItem::postId) }
    val (exact, rest) = target.partition { it.id in held }
    return exact + rest.filter { it.id in copies }
}
