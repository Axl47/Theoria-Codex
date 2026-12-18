package com.theoriacodex.app.settings

import androidx.compose.runtime.Composable
import com.theoriacodex.app.backup.AutoBackupSummary
import com.theoriacodex.app.diagnostics.DiagnosticSection
import com.theoriacodex.app.statistics.StatsShareFile
import com.theoriacodex.app.statistics.WrappedRecap
import com.theoriacodex.app.viewer.PixivUgoiraClient
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.CacheSnapshot
import com.theoriacodex.data.repository.ForYouBlacklistEntry
import com.theoriacodex.data.repository.RecommendationProfile
import com.theoriacodex.data.repository.SettingChoice
import com.theoriacodex.data.repository.SettingToggle
import com.theoriacodex.data.storage.CorruptionRecovery
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.SubtitleAdjustment
import com.theoriacodex.domain.series.ExtensionAlerts

enum class SettingsPage { HOME, CONTROLS, DOWNLOADS, SITES, STORAGE, BACKUP, STATS, STATS_SHARE, STATS_COMPARE, DIAGNOSTICS, PICTURE_TAGS }

enum class SettingsSheet(val parent: SettingsPage) {
    DOWNLOAD_QUALITY(SettingsPage.DOWNLOADS),
    SERIES_UPDATES(SettingsPage.HOME),
}

class BuiltInAccounts(val summary: (SourceKey) -> String?, val controls: @Composable (SourceKey) -> Unit)

class StatsActions(
    val openPost: suspend (PostId) -> Unit = {},
    val share: suspend (StatsShareFile) -> Unit = {},
    val readFile: suspend (document: String) -> StatsShareFile? = { null },
    val previewPost: suspend (PostId) -> Post? = { null },
    val download: suspend (StatsShareFile) -> Unit = {},
    val pixivUgoiraClient: PixivUgoiraClient? = null,
    val openPosts: suspend (List<PostId>, Int) -> Unit = { ids, index -> ids.getOrNull(index)?.let { openPost(it) } },
    val openCreator: (CreatorProfile) -> Unit = {},
    val canOpenCreator: (CreatorProfile) -> Boolean = { true },
    val resolveLivePost: suspend (PostId) -> Post? = previewPost,
    val recoverPostMedia: (suspend (Post, ImageRef) -> Post?)? = null,
)

class StatsWrappedEntry(
    val state: WrappedStatsEntryState = WrappedStatsEntryState(),
    val loadRecap: suspend (year: Int) -> WrappedRecap? = { null },
    val loadYearShare: suspend (year: Int) -> YearShareBundle? = { null },
)

class SettingsDiagnosticsEntry(
    val build: suspend (Set<DiagnosticSection>) -> String,
    val share: suspend (String) -> Unit,
    val download: suspend (String) -> Unit,
    val clear: suspend () -> Unit,
)

class SettingsHost(
    val storageSummary: String? = null,
    val sites: SettingsSitesEntry? = null,
    val backup: SettingsBackupEntry? = null,
    val pictures: SettingsPicturesEntry? = null,
    val diagnostics: SettingsDiagnosticsEntry? = null,
    val series: SettingsSeriesEntry? = null,
    val statsActions: StatsActions = StatsActions(),
    val storageTools: (@Composable () -> Unit)? = null,
    val appLock: (@Composable () -> Unit)? = null,
    val onClose: () -> Unit = {},
    val closesFrom: SettingsPage = SettingsPage.HOME,
)

class SettingsSeriesEntry(val onOpenExtensions: () -> Unit, val extensionAlerts: ExtensionAlerts = ExtensionAlerts())

class SettingsSitesEntry(val summary: String, val page: @Composable (onBack: () -> Unit, accounts: BuiltInAccounts) -> Unit)

class SettingsPicturesEntry(val summary: String, val page: @Composable (onBack: () -> Unit) -> Unit)

class SettingsBackupEntry(val summary: AutoBackupSummary?, val daily: (@Composable () -> Unit)? = null, val controls: @Composable () -> Unit)

data class SettingsAccountUiState(
    val pixivStatusLabel: String = "Not connected",
    val pixivConnected: Boolean = false,
    val gelbooruUserIdInput: String = "",
    val gelbooruApiKeyInput: String = "",
    val gelbooruConfigured: Boolean = false,
    val gelbooruStatusLabel: String = "Not configured",
    val rule34XxxUserIdInput: String = "",
    val rule34XxxApiKeyInput: String = "",
    val rule34XxxConfigured: Boolean = false,
    val rule34XxxStatusLabel: String = "Not configured",
    val mutationsEnabled: Boolean = false,
    val showRecoveryDialog: Boolean = false,
    val pixivSignInPending: Boolean = false,
) {
    val pixivStatusText: String
        get() = if (pixivSignInPending && mutationsEnabled && !pixivConnected) PIXIV_AWAITING_SIGN_IN else pixivStatusLabel

    val pixivConnectEnabled: Boolean
        get() = mutationsEnabled && !pixivConnected && pixivStatusText != PIXIV_AWAITING_SIGN_IN
}

