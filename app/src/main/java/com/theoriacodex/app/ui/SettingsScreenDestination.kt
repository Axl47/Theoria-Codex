package com.theoriacodex.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.di.extensionAlertsOrNone
import com.theoriacodex.app.series.openExtensions
import com.theoriacodex.app.settings.AppLockRow
import com.theoriacodex.app.settings.SettingsAction
import com.theoriacodex.app.settings.SettingsHost
import com.theoriacodex.app.settings.SettingsPage
import com.theoriacodex.app.settings.SettingsSeriesEntry
import com.theoriacodex.app.settings.SettingsSheet
import com.theoriacodex.app.settings.StatsActions
import com.theoriacodex.app.settings.rememberPictureTagsEntry
import com.theoriacodex.app.settings.rememberSettingsBackupEntry
import com.theoriacodex.app.settings.sites.rememberCustomSitesEntry
import com.theoriacodex.app.ui.routes.SettingsDestinationStateBoundary
import kotlinx.coroutines.launch

@Composable
internal fun SettingsScreenDestination(shell: TheoriaShell) {
    val owner = shell.owners.settings
    val entryPage = rememberSaveable { owner.state.value.page }
    LaunchedEffect(owner) { owner.onAction(SettingsAction.SettingsEntered) }
    val seriesDependencies = shell.container.series
    val alerts by seriesDependencies.extensionAlertsOrNone.collectAsStateWithLifecycle()
    SettingsDestinationStateBoundary(
        owner,
        SettingsHost(
            storageSummary = libraryStorageSummary(shell.transfers),
            sites = rememberCustomSitesEntry(shell.container, shell.owners.siteChecks),
            backup = rememberSettingsBackupEntry(shell.transfers),
            pictures = shell.container.pictures?.let { rememberPictureTagsEntry(it, shell.container.applicationScope) },
            diagnostics = shell.diagnosticsEntry,
            series = seriesDependencies?.let { SettingsSeriesEntry({ shell.openExtensions() }, alerts) },
            statsActions = remember(shell) {
                StatsActions(
                    openPost = shell::openStatisticsPost,
                    share = shell::shareStats,
                    readFile = shell::readStatsFile,
                    previewPost = shell::previewStatisticsPost,
                    download = shell::downloadStats,
                    pixivUgoiraClient = shell.container.sources.pixivUgoiraClient,
                    openPosts = shell::openStatisticsPosts,
                    openCreator = shell::launchOpenCreator,
                    canOpenCreator = shell.features.creatorProfile::supports,
                    resolveLivePost = shell::refreshStatisticsPost,
                    recoverPostMedia = shell::recoverStatisticsMedia,
                )
            },
            storageTools = { LibraryTransferSettings(shell.transfers) },
            appLock = { AppLockRow() },
            onClose = { shell.navController.popBackStack() },
            closesFrom = entryPage,
        ),
    )
}

internal fun TheoriaShell.openSettings(
    page: SettingsPage = SettingsPage.HOME,
    sheet: SettingsSheet? = null,
    initialSearch: String? = null,
) {
    owners.settings.onAction(SettingsAction.OpenPage(page, sheet, initialSearch = initialSearch))
    showSettingsRoute()
}

internal fun TheoriaShell.showSettingsRoute() {
    scope.launch {
        awaitNavGraph()
        if (navigation.currentRoute != AppRoute.Settings) navController.navigate(AppRoute.Settings)
    }
}
