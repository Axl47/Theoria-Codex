package com.theoriacodex.app.checks

import com.theoriacodex.app.codex.SavedSearchBranch
import com.theoriacodex.app.codex.SavedSearchFeedLoader
import com.theoriacodex.app.codex.SavedSearchNewPostsChecker
import com.theoriacodex.app.di.TheoriaAppContainer
import kotlinx.coroutines.flow.first

internal fun savedSearchChecker(container: TheoriaAppContainer, listingOnly: Boolean = false): SavedSearchNewPostsChecker {
    val loader = SavedSearchFeedLoader(container.features.search, listingOnly = listingOnly)
    val saved = container.data.savedSearches.observeSavedSearches()
    return SavedSearchNewPostsChecker(container.data.uiRestoreRepository, { saved.first() }) { entry ->
        val runtime = container.data.settingsRepository.observeSettings().first().runtime
        val sources = container.sources.availableSources.value
        loader.updateEnvironment(sources, runtime.copy(enabledSources = runtime.enabledSources.intersect(sources)))
        loader.load(SavedSearchBranch(entry), retry = false).takeIf { it.error == null }?.posts
    }
}
