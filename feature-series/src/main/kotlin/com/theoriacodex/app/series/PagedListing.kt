package com.theoriacodex.app.series

import com.theoriacodex.domain.coroutines.SoleJob
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesPage
import com.theoriacodex.domain.series.SeriesSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal data class Paged(
    val source: SeriesSource,
    val kind: BrowseKind,
    val listing: SeriesListing,
    val generation: Int,
)

internal class PagedListing(scope: CoroutineScope) {
    private val load = SoleJob(scope)
    private var generation = 0
    private val mutableState = MutableStateFlow<Paged?>(null)
    val state: StateFlow<Paged?> = mutableState

    fun start(source: SeriesSource, kind: BrowseKind, seeded: SeriesListing.Loaded? = null) {
        val opened = open(source, kind, seeded ?: SeriesListing.Loading)
        if (seeded == null) settle(opened) { firstPage { source.list(kind, 1) } }
    }

    fun start(source: SeriesSource, kind: suspend () -> BrowseKind) {
        open(source, BrowseKind.Popular, SeriesListing.Loading)
        load.launchReplacing {
            val resolved = kind()
            ensureActive()
            start(source, resolved)
        }
    }

    fun retry() {
        val paged = state.value ?: return
        start(paged.source, paged.kind)
    }

    fun more() {
        val paged = state.value ?: return
        val loaded = paged.listing as? SeriesListing.Loaded ?: return
        val page = loaded.nextPage?.takeUnless { loaded.loadingMore } ?: return
        mutableState.value = paged.copy(listing = loaded.copy(loadingMore = true, moreFailed = false))
        settle(paged) { loaded.withPage(page) { paged.source.list(paged.kind, it) } }
    }

    fun close() {
        load.cancel()
        mutableState.value = null
    }

    private fun open(source: SeriesSource, kind: BrowseKind, listing: SeriesListing): Paged {
        load.cancel()
        return Paged(source, kind, listing, ++generation).also { mutableState.value = it }
    }

    private fun settle(paged: Paged, answer: suspend () -> SeriesListing) {
        load.launchReplacing {
            val listing = answer()
            ensureActive()
            mutableState.value = paged.copy(listing = listing)
        }
    }
}

internal suspend fun firstPage(load: suspend () -> SeriesPage): SeriesListing = runCatchingExceptionsPreservingCancellation {
    load().let { SeriesListing.Loaded(it.series, nextPage = 2.takeIf { _ -> it.hasNextPage }) }
}.getOrElse { error ->
    SeriesListing.Failed(failureLine(error))
}

private suspend fun SeriesListing.Loaded.withPage(page: Int, load: suspend (Int) -> SeriesPage): SeriesListing.Loaded =
    runCatchingExceptionsPreservingCancellation {
        val more = load(page)
        copy(
            series = (series + more.series).distinctBy(Series::id),
            nextPage = (page + 1).takeIf { more.hasNextPage },
            loadingMore = false,
            moreFailed = false,
        )
    }.getOrElse {
        copy(loadingMore = false, moreFailed = true)
    }

private suspend fun SeriesSource.list(kind: BrowseKind, page: Int): SeriesPage = when (kind) {
    BrowseKind.Popular -> popular(page)
    BrowseKind.Latest -> latest(page)
    is BrowseKind.Filtered -> search(kind.text, page, kind.filters)
}
