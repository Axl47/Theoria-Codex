package com.theoriacodex.app.settings

import com.theoriacodex.data.repository.SettingToggles
import com.theoriacodex.app.ui.ScreenBackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.IconButton
import com.theoriacodex.app.ui.components.SettingsTarget
import com.theoriacodex.app.ui.components.ActionMenuDivider
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.media.videoQualityLabel
import com.theoriacodex.app.statistics.StatisticsSummary
import com.theoriacodex.app.ui.components.ActionMenuRow
import com.theoriacodex.app.ui.components.ConfirmDialog
import com.theoriacodex.app.ui.components.NameEntryDialog
import com.theoriacodex.data.repository.RecommendationProfile
import com.theoriacodex.app.ui.components.ActionMenuSheet
import com.theoriacodex.data.repository.SettingDestinations
import com.theoriacodex.data.storage.CorruptionRecovery
import com.theoriacodex.app.ui.components.SettingsHeader
import com.theoriacodex.app.ui.components.SettingsGroup
import com.theoriacodex.app.ui.components.SettingsRowDivider
import com.theoriacodex.app.ui.components.SettingsRow
import com.theoriacodex.app.ui.components.SettingsPageColumn

private val STORAGE_TOGGLES = listOf(SettingToggles.KeepMediaOffline, SettingToggles.FindAnimationDurations)

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onAction: (SettingsAction) -> Unit,
    link: SettingsLink = SettingsLink(),
    statistics: StatisticsSummary = StatisticsSummary(),
    wrapped: StatsWrappedEntry = StatsWrappedEntry(),
    host: SettingsHost = SettingsHost(),
) {
    var sheet by rememberSaveable { mutableStateOf(link.sheet) }
    val openPost = rememberPostOpener(host.statsActions.openPost)
    val activeStatistics = statistics.takeIf { it.profileId == state.activeProfile.profileId }
        ?: StatisticsSummary(profileId = state.activeProfile.profileId)
    val onBack = host.onClose
    when (link.page) {
        SettingsPage.HOME -> SettingsHome(state, activeStatistics, onAction, link.search, { sheet = it }, host)
        SettingsPage.CONTROLS -> ControlsPage(state, onAction, onBack)
        SettingsPage.DOWNLOADS -> DownloadsPage(state, onAction, { sheet = SettingsSheet.DOWNLOAD_QUALITY }, onBack)
        SettingsPage.SITES -> host.sites?.page?.invoke(builtInAccounts(state.accounts, onAction))
        SettingsPage.STORAGE -> StoragePage(state, onAction, host.storageTools, onBack)
        SettingsPage.BACKUP -> host.backup?.let { BackupPage(it, onBack) }
        SettingsPage.STATS -> StatsScreen(
            activeStatistics, openPost, onBack, wrapped, host.statsActions,
            onShare = { year -> host.onOpen(SettingsLink(SettingsPage.STATS_SHARE, shareYear = year)) },
            onCompare = host.onCompareStats,
        )
        SettingsPage.STATS_SHARE -> StatsSharePage(link.shareYear, state, statistics.profiles, wrapped, host.statsActions, openPost, onBack)
        SettingsPage.STATS_COMPARE -> host.comparedStats?.let { theirs ->
            StatsComparePage(theirs, state, activeStatistics, wrapped, host.statsActions, openPost, onBack)
        }
        SettingsPage.DIAGNOSTICS -> host.diagnostics?.let { DiagnosticsPage(it, onBack) }
        SettingsPage.PICTURE_TAGS -> host.pictures?.page?.invoke(onBack)
    }
    sheet?.let { SettingsChoiceSheet(it, state, onAction) { sheet = null } }
    ProfileDeleteDialog(state, onAction)
}

@Composable
private fun SettingsHome(
    state: SettingsUiState,
    statistics: StatisticsSummary,
    onAction: (SettingsAction) -> Unit,
    initialSearch: String?,
    onSheet: (SettingsSheet) -> Unit,
    host: SettingsHost,
) {
    var query by rememberSaveable { mutableStateOf(initialSearch) }
    var profileMenu by rememberSaveable { mutableStateOf(false) }
    var showAddProfile by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<RecommendationProfile?>(null) }
    val closeSearch = if (initialSearch == null) ({ query = null }) else host.onClose
    ScreenBackHandler(enabled = query != null, onBack = closeSearch)
    SettingsPageColumn {
        if (query != null) {
            SettingsSearchField(query.orEmpty(), { query = it }, closeSearch)
        } else {
            SettingsHeader(SettingDestinations.Home.title, onBack = host.onClose) {
                IconButton(onClick = { query = "" }) { Icon(Icons.Default.Search, "Search settings") }
            }
        }
        if (query.isNullOrBlank()) {
            SettingsGroup(null) {
                ProfileRow(state) { profileMenu = true }
                SettingsRowDivider()
                SettingsRow(
                    SettingDestinations.Stats.title, icon = Icons.Default.BarChart,
                    value = statistics.activity.totalForegroundMs.takeIf { it > 0 }?.let(::formatStatsDuration),
                    onClick = { host.onOpen(SettingsLink(SettingsPage.STATS)) },
                )
            }
            host.SettingsHomeGroups(state, onAction, onSheet)
        } else {
            host.SettingsSearchResults(query.orEmpty(), state, onAction, onSheet) { profileMenu = true }
        }
    }
    if (showAddProfile) {
        NameEntryDialog(
            title = "New profile",
            initialName = "",
            onDismiss = { showAddProfile = false },
            onSave = { name ->
                onAction(SettingsAction.AddProfile(name))
                showAddProfile = false
            },
        )
    }
    renameTarget?.let { profile ->
        NameEntryDialog(
            title = "Rename profile",
            initialName = profile.name,
            onDismiss = { renameTarget = null },
            onSave = { name ->
                onAction(SettingsAction.RenameProfile(profile.profileId, name))
                renameTarget = null
            },
        )
    }
    if (profileMenu) {
        ProfileMenuSheet(state, onAction, { showAddProfile = true }, { renameTarget = state.activeProfile }) { profileMenu = false }
    }
}

