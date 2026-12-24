package com.theoriacodex.app.ui.trails

import com.theoriacodex.app.ui.backstack.AppScreen
import com.theoriacodex.app.ui.backstack.BackStackEntry
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.app.vision.libraryScope
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.codex.SavedSearchFeedLoader
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.search.filterSearchResults
import com.theoriacodex.app.ui.TheoriaShell
import com.theoriacodex.app.ui.findActivity
import com.theoriacodex.app.ui.launchViewer
import com.theoriacodex.app.ui.navigation.TrailOpener
import com.theoriacodex.app.ui.navigation.trailKey
import com.theoriacodex.app.ui.navigation.TrailOutcome
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.app.ui.routes.BrowsingMetadata
import com.theoriacodex.app.ui.routes.browsingMetadataOwner
import com.theoriacodex.app.viewer.CrumbTag
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.adapter.CreatorPostsSourceAdapter
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.MediaFilter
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
    val origin = backStack.current
    val replay = origin.trailReplayAfter(request)
    val library = libraryScope(activeProfileId(), data.codexRepository)
    val open: suspend (TrailRequest) -> TrailOutcome = { level -> openLevel(level, handoff, marks, Origin(origin, replay, library)) }
    val opened = if (request is TrailRequest.Similar) {
        openSimilar(
            request, online = features.relatedPosts.supports(request.from.id.source),
            library = { features.pictureLikeness.ready.value }, open = open,
        )
    } else {
        open(request)
    }
    origin.clearTrailReplay()
    return opened
}

internal suspend fun openSimilar(
    request: TrailRequest.Similar,
    online: Boolean,
    library: () -> Boolean,
    open: suspend (TrailRequest) -> TrailOutcome,
    onlineTimeoutMs: Long = ONLINE_SIMILAR_TIMEOUT_MS,
): TrailOutcome {
    val fallback = TrailRequest.LibrarySimilar(request.from)
    if (!online) return open(if (library()) fallback else request)
    val found = if (library()) withTimeoutOrNull(onlineTimeoutMs) { open(request) } ?: TrailOutcome.Failed else open(request)
    return if (found == TrailOutcome.Opened || !library()) found else open(fallback)
}

private class Origin(val entry: BackStackEntry, val replay: List<CrumbTag>, val library: LibraryScope)

private suspend fun TheoriaShell.openLevel(
    request: TrailRequest,
    handoff: TrailHandoffViewModel,
    marks: () -> BrowsingMetadata?,
    origin: Origin,
): TrailOutcome {
    val parent = routes.viewer.current?.session?.value?.searchVisibilityFilters
        ?.takeIf { origin.entry.screen == AppScreen.Viewer } ?: SearchVisibilityFilters()
    val spec = trailSpec(request, shellTrailSources(origin.library), parent) ?: return TrailOutcome.Failed
    val filters = if (request is TrailRequest.LibrarySimilar) {
        libraryTrailFilters(parent)
    } else {
        trailVisibilityFilters(parent, spec.query, System.currentTimeMillis())
    }
    val feed = TrailFeed("trail:${UUID.randomUUID()}", spec.pager, features.relatedPosts.within(filters.wantedMedia()))
    var opened = false
    channelStart.cancel()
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
            val launched = launchViewer(session, saveContext = false, singleTop = false) {
                (stillOver(origin.entry, request.from) && activeProfileId() == origin.library.profileId).also { current ->
                    if (current) handoff.hand(session.sessionId, TrailLevel(spec.label, request.trailKey(), feed, request.crumbTag(), origin.replay))
                }
            }
            if (!launched) throw CancellationException("The screen, post or profile this trail was opened from changed")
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

private fun TheoriaShell.stillOver(origin: BackStackEntry, from: Post): Boolean {
    if (backStack.current !== origin) return false
    if (origin.screen != AppScreen.Viewer) return true
    return routes.viewer.current?.state?.value?.currentPage?.post?.id == from.id
}

private fun TheoriaShell.activeProfileId(): String = owners.settings.state.value.activeProfile.profileId

internal suspend fun TheoriaShell.shellTrailSources(library: LibraryScope? = null): TrailSources {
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
        override fun similar(seed: Post, media: MediaFilter) = similarTrailPager(features.relatedPosts, seed, media)
        override fun librarySimilar(seed: Post, filters: SearchVisibilityFilters) = library?.takeIf { features.pictureLikeness.ready.value }
            ?.let { scope -> librarySimilarTrailPager(features.pictureLikeness, seed, scope, filters, data.codexRepository::getPost, data.fileMirrors) }
        override fun termLimit(source: SourceKey) = sources.registry.adapterFor(source)?.capabilities?.searchTermLimit
    }
}

private const val ONLINE_SIMILAR_TIMEOUT_MS = 15_000L
