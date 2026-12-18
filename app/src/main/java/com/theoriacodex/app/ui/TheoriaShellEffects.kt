package com.theoriacodex.app.ui

import androidx.compose.runtime.withFrameNanos
import com.theoriacodex.app.ui.routes.codexCollectionOwner
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.theoriacodex.app.statistics.observeAppBackground
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.appshell.AppShellAction
import com.theoriacodex.app.appshell.AppShellEffect
import com.theoriacodex.app.appshell.AppShellUiState
import com.theoriacodex.app.appshell.IncomingUriKind
import com.theoriacodex.app.checks.InboxRequests
import com.theoriacodex.app.checks.NotificationAskEffect
import com.theoriacodex.app.series.SeriesNotificationActivity
import com.theoriacodex.app.codex.CodexCommandHost
import com.theoriacodex.app.codex.transfer.CodexImportHost
import com.theoriacodex.app.settings.SettingsAction
import com.theoriacodex.app.settings.SettingsEffect
import com.theoriacodex.app.ui.components.MutationFeedbackHost
import com.theoriacodex.app.ui.routes.CollectRouteEffects
import com.theoriacodex.app.ui.routes.PixivAuthorizationCallbackEffect
import com.theoriacodex.app.viewer.ViewerHostActivity
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
internal fun ShellOwnerHosts(shell: TheoriaShell) {
    val owners = shell.owners
    val snackbarHostState = shell.snackbarHostState
    LaunchedEffect(shell.feedFabRestoreRegistry) { shell.feedFabRestoreRegistry.load() }
    MutationFeedbackHost(shell.transfers.downloads.feedback, snackbarHostState)
    CollectRouteEffects(owners.savedSearches.effects) { snackbarHostState.showSnackbar(it) }
    MutationFeedbackHost(owners.postMutations.feedback, snackbarHostState)
    MutationFeedbackHost(shell.feedFabRestoreRegistry.feedback, snackbarHostState)
    LaunchedEffect(owners.codexSaves) {
        owners.codexSaves.effects.collect { message -> snackbarHostState.showSnackbar(message) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { shell.flushPendingWrites() }
    LaunchedEffect(shell.container) { shell.container.observeAppBackground(ProcessLifecycleOwner.get().lifecycle) }
    CodexCommandHost(owners.codexCommands, snackbarHostState) { deletedId ->
        if (shell.navController.currentBackStackEntry?.arguments?.getString("codexId") == deletedId) {
            shell.goToLibrary(LibrarySection.Codices)
        }
    }
    CodexImportHost(owners.codexImports, snackbarHostState) { host ->
        shell.container.customSites.requestSetup(host)
        owners.settings.onAction(SettingsAction.OpenCustomSites)
    }
}

@Composable
internal fun ShellStartupEffects(shell: TheoriaShell) {
    val appContext = shell.appContext
    val appShellOwner = shell.appShellOwner
    LaunchedEffect(shell.owners.settings) { shell.owners.settings.onAction(SettingsAction.RefreshAccounts) }
    AfterFirstFrame(shell.container) {
        shell.container.applicationScope.launch {
            runCatchingPreservingCancellation { shell.data.codexRepository.releaseOrphanedPosts() }
                .onFailure { Diagnostics.report("library", "Removed posts could not be released", it) }
        }
    }
    LaunchedEffect(appShellOwner) {
        appShellOwner.effects.collect { effect ->
            when (effect) {
                is AppShellEffect.UpdateFailed -> shell.toast(effect.message)
            }
        }
    }
    LaunchedEffect(appShellOwner, shell.container) {
        appShellOwner.beginStartup(
            shell.updates.updater, installedAppVersionCode(appContext), shell.updates.enabled,
        )
    }
}

@Composable
internal fun AfterFirstFrame(key: Any, action: () -> Unit) {
    LaunchedEffect(key) {
        withFrameNanos {}
        action()
    }
}

@Composable
internal fun ShellIncomingUriEffects(
    shell: TheoriaShell,
    appShellState: AppShellUiState,
    incomingUri: Uri?,
    onIncomingUriConsumed: (Uri) -> Unit,
) {
    val appContext = shell.appContext
    val appShellOwner = shell.appShellOwner
    LaunchedEffect(incomingUri) {
        val uri = incomingUri ?: return@LaunchedEffect
        shell.deliveries.accept(uri.toString(), shell.sources.pixivAuthController.isAuthorizationCallback(uri))
        onIncomingUriConsumed(uri)
    }
    val unclassified = appShellState.pendingIncomingUri?.takeIf { it.kind == IncomingUriKind.UNCLASSIFIED }
    LaunchedEffect(unclassified) {
        val pending = unclassified ?: return@LaunchedEffect
        appShellOwner.classifyIncomingUri(pending) { isCodexImportUri(appContext, pending.value.toUri()) }
    }
    val pendingPixivCallback = appShellState.pendingIncomingUri?.takeIf { it.kind == IncomingUriKind.PIXIV_AUTH_CALLBACK }
    PixivAuthorizationCallbackEffect(
        pending = pendingPixivCallback,
        sources = shell.sources,
        onConsumed = { pending -> appShellOwner.onAction(AppShellAction.ConsumeIncomingUri(pending)) },
        onCompleted = { failure -> shell.owners.settings.onAction(SettingsAction.PixivCallbackCompleted(failure)) },
    )
    val pendingCodexImport = appShellState.pendingIncomingUri?.takeIf { it.kind == IncomingUriKind.CODEX_IMPORT }
    LaunchedEffect(pendingCodexImport) {
        pendingCodexImport?.let(shell.deliveries::openFile)
    }
    LaunchedEffect(shell) {
        val customSites = shell.container.customSites
        customSites.linkAfterSetup.filterNotNull().collect { link ->
            customSites.clearLinkAfterSetup()
            shell.awaitNavGraph()
            shell.openExternalContent(link.toUri())
        }
    }
    val pendingExternalContent = appShellState.pendingIncomingUri?.takeIf { it.kind == IncomingUriKind.EXTERNAL_CONTENT }
    LaunchedEffect(pendingExternalContent) {
        val pending = pendingExternalContent ?: return@LaunchedEffect
        shell.deliveries.openLink(pending, awaitReady = { shell.awaitNavGraph() }) { shell.openExternalContent(it.toUri()) }
    }
    ShellSeriesNotificationEffect(shell)
    ShellInboxRequestEffect(shell)
    NotificationAskEffect(shell)
}

@Composable
private fun ShellInboxRequestEffect(shell: TheoriaShell) {
    LaunchedEffect(shell) {
        InboxRequests.requested.filter { it }.collect {
            shell.appShellOwner.onAction(AppShellAction.ExternalEntry)
            shell.awaitNavGraph()
            shell.data.librarySections.select(LibrarySection.Saved)
            shell.navigation.goToTab(TopLevelDestination.Library)
        }
    }
}

@Composable
private fun ShellSeriesNotificationEffect(shell: TheoriaShell) {
    LaunchedEffect(shell) {
        SeriesNotificationActivity.opened.filterNotNull().collect { link ->
            SeriesNotificationActivity.opened.value = null
            shell.appShellOwner.onAction(AppShellAction.ExternalEntry)
            shell.awaitNavGraph()
            shell.navController.navigate(AppRoute.series(link.series, link.entry))
        }
    }
}

@Composable
internal fun ShellUsageEffect(shell: TheoriaShell, currentRoute: String?, statisticsCodexId: String?) {
    val appUsageTracker = shell.features.appUsageTracker
    val homeTabRoute = shell.navigation.homeTabRoute
    val librarySection by shell.data.librarySections.section.collectAsStateWithLifecycle()
    val viewerSession = shell.routes.viewer.current?.session?.collectAsStateWithLifecycle()?.value
    val activeProfileId = shell.owners.settings.state.collectAsStateWithLifecycle().value.activeProfile.profileId
    val category = statisticsUsageCategory(currentRoute, homeTabRoute, librarySection, viewerSession)
    LaunchedEffect(appUsageTracker, activeProfileId, currentRoute, category, statisticsCodexId) {
        appUsageTracker.onCategoryChanged(category)
        if (currentRoute != AppRoute.Viewer) {
            val target = statisticsCodexId?.takeIf { currentRoute == AppRoute.CodexDetail }?.let { codexId ->
                val name = com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation {
                    shell.data.codexRepository.observeCodex(codexId).first()?.name
                }.getOrNull()
                com.theoriacodex.data.repository.CodexUsageTarget(codexId, codexName = name)
            }
            appUsageTracker.onCodexTargetChanged(target)
        }
    }
}

@Composable
internal fun PagerScrollFocusEffect(pagerState: PagerState) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(pagerState.isScrollInProgress) {
        if (pagerState.isScrollInProgress) {
            focusManager.clearFocus(force = true)
            keyboard?.hide()
        }
    }
}

@Composable
internal fun ShellFollowAndSettingsEffects(shell: TheoriaShell) {
    val appContext = shell.appContext
    val owners = shell.owners
    val codexCollection = codexCollectionOwner(shell.data)
    CollectRouteEffects(owners.follows.messages) { message -> shell.toast(message) }
    CollectRouteEffects(owners.settings.effects) { effect ->
        when (effect) {
            is SettingsEffect.OpenExternalUri -> openInBrowser(appContext, effect.uri)
            is SettingsEffect.ShowMessage -> Toast.makeText(
                appContext,
                effect.message,
                if (effect.long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT,
            ).show()
            SettingsEffect.ShowChangelog -> shell.appShellOwner.openWhatsNew(shell.updates.updater)
            SettingsEffect.ThumbnailCacheCleared -> codexCollection.thumbnailCacheCleared()
            SettingsEffect.NavigateToSettings -> shell.showSettingsRoute()
        }
    }
}

@Composable
internal fun HomeTabEffects(shell: TheoriaShell, currentRoute: String?) {
    val navigation = shell.navigation
    val pagerState = navigation.pagerState
    val onHome = currentRoute == AppRoute.Home
    var homeTabRestoreComplete by remember { mutableStateOf(false) }
    var persistedHomeTabRoute by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(currentRoute) {
        if (!onHome) return@LaunchedEffect
        pagerState.scrollToRoute(navigation.homeTabRoute)
        homeTabRestoreComplete = true
    }
    LaunchedEffect(currentRoute, homeTabRestoreComplete, pagerState.currentPage, pagerState.isScrollInProgress) {
        if (!onHome || !homeTabRestoreComplete || pagerState.isScrollInProgress) return@LaunchedEffect
        val route = TopLevelDestination.entries[pagerState.currentPage.coerceIn(0, TopLevelDestination.entries.lastIndex)].route
        navigation.homeTabRoute = route
        if (persistedHomeTabRoute != route) {
            shell.data.homeTabs.save(route)
            persistedHomeTabRoute = route
        }
    }
}

internal suspend fun PagerState.scrollToRoute(route: String) {
    val targetIndex = TopLevelDestination.entries.indexOfFirst { destination -> destination.route == route }.coerceAtLeast(0)
    if (targetIndex != currentPage) scrollToPage(targetIndex)
}

@Composable
internal fun ShellPlatformEffects(shell: TheoriaShell, currentRoute: String?) {
    val hostContext = LocalContext.current
    val hostActivity = remember(hostContext) { hostContext.findActivity() }
    val orientationLock by remember(shell) {
        shell.data.settingsRepository.observeSettings().map { it.viewer.orientationLock }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(null)
    TheoriaAppPlatformEffects(
        hostActivity = hostActivity,
        viewerActive = currentRoute == AppRoute.Viewer,
        viewerRotation = (hostActivity as? ViewerHostActivity)?.viewerRotation,
        orientationLock = orientationLock,
        orientation = LocalConfiguration.current.orientation,
    )
}
