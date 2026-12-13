package com.theoriacodex.app.settings

import com.theoriacodex.domain.series.ExtensionAlerts
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedContent
import com.theoriacodex.app.ui.motion.depthTransform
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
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
import com.theoriacodex.data.repository.SettingToggles
import com.theoriacodex.data.storage.CorruptionRecovery
import kotlinx.coroutines.launch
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
    statistics: StatisticsSummary = StatisticsSummary(),
    storageSummary: String? = null,
    sites: SettingsSitesEntry? = null,
    backup: SettingsBackupEntry? = null,
    pictures: SettingsPicturesEntry? = null,
    statsActions: StatsActions = StatsActions(),
    wrapped: StatsWrappedEntry = StatsWrappedEntry(),
    diagnostics: SettingsDiagnosticsEntry? = null,
    storageTools: (@Composable () -> Unit)? = null,
    showSeries: Boolean = false,
    appLock: (@Composable () -> Unit)? = null,
    onClose: () -> Unit = {},
    closesFrom: SettingsPage = SettingsPage.HOME,
    onOpenExtensions: (() -> Unit)? = null,
    extensionAlerts: ExtensionAlerts = ExtensionAlerts(),
) {
    val openHome = { if (state.page == closesFrom) onClose() else onAction(SettingsAction.OpenPage(SettingsPage.HOME)) }
    var query by rememberSaveable { mutableStateOf(state.initialSearch) }
    val openPost = rememberPostOpener(statsActions.openPost)
    val choosingStatsFile = state.page == SettingsPage.STATS_COMPARE && state.statsComparison == null
    StatsFilePicker(choosingStatsFile, statsActions, onAction, openHome)
    BackHandler(enabled = state.page != SettingsPage.HOME, onBack = openHome)
    AnimatedContent(
        targetState = when {
            !choosingStatsFile -> state.page
            state.returnToStats -> SettingsPage.STATS
            else -> SettingsPage.HOME
        },
        transitionSpec = { depthTransform(forward = targetState != SettingsPage.HOME) },
        label = "Settings page",
    ) { page ->
        val activeStatistics = statistics.takeIf { it.profileId == state.activeProfile.profileId }
            ?: StatisticsSummary(profileId = state.activeProfile.profileId)
        when (page) {
            SettingsPage.HOME -> SettingsHome(
                state, activeStatistics, onAction, onClose, query, { query = it },
                SettingsFeatures(storageSummary, sites, backup, pictures, diagnostics != null, showSeries, appLock, onOpenExtensions, extensionAlerts),
            )
            SettingsPage.CONTROLS -> ControlsPage(state, onAction, openHome)
            SettingsPage.DOWNLOADS -> DownloadsPage(state, onAction, openHome)
            SettingsPage.SITES -> sites?.page?.invoke(
                openHome,
                BuiltInAccounts(
                    summary = { builtInAccountSummary(it, state.accounts) },
                    controls = { BuiltInAccountControls(it, state.accounts, onAction) },
                ),
            )
            SettingsPage.STORAGE -> StoragePage(state, onAction, storageTools, openHome)
            SettingsPage.BACKUP -> backup?.let { BackupPage(it, openHome) }
            SettingsPage.STATS -> StatsScreen(activeStatistics, openPost, openHome, wrapped, statsActions, state.openWrapped, onAction)
            SettingsPage.STATS_SHARE -> StatsSharePage(state, statistics.profiles, wrapped, statsActions, openPost, openHome)
            SettingsPage.STATS_COMPARE -> state.statsComparison?.let { theirs ->
                StatsComparePage(theirs, state, activeStatistics, wrapped, statsActions, openPost) {
                    onAction(SettingsAction.SetStatsComparison(null))
                    if (closesFrom == SettingsPage.STATS_COMPARE) onClose()
                }
            }
            SettingsPage.DIAGNOSTICS -> diagnostics?.let { DiagnosticsPage(it, openHome) }
            SettingsPage.PICTURE_TAGS -> pictures?.page?.invoke(openHome)
        }
    }
    SettingsChoiceSheet(state, onAction)
    ProfileDeleteDialog(state, onAction)
}

