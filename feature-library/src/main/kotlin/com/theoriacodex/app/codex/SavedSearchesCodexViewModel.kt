package com.theoriacodex.app.codex

import com.theoriacodex.domain.model.PostId
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.theoriacodex.app.related.RelatedPostsLoading
import com.theoriacodex.app.related.UnsupportedRelatedPostsLoader
import com.theoriacodex.app.search.SearchCoordinator
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.CacheRepository
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.replayKey
import com.theoriacodex.app.post.FileMirrorIndex
import com.theoriacodex.domain.model.SourceKey

fun isVirtualCodex(id: String) = id == FOLLOWED_CODEX_ID || id == SAVED_SEARCHES_CODEX_ID

class SavedSearchesCodexViewModel(
    private val loader: SavedSearchFeedLoader,
    cache: CacheRepository,
    relatedPostsLoader: RelatedPostsLoading = UnsupportedRelatedPostsLoader,
    keptPage: KeptShelfPage = KeptShelfPage.None,
    fileMirrors: FileMirrorIndex = FileMirrorIndex(),
) : ViewModel(), LiveCodexFeedOwner {
    private val feed = LiveCodexFeedController<SavedSearchBranch>(viewModelScope, loader::load,
        cacheCover = { post -> cache.cacheNamedThumbnail(SAVED_SEARCHES_CODEX_ID, post) },
        relatedPostsLoader = relatedPostsLoader,
        keptPage = keptPage,
        learnKept = fileMirrors::learn,
    )
    override val state = feed.state
    override val relatedState = feed.relatedState
    override val related = feed.related
    private var entries: List<SavedSearchEntry> = emptyList()
    private var available: Set<SourceKey>? = null
    private var runtime: com.theoriacodex.data.repository.SourceRuntimeSettings? = null
    private var profileId: String? = null

    fun synchronize(selected: List<SavedSearchEntry>, settings: AppSettings, sources: Set<SourceKey>,
        sort: CodexSortMode = CodexSortMode.NEWEST_SAVED, usage: Map<String, CodexUsage> = emptyMap(),
        durations: Map<PostId, Long> = emptyMap(), profileId: String? = null) {
        feed.updateSort(sort, usage, durations)
        loader.updateEnvironment(sources, settings.runtime.copy(
            enabledSources = settings.runtime.enabledSources.intersect(sources),
        ))
        val changed = selected.map { it.id to it.search } != entries.map { it.id to it.search } ||
            sources != available || settings.runtime != runtime || profileId != this.profileId
        entries = selected
        available = sources
        runtime = settings.runtime
        this.profileId = profileId
        if (!changed) return
        val enabled = settings.runtime.enabledSources.intersect(sources)
        val key = profileId?.let { KeptShelfKey(it, selected.map { entry -> "${entry.id}\t${entry.search.replayKey()}" }.sorted().joinToString("\n")) }
        feed.reset(entries.map(::SavedSearchBranch), key) { it.id.source in enabled }
    }

    override fun keptScrolled() = feed.keptScrolled()

    override fun refresh() = feed.reload(entries.map(::SavedSearchBranch))
    override fun loadMore() = feed.loadMore()
    override fun retry() = feed.retry(entries.map(::SavedSearchBranch))

    companion object {
        fun factory(
            coordinator: SearchCoordinator,
            cache: CacheRepository,
            relatedPostsLoader: RelatedPostsLoading,
            keptPage: KeptShelfPage,
            fileMirrors: FileMirrorIndex,
        ) = viewModelFactory {
            initializer {
                SavedSearchesCodexViewModel(SavedSearchFeedLoader(coordinator), cache, relatedPostsLoader, keptPage, fileMirrors)
            }
        }
    }
}
