package com.theoriacodex.app.ui

import com.theoriacodex.app.ui.backstack.visitStart
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.TargetedFlingBehavior
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.scene.NavigationBackHandler
import androidx.navigation3.scene.SinglePaneSceneStrategy
import androidx.navigation3.scene.rememberNavigationEventState
import androidx.navigation3.scene.rememberSceneState
import androidx.navigationevent.compose.NavigationEventState
import androidx.navigation3.scene.SceneState
import androidx.navigation3.scene.SceneInfo
import androidx.navigationevent.NavigationEventTransitionState
import com.theoriacodex.app.viewer.LocalViewerEntryId
import com.theoriacodex.app.viewer.ViewerReturnLifetime
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.ViewModelStoreProvider
import androidx.lifecycle.viewmodel.navigation3.ViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavMetadataKey
import androidx.navigation3.runtime.get
import androidx.navigation3.runtime.metadata
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.Scene
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import androidx.savedstate.compose.LocalSavedStateRegistryOwner
import com.theoriacodex.app.ui.backstack.AppBackStack
import com.theoriacodex.app.ui.backstack.AppScreen
import com.theoriacodex.app.ui.backstack.BackStackEntry
import com.theoriacodex.app.ui.backstack.CoveredLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.ui.motion.TheoriaMotion
import com.theoriacodex.app.ui.trails.isTrailLevel
import com.theoriacodex.app.ui.trails.viewerForkFadeIn
import com.theoriacodex.app.ui.trails.viewerForkFadeOut
import com.theoriacodex.app.statistics.StatisticsUsageCategory
import com.theoriacodex.app.viewer.ViewerSeries
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.StatisticsRepository
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import kotlinx.coroutines.flow.first

@Composable
internal fun topLevelPagerFling(state: PagerState): TargetedFlingBehavior =
    PagerDefaults.flingBehavior(state = state, snapPositionalThreshold = TheoriaMotion.PAGE_COMMIT_FRACTION)

internal fun tabShown(tab: TopLevelDestination, targetPage: Int, settledPage: Int): Boolean =
    tab.ordinal.let { it == targetPage || it == settledPage }

internal enum class TabTap { Reselect, LetFinish, Move }

internal fun tabTap(tab: TopLevelDestination, targetPage: Int, settledPage: Int, scrolling: Boolean): TabTap = when {
    scrolling -> if (tab.ordinal == targetPage) TabTap.LetFinish else TabTap.Move
    tab.ordinal == settledPage -> TabTap.Reselect
    else -> TabTap.Move
}

internal fun tabSwipeEnabled(settledPage: Int, forYouGrid: Boolean): Boolean =
    settledPage != TopLevelDestination.ForYou.ordinal || forYouGrid

private val screenSlide = tween<IntOffset>(TheoriaMotion.SCREEN_MS)

private fun pushEnterTransition(): EnterTransition = slideInHorizontally(screenSlide) { it }
private fun pushExitTransition(): ExitTransition = slideOutHorizontally(screenSlide) { -it }
private fun popEnterTransition(): EnterTransition = slideInHorizontally(screenSlide) { -it }
private fun popExitTransition(): ExitTransition = slideOutHorizontally(screenSlide) { it }

private val screenFade = tween<Float>(TheoriaMotion.SCREEN_MS)

private fun codexEnterTransition(): EnterTransition = fadeIn(screenFade)
private fun codexExitTransition(): ExitTransition = fadeOut(screenFade)
private fun codexUnderneathExit(): ExitTransition = ExitTransition.None
private fun codexUnderneathEnter(): EnterTransition = EnterTransition.None

private typealias ScreenTransitionScope = AnimatedContentTransitionScope<Scene<BackStackEntry>>

private object EntryKey : NavMetadataKey<BackStackEntry>

private val Map<String, Any>.shown get() = checkNotNull(this[EntryKey]) { "Every screen is built with its back stack entry" }

private val ScreenTransitionScope.from get() = initialState.entries.last().metadata.shown
private val ScreenTransitionScope.to get() = targetState.entries.last().metadata.shown

private val ScreenTransitionScope.betweenViewers: Boolean
    get() = from.screen == AppScreen.Viewer && to.screen == AppScreen.Viewer

private fun ScreenTransitionScope.screenEnter(): EnterTransition = when {
    betweenViewers -> viewerForkFadeIn()
    to.screen == AppScreen.Viewer -> EnterTransition.None
    to.screen is AppScreen.CodexDetail -> codexEnterTransition()
    else -> pushEnterTransition()
}