@Composable
internal fun ProfileRow(state: SettingsUiState, onOpen: () -> Unit) {
    SettingsRow(
        SettingDestinations.Profile.title, icon = Icons.Default.Person,
        value = state.activeProfile.name, target = SettingsTarget.CHOICE, onClick = onOpen,
    )
}

@Composable
private fun SettingsHost.SettingsHomeGroups(state: SettingsUiState, onAction: (SettingsAction) -> Unit, onSheet: (SettingsSheet) -> Unit) {
    val open = { page: SettingsPage -> onOpen(SettingsLink(page)) }
    SettingsGroup("Sources") {
        if (sites != null) {
            SettingsRow(
                SettingDestinations.Sites.title, icon = Icons.Default.Public, value = sourceAccountsSummary(state.accounts),
                summary = sites.summary, onClick = { open(SettingsPage.SITES) },
            )
            SettingsRowDivider()
        }
        series?.let {
            ExtensionsRow(it.extensionAlerts, it.onOpenExtensions)
            SettingsRowDivider()
        }
        OpenLinksRow()
    }
    SettingsGroup("Viewing") {
        SettingsRow(SettingDestinations.Controls.title, icon = Icons.Default.TouchApp, onClick = { open(SettingsPage.CONTROLS) })
        pictures?.let {
            SettingsRowDivider()
            SettingsRow(SettingDestinations.PictureTags.title, icon = Icons.Default.ImageSearch, value = it.summary, onClick = {
                open(SettingsPage.PICTURE_TAGS)
            })
        }
    }
    SeriesSettingsGroup(state, series != null, onAction) { onSheet(SettingsSheet.SERIES_UPDATES) }
    StorageSettingsGroup(state, open)
    SettingsGroup("App") {
        appLock?.let {
            it()
            SettingsRowDivider()
        }
        SettingsRow(
            SettingDestinations.WhatsNew.title, icon = Icons.Default.NewReleases,
            onClick = { onAction(SettingsAction.OpenChangelog) },
        )
        if (diagnostics != null) {
            SettingsRowDivider()
            SettingsRow(SettingDestinations.Diagnostics.title, icon = Icons.Default.BugReport, onClick = { open(SettingsPage.DIAGNOSTICS) })
        }
    }
}

@Composable
private fun SettingsHost.StorageSettingsGroup(state: SettingsUiState, open: (SettingsPage) -> Unit) {
    SettingsGroup("Storage") {
        SettingsRow(
            SettingDestinations.Downloads.title, icon = Icons.Default.Download, value = videoQualityLabel(state.settings.cache.downloadQuality),
            onClick = { open(SettingsPage.DOWNLOADS) },
        )
        SettingsRowDivider()
        SettingsRow(
            SettingDestinations.Storage.title, icon = Icons.Default.Storage,
            value = storageSummary ?: cacheSummary(state.cacheSnapshot.thumbnailCount, state.cacheSnapshot.fullImageCount),
            onClick = { open(SettingsPage.STORAGE) },
        )
        backup?.let {
            SettingsRowDivider()
            val summary = it.summary
            SettingsRow(
                SettingDestinations.Backup.title, icon = Icons.Default.Backup,
                summary = summary?.takeIf { it.failed }?.text, summaryIsError = true,
                value = summary?.takeUnless { it.failed }?.text, onClick = { open(SettingsPage.BACKUP) },
            )
        }
    }
}

