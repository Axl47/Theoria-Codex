package com.theoriacodex.app.codex

import java.util.logging.Level
import java.util.logging.Logger
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen

sealed interface LibraryRead<out T> {
    data class Ready<T>(val value: T) : LibraryRead<T>

    data object Failed : LibraryRead<Nothing>
}

fun LibraryRead<*>?.codexLoad(pending: Boolean): CodexLoadState = when {
    this == LibraryRead.Failed -> CodexLoadState.Failed(LIBRARY_READ_FAILED)
    pending -> CodexLoadState.Loading
    else -> CodexLoadState.Ready
}

const val CODEX_READ_FAILED = "Couldn't read this Codex"

internal const val LIBRARY_READ_FAILED = "Couldn't read your Library. Trying again…"

fun <T> Flow<T>.libraryReads(): Flow<LibraryRead<T>> =
    map<T, LibraryRead<T>> { LibraryRead.Ready(it) }.retryingLibraryRead { emit(LibraryRead.Failed) }

fun <T> Flow<T>.retryingLibraryRead(onFirstFailure: suspend FlowCollector<T>.() -> Unit = {}): Flow<T> = flow {
    var read = false
    var failures = 0
    emitAll(
        onEach {
            read = true
            failures = 0
        }.retryWhen { cause, _ ->
            if (cause !is Exception) return@retryWhen false
            if (failures == 0) libraryReadLog.log(Level.WARNING, "Library read failed, retrying", cause)
            if (!read && failures == 0) onFirstFailure()
            delay(libraryRetryDelayMs(failures++))
            true
        },
    )
}

internal fun libraryRetryDelayMs(failures: Int): Long = (FIRST_RETRY_MS shl failures.coerceAtMost(MAX_DOUBLINGS)).coerceAtMost(MAX_RETRY_MS)

private val libraryReadLog = Logger.getLogger("LibraryReads")

private const val FIRST_RETRY_MS = 1_000L
private const val MAX_RETRY_MS = 30_000L
private const val MAX_DOUBLINGS = 5