private fun ScreenTransitionScope.screenExit(): ExitTransition = when {
    betweenViewers -> viewerForkFadeOut()
    to.screen == AppScreen.Viewer -> ExitTransition.None
    to.screen is AppScreen.CodexDetail -> codexUnderneathExit()
    else -> pushExitTransition()
}

private fun ScreenTransitionScope.screenPopEnter(): EnterTransition = when {
    betweenViewers -> viewerForkFadeIn()
    from.screen == AppScreen.Viewer -> EnterTransition.None
    from.screen is AppScreen.CodexDetail -> codexUnderneathEnter()
    else -> popEnterTransition()
}

private fun ScreenTransitionScope.screenPopExit(): ExitTransition = when {
    from.screen == AppScreen.Viewer ->
        if (betweenViewers || from.isTrailLevel()) viewerForkFadeOut() else ExitTransition.None
    from.screen is AppScreen.CodexDetail -> codexExitTransition()
    else -> popExitTransition()
}

@Composable
internal fun TheoriaScreenHost(
    stack: AppBackStack,
    sharedScope: SharedTransitionScope,
    modifier: Modifier = Modifier,
    content: @Composable (BackStackEntry) -> Unit,
) {
    val activity = LocalContext.current.findActivity() as ViewModelStoreOwner
    val stores = remember(activity) { ViewModelStoreProvider(activity, "screens") }
    val composed = rememberSaveableStateHolder()
    DisposableEffect(stack, stores, composed) {
        val release = { id: String ->
            stores.clearKey(id)
            composed.removeState(id)
        }
        stack.releaseClosed(release)
        onDispose { stack.releaseClosed(release) }
    }
    val entries = rememberDecoratedNavEntries(
        stack.entries,
        listOf(
            rememberSaveableStateHolderNavEntryDecorator(composed),
            remember { SavedValuesDecorator() },
            remember(stores) { ViewModelStoreNavEntryDecorator(stores) },
            remember(stack) { CoveredDecorator(stack) },
        ),
    ) { entry -> NavEntry(entry, entry.id, metadata { put(EntryKey, entry) }) {
        ScreenFrame(stack, entry, sharedScope, Modifier.touchedOnlyOnTop(stack, entry)) { content(entry) }
    } }
    val scenes = rememberSceneState(entries, listOf(SinglePaneSceneStrategy())) { stack.pop() }
    val gesture = rememberNavigationEventState(scenes)
    CloseScreenOnBack(stack, scenes, gesture)
    CompositionLocalProvider(LocalScreenStores provides stores) {
        NavDisplay(
            scenes,
            gesture,
            modifier,
            transitionSpec = { screenEnter() togetherWith screenExit() },
            popTransitionSpec = { screenPopEnter() togetherWith screenPopExit() },
            predictivePopTransitionSpec = { screenPopEnter() togetherWith screenPopExit() },
        )
    }
}

private val LocalScreenStores = staticCompositionLocalOf<ViewModelStoreProvider> { error("Screens are drawn by TheoriaScreenHost") }

@Composable
internal fun rememberVisitOwner(entry: BackStackEntry): ViewModelStoreOwner {
    val start = remember(entry) { entry.visitStart }
    return rememberViewModelStoreOwner(start.id, LocalScreenStores.current, savedStateRegistryOwner = start.savedState)
}

@Composable
private fun CloseScreenOnBack(stack: AppBackStack, scenes: SceneState<BackStackEntry>, gesture: NavigationEventState<SceneInfo<BackStackEntry>>) {
    val swiping = gesture.transitionState is NavigationEventTransitionState.InProgress
    val shown = stack.current.id
    val lastShown = remember { LastShown(shown) }
    val swiped = remember(swiping) { lastShown.id.takeIf { swiping } }
    SideEffect { lastShown.id = shown }
    NavigationBackHandler(scenes, gesture) { stack.backFrom(swiped ?: shown) }
}

private class LastShown(var id: String)

private class SavedValuesDecorator : NavEntryDecorator<BackStackEntry>(
    decorate = { entry ->
        CompositionLocalProvider(LocalSavedStateRegistryOwner provides entry.metadata.shown.savedState) { entry.Content() }
    },
)

