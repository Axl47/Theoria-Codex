package com.theoriacodex.app.viewer

import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerEpisodeChoice
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.app.viewer.state.ViewerPrefetchRequest
import com.theoriacodex.domain.model.PageLayout
import kotlin.math.abs

internal const val VIEWER_PREFETCH_LEFT_COUNT = 3
internal const val VIEWER_PREFETCH_RIGHT_COUNT = 3

internal const val VIEWER_VERTICAL_PREFETCH_RIGHT_COUNT = 6

internal const val VIEWER_VIDEO_PREFETCH_DISTANCE = 1

internal const val VIEWER_MEMORY_PREFETCH_DISTANCE = 1

private fun List<ViewerPageState>.screens(pageLayout: (ViewerPageState) -> PageLayout): List<List<ViewerMediaState>> =
    flatMap { page ->
        val units = viewerUnits(page, pageLayout(page))
        List(units.count) { unit -> page.media.subList(units.leadOf(unit), units.lastOf(unit) + 1) }
    }

private fun List<List<ViewerMediaState>>.screenOf(key: ViewerMediaKey): Int =
    indexOfFirst { screen -> screen.any { media -> media.key == key } }

internal fun planAdjacentViewerPrefetch(
    pages: List<ViewerPageState>,
    current: ViewerMediaKey?,
    leftCount: Int = VIEWER_PREFETCH_LEFT_COUNT,
    rightCount: Int = VIEWER_PREFETCH_RIGHT_COUNT,
): List<ViewerMediaKey> = pages.screens { PageLayout.SINGLE }.neighboursOf(current, leftCount, rightCount)

private fun List<List<ViewerMediaState>>.neighboursOf(current: ViewerMediaKey?, leftCount: Int, rightCount: Int): List<ViewerMediaKey> {
    if (current == null || leftCount < 0 || rightCount < 0) return emptyList()
    val currentScreen = screenOf(current)
    if (currentScreen < 0) return emptyList()

    fun neighbours(offset: Int) = getOrNull(currentScreen + offset).orEmpty().filterNot { media ->
        (media.kind == ViewerMediaKind.VIDEO || media.kind == ViewerMediaKind.UGOIRA) &&
            abs(offset) > VIEWER_VIDEO_PREFETCH_DISTANCE
    }.map(ViewerMediaState::key)

    return buildList {
        for (offset in 1..rightCount) addAll(neighbours(offset))
        for (offset in 1..leftCount) addAll(neighbours(-offset))
    }.distinct()
}

fun viewerPrefetchAction(
    pages: List<ViewerPageState>,
    current: ViewerMediaKey?,
    swipeTarget: ViewerMediaKey?,
    episode: ViewerEpisodeChoice = ViewerEpisodeChoice(),
    metered: Boolean = false,
    pageLayout: (ViewerPageState) -> PageLayout = { PageLayout.SINGLE },
    verticalPageWidthPx: (ViewerPageState) -> Int? = { null },
): ViewerAction.QueuePrefetch {
    val screens = pages.screens(pageLayout)
    val media = screens.flatten().associateBy(ViewerMediaState::key)
    val spreads = pages.filter { pageLayout(it) != PageLayout.SINGLE }.map { it.post.id }.toSet()
    val currentScreen = current?.let(screens::screenOf) ?: -1
    fun pageWidthPx(key: ViewerMediaKey) = pages.firstOrNull { page -> page.post.id == key.postId }?.let(verticalPageWidthPx)
    val vertical = current?.let(::pageWidthPx) != null
    val rightCount = if (vertical) VIEWER_VERTICAL_PREFETCH_RIGHT_COUNT else VIEWER_PREFETCH_RIGHT_COUNT
    val targets = swipeTarget?.let { target -> screens.getOrNull(screens.screenOf(target))?.map(ViewerMediaState::key) ?: listOf(target) }
    val keys = (targets.orEmpty() + screens.neighboursOf(current, VIEWER_PREFETCH_LEFT_COUNT, rightCount)).distinct()
    return ViewerAction.QueuePrefetch(
        keys.map { key ->
            val screen = screens.screenOf(key)
            val distance = if (currentScreen < 0 || screen < 0) Int.MAX_VALUE else abs(screen - currentScreen)
            val item = media[key]
            ViewerPrefetchRequest(
                key, distance,
                decode = item?.kind == ViewerMediaKind.IMAGE && distance <= VIEWER_MEMORY_PREFETCH_DISTANCE,
                recordShape = key.postId in spreads,
                pageWidthPx = pageWidthPx(key),
                streamLabel = item?.let { episode.streamFor(key, it.ref)?.label },
                metered = metered && (item?.kind == ViewerMediaKind.VIDEO || item?.kind == ViewerMediaKind.UGOIRA),
            )
        },
    )
}
