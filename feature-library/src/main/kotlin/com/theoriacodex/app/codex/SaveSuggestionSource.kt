package com.theoriacodex.app.codex

import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.LibrarySnapshot
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.SettingsRepository
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class SaveSuggestionSource(
    codices: CodexRepository,
    settings: SettingsRepository,
    collection: CodexCollectionSource,
    private val relevance: CodexSaveRelevanceLoader,
    private val searchSaves: SearchSaveMemory,
    scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val activeProfile = settings.observeSettings().map { it.activeProfileId }.distinctUntilChanged()

    private val library: SharedFlow<SuggestionLibrary> =
        combine(activeProfile, codices.observeCodices()) {
                profileId, all -> profileId to all.filter { codexTakesSaves(it.codexId, profileId) }
            }
            .distinctUntilChanged()
            .flatMapLatest { (profileId, profileCodices) -> observeLibrary(codices, collection, profileId, profileCodices) }
            .flowOn(dispatcher)
            .shareIn(scope, SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000), replay = 1)

    suspend fun warm(): Unit = coroutineScope {
        launch { library.first() }
        relevance.warm()
    }

    fun observe(post: Post, query: Query?, limit: Int, hidden: Set<String> = emptySet()): Flow<SaveSuggestions> =
        combine(library, activeProfile, relevance.observe(listOf(post), query), searchSaves.observeSaves(query)) { library, profileId, scores, _ ->
            if (library.profileId != profileId) return@combine null
            val ranked = rankSaveTargets(
                library.codices.filterNot { it.codexId in hidden }, library.profileId, library.saved.codicesHolding(post.id), scores, searchSaves, query,
                library.saved.lastSavedAtByCodex,
            )
            val suggestion = { codex: Codex -> SaveSuggestion(codex.codexId, codex.name, library.covers[codex.codexId].orEmpty()) }
            SaveSuggestions(targets = ranked.suggestions.take(limit).map(suggestion), savedIn = ranked.savedIn?.let(suggestion))
        }.flowOn(dispatcher).filterNotNull().distinctUntilChanged()

    private fun observeLibrary(
        codices: CodexRepository,
        collection: CodexCollectionSource,
        profileId: String,
        profileCodices: List<Codex>,
    ): Flow<SuggestionLibrary> {
        if (profileCodices.isEmpty()) return flowOf(SuggestionLibrary(profileId, emptyList(), LibrarySnapshot.Empty, emptyMap()))
        val ids = profileCodices.mapTo(linkedSetOf(), Codex::codexId)
        val saved = codices.observeLibrarySnapshot(ProfileLibraryIds.libraryScope(profileId, ids)).retryingLibraryRead { emit(LibrarySnapshot.Empty) }
        val covers = collection.observe(ids).map { it.coverCandidates }.catch { emit(emptyMap()) }
        return combine(saved, covers) { snapshot, coverCandidates ->
            SuggestionLibrary(profileId, profileCodices, snapshot, coverCandidates)
        }
    }

    private class SuggestionLibrary(
        val profileId: String,
        val codices: List<Codex>,
        val saved: LibrarySnapshot,
        val covers: Map<String, List<CodexCoverCandidate>>,
    )
}
