package com.theoriacodex.app.ui.trails

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import com.theoriacodex.app.codex.SavedSearchFeedLoader
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.search.filterSearchResults
import com.theoriacodex.app.ui.AppRoute
import com.theoriacodex.app.ui.TheoriaShell
import com.theoriacodex.app.ui.findActivity
import com.theoriacodex.app.ui.launchViewer
import com.theoriacodex.app.ui.navigation.TrailOpener
import com.theoriacodex.app.ui.navigation.TrailOutcome
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.app.ui.routes.BrowsingMetadata
import com.theoriacodex.app.ui.routes.browsingMetadataOwner
import com.theoriacodex.app.viewer.CrumbTag
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.app.viewer.trailKey
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.adapter.CreatorPostsSourceAdapter
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal class TrailLevel(
    val label: String,
    val trailKey: String,
    val feed: TrailFeed,
    val tag: CrumbTag? = null,
    val replay: List<CrumbTag> = emptyList(),
)

internal class TrailHandoffViewModel : ViewModel() {
    private var pending: Pair<String, TrailLevel>? = null

    fun hand(sessionId: String, level: TrailLevel) {
        pending?.second?.feed?.close()
        pending = sessionId to level
    }

    fun claim(sessionId: String?): TrailLevel? = pending?.takeIf { it.first == sessionId }?.second?.also { pending = null }

    override fun onCleared() {
        pending?.second?.feed?.close()
    }
}

@Composable
internal fun rememberTrailHandoff(): TrailHandoffViewModel =
    viewModel(viewModelStoreOwner = LocalContext.current.findActivity() as ComponentActivity)

@Composable
internal fun rememberTrailOpener(shell: TheoriaShell): TrailOpener {
    val handoff = rememberTrailHandoff()
    val metadata = browsingMetadataOwner(shell.data)
    return remember(shell, handoff, metadata) {
        TrailOpener { request -> shell.openTrail(request, handoff) { metadata.state.value } }
    }
}

private suspend fun TheoriaShell.openTrail(
    request: TrailRequest,
    handoff: TrailHandoffViewModel,
    marks: () -> BrowsingMetadata?,
): TrailOutcome {
    val origin = navController.currentBackStackEntry
    val replay = origin?.savedStateHandle?.trailReplayAfter(request).orEmpty()
    val open: suspend (TrailRequest) -> TrailOutcome = { level -> openLevel(level, handoff, marks, origin, replay) }
    val opened = if (request is TrailRequest.Similar) {
        openSimilar(
            request, online = features.relatedPosts.supports(request.from.id.source),
            library = container.pictures?.likeness?.ready?.value == true, open = open,
        )
    } else {
        open(request)
    }
    origin?.savedStateHandle?.clearTrailReplay()
    return opened
}

internal suspend fun openSimilar(
    request: TrailRequest.Similar,
    online: Boolean,
    library: Boolean,
    open: suspend (TrailRequest) -> TrailOutcome,
    onlineTimeoutMs: Long = ONLINE_SIMILAR_TIMEOUT_MS,
): TrailOutcome {
    if (!library) return open(request)
    val fallback = TrailRequest.LibrarySimilar(request.from)
    if (!online) return open(fallback)
    val found = withTimeoutOrNull(onlineTimeoutMs) { open(request) } ?: TrailOutcome.Failed
    if (found == TrailOutcome.Opened) return found
    val saved = open(fallback)
    return when {
        saved == TrailOutcome.Opened -> saved
        TrailOutcome.Empty in listOf(found, saved) -> TrailOutcome.Empty
        else -> TrailOutcome.Failed
    }
}

