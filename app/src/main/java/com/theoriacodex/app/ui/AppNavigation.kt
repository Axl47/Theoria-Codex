package com.theoriacodex.app.ui

import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesId
import android.net.Uri
import androidx.compose.animation.AnimatedContentScope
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
import androidx.activity.compose.BackHandler
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.navigation.NavType
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.navArgument
import com.theoriacodex.app.viewer.LocalViewerEntryId
import com.theoriacodex.app.viewer.ViewerCoveredLifecycle
import com.theoriacodex.app.viewer.ViewerReturnLifetime
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.ui.motion.TheoriaMotion
import com.theoriacodex.app.ui.navigation.TriageMode
import com.theoriacodex.app.ui.navigation.TriageRequest
import com.theoriacodex.app.ui.trails.isTrailLevel
import com.theoriacodex.app.ui.trails.viewerForkFadeIn
import com.theoriacodex.app.ui.trails.viewerForkFadeOut
import com.theoriacodex.app.series.ExtensionsSubpage
import com.theoriacodex.app.series.SeriesPageLink
import com.theoriacodex.app.series.SharedEntryFocus
import com.theoriacodex.app.statistics.StatisticsUsageCategory
import com.theoriacodex.app.viewer.ViewerSeries
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.StatisticsRepository
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import kotlinx.coroutines.flow.first

internal object AppRoute {
    const val Home = "home"
    const val BranchSearch = "branch-search"
    const val CreatorProfile = "creator-profile"
    const val Viewer = "viewer"
    const val CodexDetail = "codex/detail/{codexId}"
    const val LibrarySearch = "library-search/{profileId}"
    const val Settings = "settings-screen"

    const val Extensions = "extensions?page={page}"

    const val SharedExtensions = "extensions-shared?page={page}&addRepo={addRepo}&extension={extension}"

    fun extensions(page: ExtensionsSubpage? = null, addRepo: String? = null, extension: String? = null): String =
        (if (addRepo == null && extension == null) "extensions" else "extensions-shared") +
            query("page" to page?.name, "addRepo" to addRepo, "extension" to extension)

    const val Series = "series?source={source}&address={address}&entry={entry}"

    const val SeriesSourceResults = "series-genre?source={source}&genre={genre}&query={query}"

    fun seriesGenre(source: SourceKey, genre: String): String = "series-genre" + query("source" to source.id, "genre" to genre)

    fun seriesSource(source: SourceKey, search: String): String = "series-genre" + query("source" to source.id, "query" to search)

    const val SharedSeries = "series-shared?source={source}&address={address}&entry={entry}" +
        "&sharedEntry={sharedEntry}&sharedNumber={sharedNumber}&sharedPage={sharedPage}&sharedAt={sharedAt}&link={link}&sharedWeb={sharedWeb}"

    fun series(id: SeriesId, entry: String? = null, shared: SharedEntryFocus? = null, link: SeriesPageLink? = null): String =
        (if (shared == null && link == null) "series" else "series-shared") + query(
            "source" to id.source.id,
            "address" to id.address,
            "entry" to entry,
            "sharedEntry" to shared?.entryAddress,
            "sharedNumber" to shared?.entryNumber?.toString(),
            "sharedPage" to shared?.page?.toString(),
            "sharedAt" to shared?.positionSeconds?.toString(),
            "link" to link?.let { "1" },
            "sharedWeb" to link?.webUrl,
        )

    private fun query(vararg params: Pair<String, String?>): String =
        params.filter { it.second != null }.joinToString("&") { (key, value) -> "$key=${Uri.encode(value)}" }.let { if (it.isEmpty()) "" else "?$it" }

    const val Triage = "triage/{source}?feedKey={feedKey}&removes={removes}&alsoIn={alsoIn}"

    fun codexDetail(codexId: String): String {
        return "codex/detail/$codexId"
    }

    fun librarySearch(profileId: String): String = "library-search/${Uri.encode(profileId)}"

    fun triage(request: TriageRequest): String {
        val removal = request.mode as? TriageMode.RemoveFromCodex
        val alsoIn = removal?.alsoIn.orEmpty().joinToString(TRIAGE_ID_SEPARATOR)
        return "triage/${request.source.name}?feedKey=${Uri.encode(request.feedKey)}&removes=${removal != null}&alsoIn=${Uri.encode(alsoIn)}"
    }

    const val TRIAGE_ID_SEPARATOR = ","
}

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

private typealias ScreenTransitionScope = AnimatedContentTransitionScope<NavBackStackEntry>

private val ScreenTransitionScope.betweenViewers: Boolean
    get() = initialState.destination.route == AppRoute.Viewer && targetState.destination.route == AppRoute.Viewer

private fun ScreenTransitionScope.screenEnter(): EnterTransition = when {
    betweenViewers -> viewerForkFadeIn()
    targetState.destination.route == AppRoute.Viewer -> EnterTransition.None
    targetState.destination.route == AppRoute.CodexDetail -> codexEnterTransition()
    else -> pushEnterTransition()
}

private fun ScreenTransitionScope.screenExit(): ExitTransition = when {
    betweenViewers -> viewerForkFadeOut()
    targetState.destination.route == AppRoute.Viewer -> ExitTransition.None
    targetState.destination.route == AppRoute.CodexDetail -> codexUnderneathExit()
    else -> pushExitTransition()
}

