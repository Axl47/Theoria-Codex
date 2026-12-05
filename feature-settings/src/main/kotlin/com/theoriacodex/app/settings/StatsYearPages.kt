package com.theoriacodex.app.settings

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.theoriacodex.app.statistics.ProfileStatistics
import com.theoriacodex.app.statistics.StatisticsSummary
import com.theoriacodex.app.statistics.shareOverall
import com.theoriacodex.app.statistics.StatsShareFile
import com.theoriacodex.app.statistics.StatsShareOverall
import com.theoriacodex.app.statistics.StatsShareRecap
import com.theoriacodex.app.statistics.buildStatsShareRecap
import com.theoriacodex.app.statistics.hasShareableActivity
import com.theoriacodex.app.statistics.shareOverallForProfiles
import com.theoriacodex.app.ui.components.SettingsHeader
import com.theoriacodex.app.ui.components.SettingsPageColumn
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun StatsSharePage(
    state: SettingsUiState,
    profiles: List<ProfileStatistics>,
    wrapped: StatsWrappedEntry,
    actions: StatsActions,
    onOpenPost: (PostId) -> Unit,
    onBack: () -> Unit,
) {
    val year = state.statsShareYear
    if (year != null) {
        YearStatsSharePage(year, wrapped.loadYearShare, state.activeProfile.profileId, actions, onOpenPost, onBack)
    } else {
        StatsSharePreview(profiles, state.activeProfile.profileId, actions, onOpenPost, onBack)
    }
}

@Composable
internal fun StatsComparePage(
    theirs: StatsShareFile,
    state: SettingsUiState,
    activeStatistics: StatisticsSummary,
    wrapped: StatsWrappedEntry,
    actions: StatsActions,
    onOpenPost: (PostId) -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val year = theirs.year
    if (year != null) {
        YearStatsComparisonPage(
            theirs, year, wrapped.loadYearShare, state.activeProfile.profileId, state.availableSources, actions.previewPost, onOpenPost, onClose,
        )
    } else {
        StatsComparisonScreen(
            activeStatistics.codices, activeStatistics.shareOverall(), theirs, state.availableSources, actions.previewPost, onOpenPost, onClose,
        )
    }
}

@Composable
internal fun YearStatsSharePage(
    year: Int,
    loadYearShare: suspend (Int) -> YearShareBundle?,
    activeProfileId: String,
    actions: StatsActions,
    onOpenPost: (PostId) -> Unit,
    onBack: () -> Unit,
) {
    val bundle by produceState<YearShareBundle?>(null, year) {
        value = null
        value = runCatchingPreservingCancellation { loadYearShare(year) }.getOrNull()
    }
    val loaded = bundle?.takeIf { it.year == year }
    if (loaded == null) {
        SettingsPageColumn { SettingsHeader("Share $year stats", onBack, SETTINGS_PATH) }
        return
    }
    StatsSharePreview(loaded.profiles, activeProfileId, actions, onOpenPost, onBack, year, loaded.recapInputs)
}

@Composable
internal fun YearStatsComparisonPage(
    theirs: StatsShareFile,
    year: Int,
    loadYearShare: suspend (Int) -> YearShareBundle?,
    activeProfileId: String,
    availableSources: Collection<SourceKey>,
    previewPost: suspend (PostId) -> Post?,
    onOpenPost: (PostId) -> Unit,
    onBack: () -> Unit,
) {
    val yours by produceState<YearComparisonSide?>(null, year, activeProfileId) {
        value = null
        value = runCatchingPreservingCancellation {
            val bundle = loadYearShare(year)
            withContext(Dispatchers.Default) { bundle?.let { yearComparisonSide(it, activeProfileId) } }
        }.getOrNull()
    }
    val side = yours?.takeIf { it.profileId == activeProfileId && it.year == year }
    if (side == null) {
        SettingsPageColumn { SettingsHeader("$year: You vs ${theirs.name ?: "Them"}", onBack, SETTINGS_PATH) }
        return
    }
    StatsComparisonScreen(
        side.profile?.codices.orEmpty(), side.overall, theirs, availableSources, previewPost, onOpenPost, onBack,
        yourRecap = side.recap,
        hasYourYear = side.hasActivity,
    )
}

private class YearComparisonSide(
    val profileId: String,
    val year: Int,
    val profile: ProfileStatistics?,
    val overall: StatsShareOverall,
    val recap: StatsShareRecap?,
) {
    val hasActivity: Boolean
        get() = with(overall) { appOpens > 0L || postsWatched > 0L || searches > 0L || postsSaved > 0L || timeInAppMs > 0L } ||
            recap != null || profile?.codices.orEmpty().any { it.hasShareableActivity }
}

private fun yearComparisonSide(bundle: YearShareBundle, activeProfileId: String): YearComparisonSide {
    val profile = bundle.profiles.firstOrNull { it.profileId == activeProfileId }
    val only = setOf(activeProfileId)
    return YearComparisonSide(
        profileId = activeProfileId,
        year = bundle.year,
        profile = profile,
        overall = shareOverallForProfiles(bundle.profiles, only) ?: StatsShareOverall(),
        recap = buildStatsShareRecap(bundle.year, bundle.recapInputs, only),
    )
}