private suspend fun TheoriaShell.openLevel(
    request: TrailRequest,
    handoff: TrailHandoffViewModel,
    marks: () -> BrowsingMetadata?,
    origin: NavBackStackEntry?,
    replay: List<CrumbTag>,
): TrailOutcome {
    val parent = routes.viewer.current?.session?.value?.searchVisibilityFilters
        ?.takeIf { origin?.destination?.route == AppRoute.Viewer } ?: SearchVisibilityFilters()
    val profile = activeProfileId()
    val spec = trailSpec(request, shellTrailSources(), parent) ?: return TrailOutcome.Failed
    val filters = if (request is TrailRequest.LibrarySimilar) {
        libraryTrailFilters(parent)
    } else {
        trailVisibilityFilters(parent, spec.query, System.currentTimeMillis())
    }
    val feed = TrailFeed("trail:${UUID.randomUUID()}", spec.pager, features.relatedPosts)
    var opened = false
    try {
        val posts = feed.start({ post -> data.fileMirrors.isCopy(post, request.from) }) { results -> results.visibleUnder(filters, marks()) }
            ?: return TrailOutcome.Failed
        val session = if (posts.isEmpty()) null else viewerRouteWorkflow.prepareResumableSession(
            ViewerSession(
                posts = posts,
                context = ViewerLaunchContext(feed.queryHash, 0, ViewerStreamSource.TRAIL, 0),
                liveSearchBinding = true,
                saveQuery = spec.query,
                searchVisibilityFilters = filters,
            ),
        )
        if (session != null) {
            if (!stillOver(origin, request.from)) throw CancellationException("The screen or post this trail was opened from is gone")
            if (activeProfileId() != profile) throw CancellationException("The profile changed while the trail opened")
            handoff.hand(session.sessionId, TrailLevel(spec.label, request.trailKey(), feed, request.crumbTag(), replay))
            launchViewer(session, saveContext = false, singleTop = false)
            opened = true
        }
    } finally {
        if (!opened) feed.close()
    }
    return if (opened) TrailOutcome.Opened else TrailOutcome.Empty
}

private fun TrailRequest.crumbTag(): CrumbTag? = (this as? TrailRequest.Tag)?.let { CrumbTag(it.tag, it.source) }

private fun List<Post>.visibleUnder(filters: SearchVisibilityFilters, marks: BrowsingMetadata?): List<Post> = filterSearchResults(
    results = this,
    filters = filters,
    likedPostIds = marks?.likedPostIds.orEmpty(),
    savedPostIds = marks?.savedPostIds.orEmpty(),
    watchedPostIds = marks?.watchedPostIds.orEmpty(),
)

private fun TheoriaShell.stillOver(origin: NavBackStackEntry?, from: Post): Boolean {
    if (navController.currentBackStackEntry !== origin) return false
    if (origin?.destination?.route != AppRoute.Viewer) return true
    return routes.viewer.current?.state?.value?.currentPage?.post?.id == from.id
}

private suspend fun TheoriaShell.activeProfileId(): String = data.settingsRepository.observeSettings().first().activeProfileId

internal suspend fun TheoriaShell.shellTrailSources(): TrailSources {
    val available = sources.availableSources.value
    val runtime = data.settingsRepository.observeSettings().first().runtime
    val tagLoader = SavedSearchFeedLoader(features.search).apply {
        updateEnvironment(available, runtime.copy(enabledSources = runtime.enabledSources.intersect(available)))
    }
    return object : TrailSources {
        override fun tag(query: Query) = tagTrailPager(tagLoader, query)
        override fun creator(creator: CreatorProfile) = (sources.registry.adapterFor(creator.source) as? CreatorPostsSourceAdapter)
            ?.takeIf { creator.source in available }
            ?.let { adapter -> creatorTrailPager(adapter, creator, data.fileMirrors::learn) }
        override fun similar(seed: Post) = similarTrailPager(features.relatedPosts, seed)
        override fun librarySimilar(seed: Post, filters: SearchVisibilityFilters) = container.pictures?.likeness?.takeIf { it.ready.value }
            ?.let { likeness -> librarySimilarTrailPager(likeness, seed, data.fileMirrors.copiesOf(seed), filters, data.codexRepository::getPost) }
        override fun termLimit(source: SourceKey) = sources.registry.adapterFor(source)?.capabilities?.searchTermLimit
    }
}

private const val ONLINE_SIMILAR_TIMEOUT_MS = 15_000L
