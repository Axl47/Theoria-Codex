package com.theoriacodex.app.ui

import com.theoriacodex.app.codex.CODEX_READ_FAILED
import com.theoriacodex.app.codex.CodexMembers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import com.theoriacodex.app.recommend.CodexLaneSeed
import com.theoriacodex.app.recommend.codexLaneSeed
import com.theoriacodex.app.ui.components.FOR_YOU_FEED_FAB_CONTEXT
import com.theoriacodex.app.ui.components.sourceIds
import com.theoriacodex.domain.coroutines.SoleJob
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first

internal class CodexLaneRequest(
    val profileId: String,
    val codexId: String,
    val name: String,
    val displayed: List<Post>?,
    val selectedSourceIds: Set<String>,
)

internal class CodexLaneLauncher(
    scope: CoroutineScope,
    private val activeProfileId: () -> String,
    private val enabledSources: suspend () -> List<SourceKey>,
    private val storedPosts: suspend (String) -> List<Post>,
    private val publish: (CodexLaneSeed) -> Unit,
    private val toast: (String) -> Unit,
    private val showForYou: () -> Unit,
) {
    private val job = SoleJob(scope)

    fun launch(request: CodexLaneRequest) = job.launchReplacing {
        var excluded = false
        val posts = request.displayed ?: runCatchingPreservingCancellation { storedPosts(request.codexId) }.getOrNull()
        val seed = posts?.let {
            runCatchingPreservingCancellation {
                val enabled = enabledSources()
                fun seed(sources: Collection<SourceKey>, selected: Set<SourceKey>) =
                    codexLaneSeed(request.profileId, request.codexId, request.name, posts, sources, selected)
                seed(enabled, enabled.filterTo(mutableSetOf()) { it.id in request.selectedSourceIds })
                    .also { excluded = it == null && seed(posts.map { post -> post.id.source }.distinct(), emptySet()) != null }
            }.getOrNull()
        }
        ensureActive()
        if (activeProfileId() != request.profileId) return@launchReplacing
        if (posts == null) return@launchReplacing toast(CODEX_READ_FAILED)
        if (seed == null) {
            return@launchReplacing toast(if (excluded) "This Codex's sources are off in For You" else "Not enough tags to match")
        }
        publish(seed)
        showForYou()
    }
}

internal fun TheoriaShell.codexLaneLauncher() = CodexLaneLauncher(
    scope = scope,
    activeProfileId = { owners.settings.state.value.activeProfile.profileId },
    enabledSources = { features.forYou.availableSources(data.settingsRepository.observeSettings().first()) },
    storedPosts = { codexId -> codexMembers().posts(codexId) },
    publish = features.forYou::launchCodexLane,
    toast = ::toast,
    showForYou = { navigation.goToTab(TopLevelDestination.ForYou) },
)

internal fun TheoriaShell.moreLikeCodex(codexId: String, name: String, displayed: List<Post>?) {
    codexLane.launch(
        CodexLaneRequest(
            owners.settings.state.value.activeProfile.profileId, codexId, name, displayed,
            feedFabRestoreRegistry.state(FOR_YOU_FEED_FAB_CONTEXT)?.sourceIds.orEmpty(),
        ),
    )
}

internal fun TheoriaShell.codexMembers() = CodexMembers(
    data.codexRepository,
    data.settingsRepository.observeSettings().map { it.creatorAliases }.distinctUntilChanged(),
    features.pictureTags,
    features.pictureLikeness,
)
