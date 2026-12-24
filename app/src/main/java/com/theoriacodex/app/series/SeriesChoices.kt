package com.theoriacodex.app.series

import com.theoriacodex.app.viewer.ViewerSeries
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.PageLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn

internal data class SeriesChoices(val queryHash: String, val mode: GalleryReadingMode, val layout: PageLayout)

internal fun ViewerSession.seriesChoices(): SeriesChoices? =
    (series as? ViewerSeries.Reading)?.let { SeriesChoices(context.queryHash, it.mode, it.pageLayout) }

@OptIn(ExperimentalCoroutinesApi::class)
internal class SeriesViewerChoices(
    private val reader: SeriesReader,
    sessions: StateFlow<ViewerSession?>,
    scope: CoroutineScope,
) : AutoCloseable {
    val latest: StateFlow<SeriesChoices?> = sessions
        .flatMapLatest { session -> session?.let(reader::choices) ?: emptyFlow() }
        .stateIn(scope, SharingStarted.Eagerly, sessions.value?.seriesChoices())

    private var shownSession: ViewerSession? = null

    init {
        reader.opened()
    }

    fun sessionShown(current: ViewerSession?): ViewerSession? {
        if (current != null) shownSession = current.takeIf { it.context.streamSource == ViewerStreamSource.SERIES }
        return shownSession
    }

    fun shownFor(session: ViewerSession, live: SeriesChoices?): SeriesChoices? =
        live?.takeIf { it.queryHash == session.context.queryHash } ?: session.seriesChoices()

    override fun close() = reader.closed()
}
