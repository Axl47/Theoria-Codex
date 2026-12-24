package com.theoriacodex.app.ui

import com.theoriacodex.app.ui.backstack.showsSettings
import com.theoriacodex.app.ui.backstack.BackStackEntry
import com.theoriacodex.app.settings.SettingsLink
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.series.openExtensions
import com.theoriacodex.app.settings.AppLockRow
import com.theoriacodex.app.settings.SettingsAction
import com.theoriacodex.app.settings.SettingsHost
import com.theoriacodex.app.settings.SettingsPage
import com.theoriacodex.app.settings.SettingsSeriesEntry
import com.theoriacodex.app.settings.StatsActions
import com.theoriacodex.app.settings.rememberPictureTagsEntry
import com.theoriacodex.app.settings.rememberSettingsBackupEntry
import com.theoriacodex.app.settings.sites.rememberCustomSitesEntry
import com.theoriacodex.app.ui.routes.SettingsDestinationStateBoundary

@Composable
internal fun SettingsScreenDestination(shell: TheoriaShell, entry: BackStackEntry, link: SettingsLink) {
    val owner = shell.owners.settings
    if (link.page == SettingsPage.STATS_COMPARE) {
        val settings by owner.state.collectAsStateWithLifecycle()
        if (settings.statsComparison == null) return LeaveWhenOnTop(shell, entry)
    }
    SettingsDestinationStateBoundary(
        owner,
        link,
        SettingsHost(
            storageSummary = libraryStorageSummary(shell.transfers),
            sites = rememberCustomSitesEntry(shell, entry),
            backup = rememberSettingsBackupEntry(shell.transfers),
            pictures = shell.container.pictures?.let { rememberPictureTagsEntry(it, shell.container.applicationScope) },
            diagnostics = shell.diagnosticsEntry,
            series = shell.container.series?.let { series ->
                val alerts by series.extensionAlerts.collectAsStateWithLifecycle()
                SettingsSeriesEntry({ shell.openExtensions() }, alerts)
            },
            statsActions = remember(shell) {
                StatsActions(
                    openPost = shell::openStatisticsPost,
                    share = shell::shareStats,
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
            onClose = { shell.backStack.pop() },
            onOpen = shell::openSettings,
            onCompareStats = shell::compareStats,
        ),
    )
}

internal fun TheoriaShell.openSettings(link: SettingsLink = SettingsLink()) {
    if (!backStack.current.screen.showsSettings) owners.settings.onAction(SettingsAction.SettingsEntered)
    backStack.openSettingsPage(link)
}

internal fun TheoriaShell.openSites() = openSettings(SettingsLink(SettingsPage.SITES))