@Composable
private fun SettingsHome(
    state: SettingsUiState,
    statistics: StatisticsSummary,
    onAction: (SettingsAction) -> Unit,
    onClose: () -> Unit,
    query: String?,
    onQuery: (String?) -> Unit,
    features: SettingsFeatures,
) {
    var profileMenu by rememberSaveable { mutableStateOf(false) }
    var showAddProfile by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<RecommendationProfile?>(null) }
    val closeSearch = if (state.initialSearch == null) ({ onQuery(null) }) else onClose
    BackHandler(enabled = query != null, onBack = closeSearch)
    SettingsPageColumn {
        if (query != null) {
            SettingsSearchField(query, onQuery, closeSearch)
        } else {
            SettingsHeader(SettingDestinations.Home.title, onBack = onClose) {
                IconButton(onClick = { onQuery("") }) { Icon(Icons.Default.Search, "Search settings") }
            }
        }
        if (query.isNullOrBlank()) {
            SettingsGroup(null) {
                ProfileRow(state) { profileMenu = true }
                SettingsRowDivider()
                SettingsRow(
                    SettingDestinations.Stats.title, icon = Icons.Default.BarChart,
                    value = statistics.totalForegroundMs.takeIf { it > 0 }?.let(::formatStatsDuration),
                    onClick = { onAction(SettingsAction.OpenPage(SettingsPage.STATS)) },
                )
            }
            features.SettingsHomeGroups(state, onAction)
        } else {
            features.SettingsSearchResults(query, state, onAction) { profileMenu = true }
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

internal class SettingsFeatures(
    val storageSummary: String?,
    val sites: SettingsSitesEntry?,
    val backup: SettingsBackupEntry?,
    val pictures: SettingsPicturesEntry?,
    val showDiagnostics: Boolean,
    val showSeries: Boolean,
    val appLock: (@Composable () -> Unit)?,
    val onOpenExtensions: (() -> Unit)?,
    val extensionAlerts: ExtensionAlerts,
)

@Composable
private fun SettingsFeatures.SettingsHomeGroups(state: SettingsUiState, onAction: (SettingsAction) -> Unit) {
    val open = { page: SettingsPage -> onAction(SettingsAction.OpenPage(page)) }
    SettingsGroup("Sources") {
        if (sites != null) {
            SettingsRow(
                SettingDestinations.Sites.title, icon = Icons.Default.Public, value = sourceAccountsSummary(state.accounts),
                summary = sites.summary, onClick = { open(SettingsPage.SITES) },
            )
            SettingsRowDivider()
        }
        onOpenExtensions?.let {
            ExtensionsRow(extensionAlerts, it)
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
    SeriesSettingsGroup(state, showSeries, onAction)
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
        if (showDiagnostics) {
            SettingsRowDivider()
            SettingsRow(SettingDestinations.Diagnostics.title, icon = Icons.Default.BugReport, onClick = { open(SettingsPage.DIAGNOSTICS) })
        }
    }
}

@Composable
private fun SettingsFeatures.StorageSettingsGroup(state: SettingsUiState, open: (SettingsPage) -> Unit) {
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
private fun StatsFilePicker(choosing: Boolean, statsActions: StatsActions, onAction: (SettingsAction) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val currentOnBack by rememberUpdatedState(onBack)
    var launched by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        launched = false
        scope.launch {
            val file = uri?.let { statsActions.readFile(it.toString()) }
            if (file != null) onAction(SettingsAction.SetStatsComparison(file)) else currentOnBack()
        }
    }
    LaunchedEffect(choosing) {
        if (choosing && !launched) {
            launched = true
            picker.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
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
        text = "Delete profile \"${profile.name}\" with its likes and Codices? This cannot be undone.",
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

internal fun sourceAccountsSummary(accounts: SettingsAccountUiState): String {
    val configuredCount = listOf(
        accounts.pixivConnected,
        accounts.gelbooruConfigured,
        accounts.rule34XxxConfigured,
    ).count { it }
    return "$configuredCount connected"
}

internal fun cacheSummary(thumbnailCount: Int, fullImageCount: Int): String {
    val itemCount = thumbnailCount + fullImageCount
    return "$itemCount cached ${if (itemCount == 1) "item" else "items"}"
}
