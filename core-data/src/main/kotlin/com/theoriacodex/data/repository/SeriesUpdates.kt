package com.theoriacodex.data.repository

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntries
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesSource
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class SeriesUpdate(val series: Series, val newEntries: List<SeriesEntry>)

data class CheckFailure(val series: Series, val reason: SourceFailureReason)

data class FollowedCheck(
    val updates: List<SeriesUpdate>,
    val checked: Int,
    val failures: List<CheckFailure> = emptyList(),
    val notDue: Int = 0,
    val heldBack: Int = 0,
) {
    val failed: Int get() = failures.size
}

data class CheckProgress(val done: Int, val total: Int)

internal val refreshLocks = ConcurrentHashMap<SourceKey, Mutex>()

suspend fun SeriesRepository.refresh(
    source: SeriesSource,
    series: Series,
    onNew: suspend (List<SeriesEntry>) -> Unit = {},
): List<SeriesEntry> = oneAtATime(source.key) {
    val details = source.details(series)
    storing(details) { store(it) }
    storing(fetchEntries(source, details)) { listed ->
        store(listed.memoOn(details), listed.entries).also { if (it.isNotEmpty()) onNew(it) }
    }
}

private suspend fun <T> oneAtATime(source: SourceKey, work: suspend () -> T): T = refreshLocks.getOrPut(source, ::Mutex).withLock { work() }

private suspend fun <F, T> storing(fetched: F, store: suspend (F) -> T): T = withContext(NonCancellable) { store(fetched) }

internal suspend fun SeriesRepository.fetchEntries(source: SeriesSource, series: Series): SeriesEntries =
    source.entries(series, entries(series.id).map(StoredSeriesEntry::entry))

suspend fun SeriesRepository.checkFollowed(
    source: suspend (SourceKey) -> SeriesSource?,
    runEvery: Duration? = null,
    now: Long = System.currentTimeMillis(),
    only: Set<SeriesId>? = null,
    skipped: Set<SeriesId> = emptySet(),
    onProgress: (CheckProgress) -> Unit = {},
    onUpdate: suspend (SeriesUpdate) -> Unit = {},
): FollowedCheck = coroutineScope {
    val followed = checkFacts().filter { only == null || it.id in only }
    val verdicts = followed.groupBy { it.verdict(it.id in skipped, runEvery, now) }
    val due = verdicts[CheckVerdict.DUE].orEmpty().sortedBy { listOfNotNull(it.checkedAtEpochMs, it.attemptedAtEpochMs).maxOrNull() ?: Long.MIN_VALUE }
    val progress = CheckCounter(due.size, onProgress)
    val checks = due.groupBy { it.id.source }.values.map { sameSource ->
        async {
            sameSource.map { item ->
                val stored = series(item.id)?.series
                (if (stored == null) Checked.Skipped else check(source, stored, now, onUpdate)).also(progress::finished)
            }
        }
    }.awaitAll().flatten()
    FollowedCheck(
        updates = checks.filterIsInstance<Checked.Updated>().map(Checked.Updated::update),
        checked = checks.count { it != Checked.Skipped },
        failures = checks.filterIsInstance<Checked.Failed>().map(Checked.Failed::failure),
        notDue = verdicts[CheckVerdict.NOT_DUE].orEmpty().size,
        heldBack = verdicts[CheckVerdict.HELD_BACK].orEmpty().size,
    )
}

private val Throwable.failureReason: SourceFailureReason
    get() = (this as? SourceAdapterException)?.reason ?: when (this) {
        is SocketTimeoutException -> SourceFailureReason.TIMED_OUT
        is IOException -> SourceFailureReason.NETWORK
        else -> SourceFailureReason.UNKNOWN
    }

private class CheckCounter(total: Int, private val onProgress: (CheckProgress) -> Unit) {
    private var progress = CheckProgress(0, total)

    init {
        onProgress(progress)
    }

    @Synchronized
    fun finished(checked: Checked) {
        progress = if (checked == Checked.Skipped) progress.copy(total = progress.total - 1) else progress.copy(done = progress.done + 1)
        onProgress(progress)
    }
}

private sealed interface Checked {
    data class Updated(val update: SeriesUpdate) : Checked

    data object Unchanged : Checked

    data object Skipped : Checked

    data class Failed(val failure: CheckFailure) : Checked
}

private suspend fun SeriesRepository.check(
    source: suspend (SourceKey) -> SeriesSource?,
    series: Series,
    now: Long,
    onUpdate: suspend (SeriesUpdate) -> Unit,
): Checked = runCatchingExceptionsPreservingCancellation {
    oneAtATime(series.id.source) {
        storing(source(series.id.source)?.let { fetchEntries(it, series) }) { listed ->
            val added = listed?.let { storeEntries(series.id, it.entries, it.seriesMemo) }
            when {
                added == null -> Checked.Skipped
                added.isEmpty() -> Checked.Unchanged
                else -> SeriesUpdate(series, added).also { onUpdate(it) }.let(Checked::Updated)
            }
        }
    }
}.getOrElse { error ->
    Diagnostics.report("series", "Checking a followed series on ${series.id.source.id} failed", error)
    runCatchingExceptionsPreservingCancellation { recordCheckAttempt(series.id, now) }
        .onFailure { Diagnostics.report("series", "Recording a failed check of a followed series failed", it) }
    Checked.Failed(CheckFailure(series, error.failureReason))
}
