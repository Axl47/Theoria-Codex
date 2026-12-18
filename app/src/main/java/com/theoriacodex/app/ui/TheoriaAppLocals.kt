package com.theoriacodex.app.ui

import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.app.codex.LocalNewCodexOpener
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.codex.CodexCollectionSource
import com.theoriacodex.app.codex.CodexSaveRelevanceLoader
import com.theoriacodex.app.codex.LocalCodexCreatorAliases
import com.theoriacodex.app.codex.LocalCodexPostIds
import com.theoriacodex.app.codex.LocalCodexSaveRelevanceLoader
import com.theoriacodex.app.codex.LocalQuickSave
import com.theoriacodex.app.lift.LocalLiftUgoiraClient
import com.theoriacodex.app.lift.rememberLiftSession
import com.theoriacodex.app.recommend.LocalTagAffinityInputs
import com.theoriacodex.app.related.LocalLibraryLikenessReady
import com.theoriacodex.app.related.LocalRelatedPostsSupport
import com.theoriacodex.app.series.LocalSeriesCovers
import com.theoriacodex.app.series.LocalSeriesSearch
import com.theoriacodex.app.series.SeriesSearchRequest
import com.theoriacodex.app.series.SeriesSearchRequests
import com.theoriacodex.app.tags.LocalSeriesTitleSearch
import com.theoriacodex.app.search.LocalFeedCardPress
import com.theoriacodex.app.search.LocalPostWatchPresentation
import com.theoriacodex.app.search.rememberPostWatchPresentation
import com.theoriacodex.app.TheoriaApplication
import com.theoriacodex.app.source.LocalSourceHealth
import com.theoriacodex.app.source.SiteCheckOverlay
import com.theoriacodex.app.source.mediaLookupSources
import com.theoriacodex.app.ui.components.LocalPostMenuActions
import com.theoriacodex.app.ui.navigation.LocalHiddenTagsOpener
import com.theoriacodex.app.ui.navigation.LocalLiftController
import com.theoriacodex.app.ui.navigation.LocalTrailOpener
import com.theoriacodex.app.ui.navigation.LocalTriageOpener
import com.theoriacodex.app.ui.trails.rememberTrailOpener
import com.theoriacodex.app.ui.trails.trailSearchActions
import com.theoriacodex.app.ui.routes.browsingMetadataOwner
import com.theoriacodex.app.viewer.LocalTrailSearchActions
import com.theoriacodex.app.viewer.LocalViewerReturnTransition
import com.theoriacodex.app.viewer.ViewerOpenWarmup
import com.theoriacodex.app.viewer.videoPlaybackInfrastructureOrNull
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.series.SeriesCovers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

@Composable
internal fun ShellCompositionLocals(shell: TheoriaShell, content: @Composable () -> Unit) {
    val saveRelevanceLoader = rememberCodexSaveRelevanceLoader(shell)
    val watchPresentation = rememberPostWatchPresentation(
        shell.data.readingPositions, shell.data.recentsRepository, (shell.appContext as? TheoriaApplication)?.startupFeedPrefetch?.watch,
    )
    val relatedPostsSupport = remember(shell) { shell.features.relatedPosts::supports }
    val libraryLikenessReady = shell.features.pictureLikeness.ready.collectAsStateWithLifecycle().value
    val creatorAliases by remember(shell) {
        shell.data.settingsRepository.observeSettings().map { it.creatorAliases }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(emptyList())
    val seriesSearch = remember { SeriesSearchRequests() }
    val seriesTitleSearch = remember(shell, seriesSearch) { shell.seriesTitleSearch(seriesSearch) }
    CompositionLocalProvider(
        LocalTrailOpener provides rememberTrailOpener(shell),
        LocalTrailSearchActions provides remember(shell) { shell.trailSearchActions() },
        LocalCodexPostIds provides rememberCodexPostIds(shell),
        LocalCodexCreatorAliases provides creatorAliases,
        LocalPostWatchPresentation provides watchPresentation,
        LocalCodexSaveRelevanceLoader provides saveRelevanceLoader,
        LocalQuickSave provides rememberQuickSave(shell, saveRelevanceLoader),
        LocalTagAffinityInputs provides shell.features.tagAffinity.latest,
        LocalViewerReturnTransition provides shell.viewerReturn,
        LocalPostMenuActions provides rememberPostMenuActions(shell),
        LocalLiftController provides rememberLiftSession(),
        LocalLiftUgoiraClient provides shell.sources.pixivUgoiraClient,
        LocalNetworkOnline provides shell.sources.networkOnline,
        LocalSourceHealth provides rememberSourceHealth(shell),
        LocalRelatedPostsSupport provides relatedPostsSupport,
        LocalLibraryLikenessReady provides libraryLikenessReady,
        LocalTriageOpener provides rememberTriageOpener(shell),
        LocalNewCodexOpener provides remember { NewCodexRequests() },
        LocalHiddenTagsOpener provides remember { HiddenTagsRequests() },
        LocalSeriesSearch provides seriesSearch,
        LocalSeriesTitleSearch provides seriesTitleSearch,
        LocalSeriesCovers provides (shell.container.series?.covers ?: SeriesCovers.Stored),
        LocalFeedCardPress provides rememberFeedCardPress(shell),
    ) {
        content()
        SiteCheckOverlay(shell.owners.siteChecks)
    }
}

@Composable
private fun rememberCodexSaveRelevanceLoader(shell: TheoriaShell): CodexSaveRelevanceLoader = remember(shell) {
    val source = CodexCollectionSource(shell.data.codexRepository, shell.data.storageDirectory, shell.data.cacheRepository)
    val activeProfileId = shell.data.settingsRepository.observeSettings().map { it.activeProfileId }.distinctUntilChanged()
    CodexSaveRelevanceLoader(
        shell.data.codexRepository, shell.scope, predicted = shell.features.pictureTags.library,
        incoming = shell.features.pictureTags::known, likeness = shell.features.pictureLikeness,
        observeLibrary = { codexIds -> source.observeSavedLibrary(activeProfileId, codexIds) },
    )
}

@Composable
private fun rememberCodexPostIds(shell: TheoriaShell): State<Set<PostId>> {
    val metadata = browsingMetadataOwner(shell.data)
    return remember(metadata) { metadata.state.map { it?.codexPostIds.orEmpty() }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(emptySet())
}

@Composable
private fun rememberFeedCardPress(shell: TheoriaShell): (Post) -> Unit = remember(shell) {
    ViewerOpenWarmup(
        mediaLookup = shell.sources.registry::mediaLookupSources,
        quality = { shell.data.settingsRepository.observeSettings().first().viewer.videoQuality },
        capture = { shell.appContext.videoPlaybackInfrastructureOrNull()?.captureFeedPress() },
        savedPages = { id ->
            RecentPostSection.entries.mapNotNull { shell.data.readingPositions.get(id, it)?.mediaNumber?.minus(1) }
        },
        scope = shell.scope,
    )::onPress
}

private fun TheoriaShell.seriesTitleSearch(requests: SeriesSearchRequests): ((String) -> Unit)? =
    container.series?.let {
        { text ->
            requests.request(SeriesSearchRequest.Title(text))
            navigation.goToTab(TopLevelDestination.Series)
        }
    }