@Composable
private fun ProfileMenuSheet(
    state: SettingsUiState,
    onAction: (SettingsAction) -> Unit,
    onAdd: () -> Unit,
    onRenameProfile: () -> Unit,
    onDismiss: () -> Unit,
) {
    ActionMenuSheet(onDismiss) {
        state.settings.recommendationProfiles.forEach { profile ->
            val active = state.activeProfile.profileId == profile.profileId
            SettingsRow(
                profile.name, icon = Icons.Default.Person,
                value = if (active) "${state.activeProfileLikesCount} liked" else null,
                trailing = { if (active) Icon(Icons.Default.Check, "Selected", tint = MaterialTheme.colorScheme.primary) },
                onClick = {
                    onDismiss()
                    if (!active) onAction(SettingsAction.SetActiveProfile(profile.profileId))
                },
            )
        }
        ActionMenuDivider()
        ActionMenuRow(Icons.Default.Add, "New profile") {
            onDismiss()
            onAdd()
        }
        ActionMenuRow(Icons.Default.Edit, "Rename ${state.activeProfile.name}") {
            onDismiss()
            onRenameProfile()
        }
        ActionMenuRow(
            Icons.Default.Delete, "Delete ${state.activeProfile.name}",
            enabled = state.settings.recommendationProfiles.size > 1,
            tint = MaterialTheme.colorScheme.error,
        ) {
            onDismiss()
            onAction(SettingsAction.RequestRemoveProfile(state.activeProfile.profileId))
        }
    }
}

@Composable
private fun StoragePage(
    state: SettingsUiState,
    onAction: (SettingsAction) -> Unit,
    storageTools: (@Composable () -> Unit)?,
    onBack: () -> Unit,
) {
    SettingsPageColumn {
        SettingsHeader(SettingDestinations.Storage.title, onBack, SETTINGS_PATH)
        SettingsGroup(null) {
            STORAGE_TOGGLES.forEachIndexed { index, toggle ->
                if (index > 0) SettingsRowDivider()
                PreferenceSwitch(toggle, state, onAction)
            }
        }
        SettingsGroup(null) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (storageTools != null) {
                    storageTools()
                } else {
                    FallbackCacheControls(state, onAction)
                }
            }
        }
        if (state.recoveredStores.isNotEmpty()) {
            SettingsGroup("Recovered storage (${state.recoveredStores.size})") {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.recoveredStores.forEach { recovery ->
                        Text(recoveredStoreSummary(recovery), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun BackupPage(backup: SettingsBackupEntry, onBack: () -> Unit) {
    SettingsPageColumn {
        SettingsHeader(SettingDestinations.Backup.title, onBack, SETTINGS_PATH)
        SettingsGroup(null) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { backup.controls() }
        }
        backup.daily?.let { daily ->
            SettingsGroup("Daily backup") {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { daily() }
            }
        }
    }
}

@Composable
private fun FallbackCacheControls(state: SettingsUiState, onAction: (SettingsAction) -> Unit) {
    Text("Thumbnails: ${state.cacheSnapshot.thumbnailCount}")
    Text("Full images: ${state.cacheSnapshot.fullImageCount}")
    ExpandableSection("Clear cache", initiallyExpanded = false) {
        TextButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = { onAction(SettingsAction.ClearThumbnailCache) },
        ) { Text("Clear thumbnail cache") }
        TextButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = { onAction(SettingsAction.ClearFullImageCache) },
            enabled = state.cacheSnapshot.fullImageCount > 0,
        ) { Text("Clear full image cache") }
    }
}

@Composable
private fun ProfileDeleteDialog(state: SettingsUiState, onAction: (SettingsAction) -> Unit) {
    val profile = state.profileDeleteTargetId?.let { targetId ->
        state.settings.recommendationProfiles.firstOrNull { it.profileId == targetId }
    } ?: return
    ConfirmDialog(
        title = "Delete profile?",
        text = "Delete profile \"${profile.name}\" with its likes, Codices and stats? This cannot be undone.",
        confirmLabel = "Delete",
        onConfirm = { onAction(SettingsAction.ConfirmRemoveProfile) },
        onDismiss = { onAction(SettingsAction.DismissRemoveProfile) },
    )
}

internal fun recoveredStoreSummary(
    recovery: CorruptionRecovery,
): String = buildString {
    append(recovery.logicalStore.ifBlank { recovery.logicalFile.ifBlank { "Local storage" } })
    append(" was reset after unreadable local data was preserved (")
    append(recovery.byteCount)
    append(" bytes")
    if (recovery.sha256.isNotBlank()) {
        append(", checksum ")
        append(recovery.sha256.take(8))
    }
    append(").")
}

internal fun sourceAccountsSummary(accounts: SettingsAccountUiState): String? {
    val configuredCount = listOf(
        accounts.pixivConnected,
        accounts.gelbooruConfigured,
        accounts.rule34XxxConfigured,
    ).count { it }
    return when (configuredCount) {
        0 -> null
        1 -> "1 account"
        else -> "$configuredCount accounts"
    }
}

internal fun cacheSummary(thumbnailCount: Int, fullImageCount: Int): String {
    val itemCount = thumbnailCount + fullImageCount
    return "$itemCount cached ${if (itemCount == 1) "item" else "items"}"
}
