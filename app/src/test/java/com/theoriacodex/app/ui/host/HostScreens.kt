package com.theoriacodex.app.ui.host

import androidx.activity.compose.BackHandler
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.theoriacodex.app.appshell.ViewerSessionRetentionViewModel
import com.theoriacodex.app.media.MediaDurationAcquirer
import com.theoriacodex.app.media.MediaDurationCoordinator
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.CodexMorphScope
import com.theoriacodex.app.ui.codexMorph
import com.theoriacodex.app.ui.routes.ViewerRoute
import com.theoriacodex.app.ui.routes.ViewerRouteDependencies
import com.theoriacodex.app.ui.routes.ViewerRouteEffectCallbacks
import com.theoriacodex.app.ui.routes.ViewerRouteLiveSourceState
import com.theoriacodex.app.viewer.LocalViewerEntryId
import com.theoriacodex.app.viewer.LocalViewerReturnTransition
import com.theoriacodex.app.viewer.ViewerLaunchTarget
import com.theoriacodex.app.viewer.ViewerMediaPrefetcher
import com.theoriacodex.app.viewer.ViewerQueue
import com.theoriacodex.app.viewer.ViewerReturnLifetime
import com.theoriacodex.app.viewer.ViewerReturnOriginLifetime
import com.theoriacodex.app.viewer.ViewerReturnTransition
import com.theoriacodex.app.viewer.ViewerScreenCallbacks
import com.theoriacodex.app.viewer.ViewerScreenConfig
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.app.viewer.ViewerViewModel
import com.theoriacodex.app.viewer.singlePostResolver
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post

internal class ScreenModel(val saved: SavedStateHandle, private val onGone: () -> Unit) : ViewModel() {
    override fun onCleared() = onGone()
}

internal class HostScreens(val host: NavigationTestHost) {
    val models = mutableMapOf<String, ScreenModel>()
    val cleared = mutableListOf<String>()
    val lists = mutableMapOf<String, LazyListState>()
    val viewers = mutableMapOf<String, ViewerViewModel>()
    val drawn = mutableSetOf<String>()
    val events = mutableListOf<String>()
    val retention = ViewerSessionRetentionViewModel()
    val viewerReturn = ViewerReturnTransition()
    private val durations = MediaDurationCoordinator(MediaDurationAcquirer { error("Static post must not acquire duration") })

    fun post(name: String): Post = testPost(sourcePostId = name, preview = ImageRef(null, "/nonexistent/$name.jpg", "image/jpeg"), full = null)

    fun openViewer(name: String, singleTop: Boolean = false, grid: String = "feed") {
        val post = post(name)
        val reused = host.currentId.takeIf { singleTop && host.currentKind == Kind.VIEWER }
        retention.retain(ViewerSession(listOf(post), ViewerLaunchContext(name, 0, ViewerStreamSource.SEARCH, 0)))
        if (reused == null) viewerReturn.openedFrom(gridId = grid, post = post.id)
        viewerReturn.launching(listOf(post.id), reused?.let(ViewerLaunchTarget::ReusedRoot) ?: ViewerLaunchTarget.NewRoot)
        host.open(Kind.VIEWER, singleTop)
    }

    fun shownPost(id: String): String? = viewers[id]?.state?.value?.pages?.singleOrNull()?.post?.id?.sourcePostId

    @Composable
    fun Show() {
        MaterialTheme {
            SharedTransitionLayout(Modifier.fillMaxSize()) {
                CompositionLocalProvider(LocalViewerReturnTransition provides viewerReturn) {
                    host.Show { shown -> Screen(shown, this) }
                }
            }
        }
    }

    @Composable
    private fun Screen(shown: Shown, shared: SharedTransitionScope) {
        val id = shown.id
        models[id] = viewModel(key = "screen", factory = viewModelFactory { initializer { ScreenModel(createSavedStateHandle()) { cleared += id } } })
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        DisposableEffect(lifecycle) {
            val observer = LifecycleEventObserver { _, event -> events += "${shown.kind} $event" }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        DisposableEffect(id) {
            drawn += id
            onDispose { drawn -= id }
        }
        when (shown.kind) {
            Kind.VIEWER -> Viewer(shown)
            Kind.CODEX -> {
                BackHandler { host.back() }
                Box(
                    Modifier.fillMaxSize().codexMorph("codex", remember { CodexMorphScope(shared, shown.visibility) }).background(Color.Green).testTag("codex"),
                )
            }
            else -> {
                val list = rememberLazyListState()
                lists[id] = list
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(Modifier.fillMaxSize(), list) { items(200) { BasicText("${shown.kind} $it", Modifier.height(60.dp)) } }
                    if (shown.kind == Kind.HOME) Box(
                        Modifier.align(Alignment.TopStart).size(100.dp)
                            .codexMorph("codex", remember { CodexMorphScope(shared, shown.visibility) }).background(Color.Red).testTag("tile"),
                    )
                }
            }
        }
    }

    @Composable
    private fun Viewer(shown: Shown) {
        CompositionLocalProvider(LocalViewerEntryId provides shown.id) {
            ViewerReturnOriginLifetime(shown.id)
            ViewerReturnLifetime(shown.visibility) { host.currentKind != Kind.VIEWER }
            Box(Modifier.testTag("viewer-${shown.id}")) {
                ViewerRoute(
                    dependencies = ViewerRouteDependencies(
                        retention, singlePostResolver { _, _ -> null },
                        ViewerMediaPrefetcher { _, _, _, _, _ -> ViewerPrefetchResult(ViewerPrefetchOutcome.SKIPPED) },
                        durations, viewerQueue = ViewerQueue(), restoreSession = { null },
                    ),
                    config = ViewerScreenConfig(),
                    liveSourceState = ViewerRouteLiveSourceState(),
                    effectCallbacks = ViewerRouteEffectCallbacks(
                        onSavePost = { _, _ -> }, onDownloadMedia = {}, onToggleLike = {}, onOpenCreatorProfile = {}, onApplyTag = { _, _, _ -> },
                        onRecoverMedia = { _, _, _, _ -> null }, onLoadMore = {}, onDismiss = host::back, onRestorationUnavailable = {},
                    ),
                    screenCallbacks = ViewerScreenCallbacks(onGoToSearch = {}),
                    onOwnerChanged = { owner -> if (owner != null) viewers[shown.id] = owner },
                    returnEntryId = shown.id,
                )
            }
        }
    }
}
