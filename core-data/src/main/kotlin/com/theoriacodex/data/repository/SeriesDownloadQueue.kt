package com.theoriacodex.data.repository

import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.title
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

data class QueueProgress(val done: Int, val total: Int, val fraction: Float?) {
    val share: Float get() = ((done + (fraction ?: 0f)) / total).coerceIn(0f, 1f)
}

enum class DownloadHold { RETRYING, SOURCE_OFF }

data class QueuedEntry(val address: String, val title: String, val fetching: Boolean, val hold: DownloadHold?)

data class QueuedRun(val series: SeriesId, val title: String, val waitsForWifi: Boolean, val entries: List<QueuedEntry>)

data class WaitsForWifi(val user: Boolean = false, val automatic: Boolean = false)

class SeriesDownloadQueue(
    private val downloads: SeriesDownloads,
    private val repository: SeriesRepository,
    sourcesChanged: Flow<*>,
    waitsForWifi: Flow<WaitsForWifi>,
    scope: CoroutineScope,
) {
    val progress: StateFlow<QueueProgress?> = downloads.queued().map { it.progress() }.reportingFailure()
        .stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), null)

    val runs: StateFlow<List<QueuedRun>?> = flow {
        val names = QueueNames(repository)
        val off = downloads.waitingByLane(sourcesChanged)
            .map { lanes -> lanes.values.flatten().mapTo(HashSet()) { it.series.source } }
            .onStart { emit(HashSet()) }
        val line = combine(downloads.queued().map { it.line() }.distinctUntilChanged(), off, waitsForWifi) { line, sourcesOff, wifi ->
            line.inTurn(sourcesOff, wifi)
        }
        emitAll(line.distinctUntilChanged().conflate().map { turns -> names.runs(turns) })
    }.reportingFailure().stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS, replayExpirationMillis = 0), null)

    suspend fun cancel(series: SeriesId, entry: String) = downloads.cancel(series, entry)

    suspend fun cancelAll() = downloads.cancelAll()

    private fun <T> Flow<T>.reportingFailure(): Flow<T?> = map<T, T?> { it }.catch { error ->
        Diagnostics.report("series", "The download queue could not be shown", error)
        emit(null)
    }

    private companion object {
        const val KEPT_MS = 5_000L
    }
}

internal class QueueSnapshot(
    queue: List<QueuedChapter>,
    fetching: Pair<QueuedChapter, Float?>?,
    private val finished: List<QueuedChapter>,
    private val passedOver: Map<Boolean, Set<SourceKey>>,
) {
    private val waiting = finished.lastOrNull().let { last -> queue.filter { it !== last } }
    private val active = fetching?.let { (chapter, fraction) -> waiting.firstOrNull(chapter::asksFor)?.to(fraction) }

    fun progress(): QueueProgress? =
        if (waiting.isEmpty()) null else QueueProgress(finished.size, finished.size + waiting.size, active?.second)

    fun line() = QueueLine(waiting, active?.first, passedOver)
}

internal data class QueueLine(val waiting: List<QueuedChapter>, val active: QueuedChapter?, val passedOver: Map<Boolean, Set<SourceKey>>) {
    fun inTurn(off: Set<SourceKey>, wifi: WaitsForWifi): List<QueueTurn> = waiting.map { chapter ->
        val fetching = chapter == active
        val sourceOff = !fetching && chapter.series.source in off
        QueueTurn(
            chapter = chapter,
            fetching = fetching,
            sourceOff = sourceOff,
            waitsForWifi = !fetching && !sourceOff && if (chapter.automatic) wifi.automatic else wifi.user,
        )
    }.sortedWith(
        compareBy(
            { !it.fetching },
            { it.sourceOff },
            { it.waitsForWifi },
            { it.chapter.series.source in passedOver[it.chapter.automatic].orEmpty() },
            { it.chapter.automatic },
        ),
    )
}

internal data class QueueTurn(val chapter: QueuedChapter, val fetching: Boolean, val sourceOff: Boolean, val waitsForWifi: Boolean) {
    val hold: DownloadHold?
        get() = when {
            sourceOff -> DownloadHold.SOURCE_OFF
            chapter.attempts > 0 && !fetching -> DownloadHold.RETRYING
            else -> null
        }
}

private class QueueNames(private val repository: SeriesRepository) {
    private val series = HashMap<SeriesId, String>()
    private val entries = HashMap<Pair<SeriesId, String>, String>()

    suspend fun runs(turns: List<QueueTurn>): List<QueuedRun> {
        read(turns.map { it.chapter }.filter { it.key !in entries })
        val runs = mutableListOf<MutableList<QueueTurn>>()
        turns.forEach { turn ->
            val current = runs.lastOrNull()?.takeIf { it.last().continues(turn) }
            if (current == null) runs += mutableListOf(turn) else current += turn
        }
        return runs.map { run ->
            val id = run.first().chapter.series
            QueuedRun(id, series.getValue(id), run.first().waitsForWifi, run.map { it.named(entries.getValue(it.chapter.key)) })
        }
    }

    private fun QueueTurn.continues(next: QueueTurn) = chapter.series == next.chapter.series && waitsForWifi == next.waitsForWifi

    private fun QueueTurn.named(title: String) = QueuedEntry(chapter.entry, title, fetching, hold)

    private suspend fun read(unnamed: List<QueuedChapter>) = unnamed.groupBy { it.series }.forEach { (id, chapters) ->
        val titles = repository.storedEntries(id).associate { it.entry.address to it.entry.title }
        chapters.forEach { entries[it.key] = titles[it.entry].orEmpty() }
        series[id] = repository.series(id)?.series?.title.orEmpty()
    }

    private val QueuedChapter.key get() = series to entry
}