private class CoveredDecorator(stack: AppBackStack) : NavEntryDecorator<BackStackEntry>(
    onPop = stack::released,
    decorate = { entry ->
        val transition = LocalNavAnimatedContentScope.current.transition
        val arriving = transition.targetState == EnterExitState.Visible && transition.currentState != EnterExitState.Visible
        val viewer = entry.metadata.shown.screen == AppScreen.Viewer || stack.current.screen == AppScreen.Viewer
        val covered = remember(stack, entry.contentKey) { { stack.covers(entry.contentKey as String) } }
        CompositionLocalProvider(LocalScreenCovered provides covered) {
            CoveredLifecycle(!arriving && viewer && covered()) { entry.Content() }
        }
    },
)

private fun Modifier.touchedOnlyOnTop(stack: AppBackStack, entry: BackStackEntry): Modifier = pointerInput(stack, entry.id) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (stack.current.id != entry.id) event.changes.forEach { it.consume() }
        }
    }
}

@Composable
private fun ScreenFrame(stack: AppBackStack, entry: BackStackEntry, sharedScope: SharedTransitionScope, touches: Modifier, content: @Composable () -> Unit) {
    val inset = Modifier.padding(screenBottomInsets.asPaddingValues())
    val background = Modifier.background(MaterialTheme.colorScheme.background)
    when (val screen = entry.screen) {
        AppScreen.Viewer -> key(entry.revision) {
            CompositionLocalProvider(LocalViewerEntryId provides entry.id) {
                ViewerReturnLifetime(LocalNavAnimatedContentScope.current) { stack.current.screen != AppScreen.Viewer && !entry.isTrailLevel() }
                Box(touches.then(inset), propagateMinConstraints = true) { content() }
            }
        }
        is AppScreen.CodexDetail -> {
            ScreenBackHandler { stack.backFrom(entry.id) }
            Box(touches.fillMaxSize().codexMorph(screen.codexId, rememberCodexMorph(sharedScope)).then(background).then(inset)) { content() }
        }
        AppScreen.Home -> Box(touches.fillMaxSize().then(background), propagateMinConstraints = true) { content() }
        else -> Box(touches.fillMaxSize().then(background).then(inset), propagateMinConstraints = true) { content() }
    }
}

@Composable
internal fun rememberCodexMorph(sharedScope: SharedTransitionScope): CodexMorphScope {
    val visibility = LocalNavAnimatedContentScope.current
    return remember(sharedScope, visibility) { CodexMorphScope(sharedScope, visibility) }
}

@Composable
internal fun RecordCodexEntryEffect(
    entry: BackStackEntry,
    profileId: String,
    codexId: String,
    statistics: StatisticsRepository,
    codices: CodexRepository? = null,
    codexName: String? = null,
) {
    LaunchedEffect(entry, profileId, codexId, statistics) {
        if (entry.marks.visitedCodex == codexId) return@LaunchedEffect
        val resolvedName = codexName ?: codices?.let { repo ->
            runCatchingPreservingCancellation { repo.observeCodex(codexId).first()?.name }.getOrNull()
        }
        runCatchingPreservingCancellation { statistics.recordCodexEntry(profileId, codexId, resolvedName) }
            .onSuccess { entry.marks = entry.marks.copy(visitedCodex = codexId) }
    }
}

internal fun statisticsUsageCategory(
    screen: AppScreen,
    homeTabRoute: String,
    librarySection: LibrarySection,
    viewerSession: ViewerSession? = null,
): StatisticsUsageCategory? = when (screen) {
    AppScreen.Viewer -> when (viewerSession?.series) {
        is ViewerSeries.Reading -> StatisticsUsageCategory.READING
        is ViewerSeries.Watching -> StatisticsUsageCategory.ANIME
        null -> StatisticsUsageCategory.WATCHING
    }
    is AppScreen.Creator, is AppScreen.BranchSearch -> StatisticsUsageCategory.BROWSING
    is AppScreen.CodexDetail, is AppScreen.LibrarySearch -> StatisticsUsageCategory.CODEX
    AppScreen.Home -> when (homeTabRoute) {
        TopLevelDestination.Search.route,
        TopLevelDestination.ForYou.route,
        -> StatisticsUsageCategory.BROWSING
        TopLevelDestination.Library.route ->
            if (librarySection == LibrarySection.History) StatisticsUsageCategory.BROWSING else StatisticsUsageCategory.CODEX
        else -> null
    }
    else -> null
}
