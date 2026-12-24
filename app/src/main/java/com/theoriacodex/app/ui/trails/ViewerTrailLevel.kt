package com.theoriacodex.app.ui.trails

import com.theoriacodex.app.ui.backstack.AppBackStack
import com.theoriacodex.app.ui.backstack.BackStackEntry
import com.theoriacodex.app.ui.backstack.EntryMarks
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.ui.LIBRARY_VIEWER_PREFIX
import com.theoriacodex.app.ui.routes.ViewerRouteEffectCallbacks
import com.theoriacodex.app.ui.motion.TheoriaMotion
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.app.viewer.CrumbTag
import com.theoriacodex.app.viewer.ViewerCrumb
import com.theoriacodex.app.viewer.removal
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey

internal class ViewerLevel(
    val isFork: Boolean,
    val crumbs: List<ViewerCrumb>,
    val feed: TrailFeed?,
    val popTo: (Int) -> Unit,
    val nameRoot: (ViewerLaunchContext, Query?) -> Unit,
    val remove: (Int) -> Unit = {},
    val replay: CrumbTag? = null,
    val restart: (CrumbTag) -> Unit = {},
) {
    companion object {
        val Root = ViewerLevel(false, emptyList(), null, {}, { _, _ -> })
    }
}

internal class ViewerTrailEntryViewModel(val claimed: TrailLevel?) : ViewModel() {
    override fun onCleared() {
        claimed?.feed?.close()
    }
}

internal fun BackStackEntry.isTrailLevel(): Boolean = marks.trailKey != null

internal fun viewerRootLabel(context: ViewerLaunchContext, query: Query?): String =
    query?.includeTags?.joinToString(" ") { it.replace('_', ' ') }?.takeIf { it.isNotBlank() } ?: when (context.streamSource) {
        ViewerStreamSource.SEARCH -> "Search"
        ViewerStreamSource.FOR_YOU -> "For You"
        ViewerStreamSource.CODEX -> if (context.queryHash.startsWith(LIBRARY_VIEWER_PREFIX)) "Library" else "Codex"
        ViewerStreamSource.CREATOR_PROFILE -> "Creator"
        ViewerStreamSource.RECENTS -> "History"
        ViewerStreamSource.RELATED -> "Related"
        ViewerStreamSource.TRAIL -> "Trail"
        ViewerStreamSource.SERIES -> "Series"
    }

@Composable
internal fun rememberViewerLevel(stack: AppBackStack, entry: BackStackEntry, pendingSessionId: String?): ViewerLevel {
    val handoff = rememberTrailHandoff()
    val owner = viewModel { ViewerTrailEntryViewModel(handoff.claim(pendingSessionId)) }
    remember(entry, owner) { owner.claimed?.let(entry::recordStep) }
    val crumbs = (entry.viewersBelow + entry).map { it.marks.crumb() }
    val replay = entry.marks.trailReplay
    return remember(entry, owner, crumbs, replay) {
        val popTo: (Int) -> Unit = { crumb -> stack.popTo(entry.viewersBelow.getOrNull(crumb)) }
        ViewerLevel(
            isFork = entry.viewersBelow.isNotEmpty() || entry.isTrailLevel(),
            crumbs = crumbs,
            feed = owner.claimed?.feed,
            popTo = popTo,
            nameRoot = { context, query ->
                if (entry.marks.trailLabel == null) entry.marks = entry.marks.copy(trailLabel = viewerRootLabel(context, query))
            },
            remove = { index ->
                crumbs.removal(index)?.let { removal ->
                    popTo(removal.backTo)
                    stack.current.planTrailReplay(removal.replay)
                }
            },
            replay = replay?.firstOrNull()?.let(::decodeCrumbTag),
            restart = { tag ->
                popTo(0)
                stack.current.planTrailReplay(listOf(tag))
            },
        )
    }
}

internal fun BackStackEntry.trailReplayAfter(request: TrailRequest): List<CrumbTag> {
    val pending = marks.trailReplay.orEmpty().mapNotNull(::decodeCrumbTag)
    val opened = (request as? TrailRequest.Tag)?.let { CrumbTag(it.tag, it.source) }
    if (pending.isNotEmpty() && opened == pending.first()) return pending.drop(1)
    clearTrailReplay()
    return emptyList()
}

internal fun BackStackEntry.clearTrailReplay() {
    if (marks.trailReplay.orEmpty().isNotEmpty()) marks = marks.copy(trailReplay = emptyList())
}

internal fun BackStackEntry.planTrailReplay(tags: List<CrumbTag>) {
    if (tags.isNotEmpty()) marks = marks.copy(trailReplay = tags.map(::encodeCrumbTag))
}

private fun encodeCrumbTag(tag: CrumbTag): String = "${tag.source.id}$TAG_SEPARATOR${tag.value}"

private fun decodeCrumbTag(encoded: String): CrumbTag? {
    val source = SourceKey.parse(encoded.substringBefore(TAG_SEPARATOR, "")) ?: return null
    return CrumbTag(encoded.substringAfter(TAG_SEPARATOR), source)
}

private fun BackStackEntry.recordStep(level: TrailLevel) {
    val seen = marks
    marks = seen.copy(
        trailLabel = seen.trailLabel ?: level.label,
        trailKey = seen.trailKey ?: level.trailKey,
        trailTag = if (seen.trailReplay == null) level.tag?.let(::encodeCrumbTag) else seen.trailTag,
        trailReplay = seen.trailReplay ?: level.replay.map(::encodeCrumbTag),
    )
}

private fun EntryMarks.crumb() = ViewerCrumb(trailLabel ?: UNNAMED_LEVEL, trailKey, trailTag?.let(::decodeCrumbTag))

private const val TAG_SEPARATOR = '\n'
private const val UNNAMED_LEVEL = "Viewer"

internal fun ViewerRouteEffectCallbacks.forLevel(level: ViewerLevel, popLevel: () -> Unit): ViewerRouteEffectCallbacks = copy(
    onDismiss = if (level.isFork) ({ popLevel() }) else onDismiss,
    onRestorationUnavailable = if (level.isFork) ({ popLevel() }) else onRestorationUnavailable,
    onLoadMore = { source -> if (source == ViewerStreamSource.TRAIL) level.feed?.loadNextPage() else onLoadMore(source) },
)

internal fun viewerForkFadeIn(): EnterTransition = fadeIn(tween(TheoriaMotion.SHORT_MS))

internal fun viewerForkFadeOut(): ExitTransition = fadeOut(tween(TheoriaMotion.SHORT_MS))