internal const val PIXIV_AWAITING_SIGN_IN = "Awaiting authorization callback..."

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val activeProfile: RecommendationProfile = settings.recommendationProfiles.first(),
    val activeProfileLikesCount: Int = 0,
    val activeProfileBlacklist: List<ForYouBlacklistEntry> = emptyList(),
    val availableSources: List<SourceKey> = emptyList(),
    val cacheSnapshot: CacheSnapshot = CacheSnapshot(thumbnailCount = 0, fullImageCount = 0),
    val page: SettingsPage = SettingsPage.HOME,
    val sheet: SettingsSheet? = null,
    val initialSearch: String? = null,
    val accounts: SettingsAccountUiState = SettingsAccountUiState(),
    val profileDeleteTargetId: String? = null,
    val recoveredStores: List<CorruptionRecovery> = emptyList(),
    val statsComparison: StatsShareFile? = null,
    val returnToStats: Boolean = false,
    val statsShareYear: Int? = null,
    val openWrapped: OpenWrappedRecap? = null,
)

data class OpenWrappedRecap(val recap: WrappedRecap, val page: Int = 0)

private val STATS_ACTIONS = setOf(SettingsPage.STATS_SHARE, SettingsPage.STATS_COMPARE)

internal fun SettingsUiState.openingPage(action: SettingsAction.OpenPage): SettingsUiState {
    val handingBack = returnToStats && action.page == SettingsPage.HOME && action.sheet == null
    val target = if (handingBack) SettingsPage.STATS else action.page
    val handingOff = target in STATS_ACTIONS && action.fromStats
    return copy(
        page = target,
        sheet = action.sheet?.takeIf { target == it.parent },
        initialSearch = action.initialSearch,
        returnToStats = handingOff,
        statsComparison = null,
        statsShareYear = action.statsShareYear.takeIf { target == SettingsPage.STATS_SHARE },
        openWrapped = openWrapped?.takeIf { handingOff || target == SettingsPage.STATS },
    )
}

internal fun SettingsUiState.settingComparison(file: StatsShareFile?): SettingsUiState {
    return copy(
        statsComparison = file,
        page = when {
            file != null -> SettingsPage.STATS_COMPARE
            returnToStats -> SettingsPage.STATS
            else -> SettingsPage.HOME
        },
        sheet = null,
        statsShareYear = null,
        returnToStats = file != null && returnToStats,
        openWrapped = openWrapped?.takeIf { returnToStats },
    )
}

sealed interface SettingsAction {
    data class OpenPage(
        val page: SettingsPage,
        val sheet: SettingsSheet? = null,
        val statsShareYear: Int? = null,
        val fromStats: Boolean = false,
        val initialSearch: String? = null,
    ) : SettingsAction
    data class SetStatsComparison(val file: StatsShareFile?) : SettingsAction
    data class SetOpenWrapped(val recap: WrappedRecap?) : SettingsAction
    data class SetWrappedPage(val page: Int) : SettingsAction
    data class SetActiveProfile(val profileId: String) : SettingsAction
    data class AddProfile(val name: String) : SettingsAction
    data class RenameProfile(val profileId: String, val name: String) : SettingsAction
    data class RequestRemoveProfile(val profileId: String) : SettingsAction
    data object DismissRemoveProfile : SettingsAction
    data object ConfirmRemoveProfile : SettingsAction
    data class RemoveBlacklistEntry(val source: SourceKey, val tags: List<String>) : SettingsAction
    data class SetEnabledSources(val sources: Set<SourceKey>) : SettingsAction
    data class SetSourceWeights(val sources: Set<SourceKey>, val weights: Map<SourceKey, Double>) : SettingsAction
    data class SetToggle(val toggle: SettingToggle, val enabled: Boolean) : SettingsAction

    data class SetChoice<T>(val choice: SettingChoice<T>, val value: T) : SettingsAction {
        fun applyTo(settings: AppSettings): AppSettings = choice.write(settings, value)
    }
    data class SetCommentOrder(val order: com.theoriacodex.domain.model.CommentOrder) : SettingsAction
    data class AdjustSubtitleSize(val adjustment: SubtitleAdjustment) : SettingsAction
    data class SetViewerPlaybackMode(val mode: com.theoriacodex.domain.model.ViewerPlaybackMode) : SettingsAction

    data class SetViewerOrientationLock(val lock: com.theoriacodex.domain.model.ViewerOrientation?) : SettingsAction
    data object ClearThumbnailCache : SettingsAction
    data object ClearFullImageCache : SettingsAction
    data object OpenChangelog : SettingsAction
    data object ConnectPixiv : SettingsAction
    data object DisconnectPixiv : SettingsAction
    data class SetGelbooruUserId(val value: String) : SettingsAction
    data class SetGelbooruApiKey(val value: String) : SettingsAction
    data object SaveGelbooruCredentials : SettingsAction
    data object ClearGelbooruCredentials : SettingsAction
    data class SetRule34XxxUserId(val value: String) : SettingsAction
    data class SetRule34XxxApiKey(val value: String) : SettingsAction
    data object SaveRule34XxxCredentials : SettingsAction
    data object ClearRule34XxxCredentials : SettingsAction
    data object RefreshAccounts : SettingsAction
    data class PixivCallbackCompleted(val errorMessage: String? = null) : SettingsAction
    data class PixivSignInPending(val pending: Boolean) : SettingsAction
    data object DismissCredentialRecovery : SettingsAction
    data object ResetCredentialStore : SettingsAction

    data object OpenCustomSites : SettingsAction
    data object SettingsEntered : SettingsAction
}

sealed interface SettingsEffect {
    data class OpenExternalUri(val uri: String) : SettingsEffect
    data class ShowMessage(val message: String, val long: Boolean = false) : SettingsEffect
    data object ShowChangelog : SettingsEffect
    data object ThumbnailCacheCleared : SettingsEffect
    data object NavigateToSettings : SettingsEffect
}
