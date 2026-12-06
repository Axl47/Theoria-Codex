package com.theoriacodex.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.theoriacodex.app.ui.routes.rememberRetained
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.RecentPostEntry
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.data.repository.membersOf
import com.theoriacodex.domain.model.CreatorProfile

@Composable
internal fun rememberLinkCandidates(shell: TheoriaShell, settings: AppSettings, shown: List<CreatorProfile>): List<CreatorProfile> {
    val watched = rememberRetained("omnibox-watched-posts") { shell.data.recentsRepository.observeWatchedPosts() }.value.orEmpty()
    return remember(settings.followedCreators, watched, settings.creatorAliases, shown) {
        linkCandidates(settings.followedCreators.map { it.creator }, watched, settings.creatorAliases, shown)
    }
}

internal fun linkCandidates(
    followed: List<CreatorProfile>,
    watched: List<RecentPostEntry>,
    aliases: List<List<CreatorProfile>>,
    shown: List<CreatorProfile>,
): List<CreatorProfile> {
    val own = shown.mapTo(mutableSetOf(), CreatorProfile::followKey)
    return (followed + recentCreators(watched, followed + shown, aliases, limit = Int.MAX_VALUE))
        .filter { !it.uploadsQuery.isNullOrBlank() && it.followKey() !in own }
        .map { aliases.membersOf(it) }
        .filter { group -> group.none { it.followKey() in own } }
        .distinctBy { group -> group.first().followKey() }
        .map { it.first() }
}
