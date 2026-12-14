package com.theoriacodex.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.theoriacodex.app.checks.engageSearch
import com.theoriacodex.app.codex.CodexCoverCandidate
import com.theoriacodex.app.codex.codexBelongsToProfile
import com.theoriacodex.app.codex.codexPostCount
import com.theoriacodex.app.recents.recentSearchPresentation
import com.theoriacodex.app.search.omnibox.OmniboxEntry
import com.theoriacodex.app.search.omnibox.OmniboxKind
import com.theoriacodex.app.series.label
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.ui.navigation.LocalHiddenTagsOpener
import com.theoriacodex.app.ui.routes.BrowsingDestinationState
import com.theoriacodex.app.ui.routes.rememberCodexCollection
import com.theoriacodex.app.ui.routes.rememberRetained
import com.theoriacodex.data.repository.FollowedSeries
import com.theoriacodex.data.repository.RecentPostEntry
import com.theoriacodex.data.repository.creatorGroupKey
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.data.repository.membersOf
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.app.settings.searchSettingEntries
import com.theoriacodex.data.repository.SettingToggles
import com.theoriacodex.data.repository.SettingDestinations
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesCovers
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.seriesKind
import kotlinx.coroutines.launch

private const val RECENT_CREATOR_LIMIT = 20

@Composable
internal fun rememberSearchOmniboxEntries(shell: TheoriaShell, state: BrowsingDestinationState, search: SearchScope): List<OmniboxEntry> {
    val profileId = state.activeProfile.profileId
    val allCodices = rememberRetained("omnibox-codices") { shell.data.codexRepository.observeCodices() }.value.orEmpty()
    val codices = remember(allCodices, profileId) { allCodices.filter { codexBelongsToProfile(it.codexId, profileId) } }
    val collection = rememberCodexCollection(shell.data)
    val recents = rememberRetained("omnibox-recent-searches") { shell.data.recentsRepository.observeSearches() }.value.orEmpty()
    val watched = rememberRetained("omnibox-watched-posts") { shell.data.recentsRepository.observeWatchedPosts() }.value.orEmpty()
    val saved = shell.savedSearches
    val hiddenTags = LocalHiddenTagsOpener.current
    val series = rememberFollowedSeriesEntries(shell)
    return remember(shell, search, codices, collection, series, recents, watched, saved, state.settings, profileId, hiddenTags) {
        buildList {
            codices.mapTo(this) { codex ->
                OmniboxEntry.Action(
                    OmniboxKind.CODEX,
                    codex.name,
                    detail = collection.itemCounts[codex.codexId]?.let(::codexPostCount),
                    cover = collection.coverCandidates[codex.codexId].orEmpty(),
                ) { shell.navController.navigate(AppRoute.codexDetail(codex.codexId)) }
            }
            addAll(series)
            val followed = state.settings.followedCreators.map { it.creator }
            val aliases = state.settings.creatorAliases
            (followed + recentCreators(watched, followed, aliases)).map { aliases.membersOf(it) }
                .distinctBy { group -> if (group.size > 1) creatorGroupKey(group) else group.first().identity() }.mapTo(this) { group ->
                    val primary = group.first()
                    OmniboxEntry.Action(
                        OmniboxKind.CREATOR,
                        primary.displayName,
                        group.map { it.source.displayName() }.distinct().joinToString(" · "),
                        keywords = group.drop(1).map(CreatorProfile::displayName),
                    ) { shell.scope.launch { shell.openCreatorProfile(primary) } }
                }
            saved.mapTo(this) { entry ->
                OmniboxEntry.Action(OmniboxKind.SAVED_SEARCH, entry.name, recentSearchPresentation(entry.search).title) {
                    shell.openSavedSearch(entry, search)
                }
            }
            recents.mapTo(this) { entry ->
                val presentation = recentSearchPresentation(entry)
                OmniboxEntry.Action(OmniboxKind.RECENT_SEARCH, presentation.title, presentation.subtitle) { shell.openHistoricalSearch(entry, scope = search) }
            }
            val hidden = setOfNotNull(
                SettingDestinations.Diagnostics.id.takeIf { shell.diagnosticsEntry == null },
                SettingDestinations.Extensions.id.takeIf { shell.container.series == null },
                SettingToggles.SeriesDeleteAfterReading.id.takeIf { shell.container.series == null },
                SettingDestinations.PictureTags.id.takeIf { shell.container.pictures == null },
            )
            if (shell.container.pictures != null) add(com.theoriacodex.app.imagelookup.imageLookupOmniboxEntry())
            addAll(searchSettingEntries(state.settings, hidden, shell.owners.settings::onAction) { binding ->
                shell.openSettingBinding(binding, hiddenTags::openHiddenTags)
            })
        }
    }
}

@Composable
private fun rememberFollowedSeriesEntries(shell: TheoriaShell): List<OmniboxEntry> {
    val dependencies = shell.container.series ?: return emptyList()
    val followed = rememberRetained("omnibox-followed-series") { dependencies.repository.observeFollowed() }.value.orEmpty()
    val keys = remember(followed) { followed.mapTo(LinkedHashSet()) { it.series.id.source } }
    val names = remember(dependencies, keys) {
        val loaded = dependencies.loadedSources()
        loaded.filter { it.key in keys }.associate { it.key to it.label(loaded) }
    }
    return remember(shell, followed, names) {
        followedSeriesEntries(followed.map(FollowedSeries::series), names, dependencies.covers) { id ->
            shell.navController.navigate(AppRoute.series(id))
        }
    }
}

internal fun followedSeriesEntries(
    series: List<Series>,
    sourceNames: Map<SourceKey, String>,
    covers: SeriesCovers,
    open: (SeriesId) -> Unit,
): List<OmniboxEntry> = series.map { item ->
    val source = item.id.source
    OmniboxEntry.Action(
        OmniboxKind.SERIES,
        item.title,
        detail = listOfNotNull(source.seriesKind.label, sourceNames[source]).joinToString(" · "),
        cover = covers.address(item)?.let { listOf(CodexCoverCandidate.RemoteImage(source, it)) }.orEmpty(),
    ) { open(item.id) }
}

private fun CreatorProfile.identity(): String =
    if (uploadsQuery.isNullOrBlank()) "${source.id}|${profileId ?: displayName}" else followKey()

internal fun recentCreators(
    watched: List<RecentPostEntry>,
    followed: List<CreatorProfile>,
    aliases: List<List<CreatorProfile>> = emptyList(),
    limit: Int = RECENT_CREATOR_LIMIT,
): List<CreatorProfile> {
    val seen = followed.mapTo(mutableSetOf()) { it.identity() }
    val seenGroups = followed.mapTo(mutableSetOf()) { creatorGroupKey(aliases.membersOf(it)) }
    val followedKeys = followed.filter { !it.uploadsQuery.isNullOrBlank() }.mapTo(mutableSetOf()) { it.followKey() }
    return watched.sortedByDescending(RecentPostEntry::viewedAtEpochMs).asSequence()
        .flatMap { it.post.creatorProfiles }
        .filter {
            (it.uploadsQuery.isNullOrBlank() || it.followKey() !in followedKeys) && seen.add(it.identity()) &&
                (it.uploadsQuery.isNullOrBlank() || seenGroups.add(creatorGroupKey(aliases.membersOf(it))))
        }
        .take(limit)
        .toList()
}

internal fun TheoriaShell.openSavedSearch(entry: SavedSearchEntry, search: SearchScope = currentSearch) {
    container.applicationScope.launch { data.engageSearch(entry.id) }
    openHistoricalSearch(entry.search, scope = search)
}
