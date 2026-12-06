package com.theoriacodex.app.ui

import com.theoriacodex.app.recommend.codexLaneSeed
import com.theoriacodex.app.ui.components.FOR_YOU_FEED_FAB_CONTEXT
import com.theoriacodex.data.repository.CodexSortMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal fun TheoriaShell.moreLikeCodex(codexId: String) {
    scope.launch {
        val settings = data.settingsRepository.observeSettings().first()
        val codex = data.codexRepository.observeCodices().first().firstOrNull { it.codexId == codexId } ?: return@launch
        val posts = data.codexRepository.observeCodexPosts(codexId, CodexSortMode.NEWEST_SAVED).first()
        val enabled = features.forYou.availableSources(settings)
        val selected = feedFabRestoreRegistry.state(FOR_YOU_FEED_FAB_CONTEXT)?.source
        val seed = codexLaneSeed(
            settings.activeProfileId, codexId, codex.name, posts, features.tagAffinity.latest.value, enabled, enabled.firstOrNull { it.id == selected },
        )
        if (seed == null) return@launch toast("Not enough tags to match")
        features.forYou.launchCodexLane(seed)
        navigation.goToTab(TopLevelDestination.ForYou)
    }
}