private fun ScreenTransitionScope.screenPopEnter(): EnterTransition = when {
    betweenViewers -> viewerForkFadeIn()
    initialState.destination.route == AppRoute.Viewer -> EnterTransition.None
    initialState.destination.route == AppRoute.CodexDetail -> codexUnderneathEnter()
    else -> popEnterTransition()
}

private fun ScreenTransitionScope.screenPopExit(): ExitTransition = when {
    initialState.destination.route == AppRoute.Viewer ->
        if (betweenViewers || initialState.isTrailLevel()) viewerForkFadeOut() else ExitTransition.None
    initialState.destination.route == AppRoute.CodexDetail -> codexExitTransition()
    else -> popExitTransition()
}

@Composable
internal fun TheoriaScreenHost(
    navController: NavHostController,
    startDestination: String,
    modifier: Modifier = Modifier,
    builder: NavGraphBuilder.() -> Unit,
) {
    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier,
        enterTransition = { screenEnter() },
        exitTransition = { screenExit() },
        popEnterTransition = { screenPopEnter() },
        popExitTransition = { screenPopExit() },
        predictivePopEnterTransition = { screenPopEnter() },
        predictivePopExitTransition = { screenPopExit() },
        builder = builder,
    )
}

internal fun NavGraphBuilder.opaqueScreen(
    route: String,
    arguments: List<NamedNavArgument> = emptyList(),
    reachesBottomEdge: Boolean = false,
    content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit,
) {
    composable(route, arguments) { entry ->
        val inset = if (reachesBottomEdge) Modifier else Modifier.padding(screenBottomInsets.asPaddingValues())
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).then(inset), propagateMinConstraints = true) {
            this@composable.content(entry)
        }
    }
}

internal fun NavGraphBuilder.codexScreen(
    navController: NavHostController,
    sharedScope: SharedTransitionScope,
    content: @Composable BoxScope.(NavBackStackEntry, codexId: String) -> Unit,
) {
    composable(
        route = AppRoute.CodexDetail,
        arguments = listOf(navArgument("codexId") { type = NavType.StringType }),
    ) { entry ->
        BackHandler { navController.popBackStack() }
        val codexId = requireNotNull(entry.arguments?.getString("codexId"))
        val codexMorph = remember { CodexMorphScope(sharedScope, this) }
        Box(
            Modifier.fillMaxSize().codexMorph(codexId, codexMorph).background(MaterialTheme.colorScheme.background)
                .padding(screenBottomInsets.asPaddingValues()),
        ) { content(entry, codexId) }
    }
}

internal fun NavGraphBuilder.viewerScreen(
    navController: NavHostController,
    content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit,
) {
    composable(AppRoute.Viewer) { entry ->
        val top by navController.currentBackStackEntryAsState()
        val covered = top.let { it != null && it.id != entry.id && it.destination.route in viewerCovers }
        CompositionLocalProvider(LocalViewerEntryId provides entry.id) {
            ViewerReturnLifetime(this) { navController.currentDestination?.route != AppRoute.Viewer && !entry.isTrailLevel() }
            ViewerCoveredLifecycle(covered) {
                Box(Modifier.padding(screenBottomInsets.asPaddingValues()), propagateMinConstraints = true) {
                    this@composable.content(entry)
                }
            }
        }
    }
}

private val viewerCovers = setOf(AppRoute.Viewer, AppRoute.BranchSearch)

@Composable
internal fun RecordCodexEntryEffect(
    entry: NavBackStackEntry,
    profileId: String,
    codexId: String,
    statistics: StatisticsRepository,
    codices: CodexRepository? = null,
    codexName: String? = null,
) {
    LaunchedEffect(entry, profileId, codexId, statistics) {
        val resolvedName = codexName ?: codices?.let { repo ->
            runCatchingPreservingCancellation { repo.observeCodex(codexId).first()?.name }.getOrNull()
        }
        runCatchingPreservingCancellation { statistics.recordCodexEntry(profileId, codexId, resolvedName) }
    }
}

internal fun statisticsUsageCategory(
    currentRoute: String?,
    homeTabRoute: String,
    librarySection: LibrarySection,
    viewerSession: ViewerSession? = null,
): StatisticsUsageCategory? = when (currentRoute) {
    AppRoute.Viewer -> when (viewerSession?.series) {
        is ViewerSeries.Reading -> StatisticsUsageCategory.READING
        is ViewerSeries.Watching -> StatisticsUsageCategory.ANIME
        null -> StatisticsUsageCategory.WATCHING
    }
    AppRoute.CreatorProfile, AppRoute.BranchSearch -> StatisticsUsageCategory.BROWSING
    AppRoute.CodexDetail, AppRoute.LibrarySearch -> StatisticsUsageCategory.CODEX
    AppRoute.Home -> when (homeTabRoute) {
        TopLevelDestination.Search.route,
        TopLevelDestination.ForYou.route,
        -> StatisticsUsageCategory.BROWSING
        TopLevelDestination.Library.route ->
            if (librarySection == LibrarySection.History) StatisticsUsageCategory.BROWSING else StatisticsUsageCategory.CODEX
        else -> null
    }
    else -> null
}
