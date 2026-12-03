package com.theoriacodex.app.viewer

import com.theoriacodex.app.ui.formatTimelineTime

sealed interface SeriesShareSpot {
    data class Page(val page: Int) : SeriesShareSpot
    data class Position(val positionMs: Long) : SeriesShareSpot
}

internal fun seriesShareSpot(series: ViewerSeries, mediaIndex: Int, positionMs: Long): SeriesShareSpot? = when (series) {
    is ViewerSeries.Reading -> SeriesShareSpot.Page(mediaIndex + 1).takeIf { mediaIndex > 0 }
    is ViewerSeries.Watching -> SeriesShareSpot.Position(positionMs).takeIf { positionMs >= MIN_SHARED_POSITION_MS }
}

internal val SeriesShareSpot.wholeLabel: String
    get() = when (this) {
        is SeriesShareSpot.Page -> "This chapter"
        is SeriesShareSpot.Position -> "This episode"
    }

internal val SeriesShareSpot.label: String
    get() = when (this) {
        is SeriesShareSpot.Page -> "At page $page"
        is SeriesShareSpot.Position -> "At ${formatTimelineTime(positionMs)}"
    }

private const val MIN_SHARED_POSITION_MS = 1_000L
