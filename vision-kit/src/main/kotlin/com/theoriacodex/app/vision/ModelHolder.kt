package com.theoriacodex.app.vision

import com.theoriacodex.domain.diagnostics.Diagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class ModelHolder<M : AutoCloseable>(
    private val scope: CoroutineScope,
    private val idleMs: Long = IDLE_MS,
    private val onClose: () -> Unit = {},
    private val open: () -> M,
) {
    private val lock = Mutex()
    private var model: M? = null
    private var closing: Job? = null

    suspend fun <T> use(block: (M) -> T): T = lock.withLock {
        closing?.cancel()
        try {
            withContext(Dispatchers.Default) { run(block) }
        } finally {
            if (model != null) {
                closing = scope.launch {
                    delay(idleMs)
                    lock.withLock { closeModel() }
                }
            }
        }
    }

    suspend fun release() {
        lock.withLock {
            closing?.cancel()
            closeModel()
        }
    }

    private fun <T> run(block: (M) -> T): T {
        val loaded = model ?: load()
        return try {
            block(loaded)
        } catch (error: CancellationException) {
            throw error
        } catch (error: InputUnreadable) {
            throw error
        } catch (error: Throwable) {
            closeModel()
            throw ModelRunFailed(error)
        }
    }

    private fun load(): M = try {
        open().also { model = it }
    } catch (error: Error) {
        throw ModelRunFailed(error)
    } catch (error: Exception) {
        throw ModelLoadFailed(error)
    }

    private fun closeModel() {
        val open = model
        model = null
        open?.let { runCatching { it.close() }.onFailure { Diagnostics.report("vision", "A model could not be closed", it) } }
        onClose()
    }

    private companion object {
        const val IDLE_MS = 10_000L
    }
}

class ModelLoadFailed(cause: Throwable) : Exception("The model could not be loaded", cause)

class ModelRunFailed(cause: Throwable) : Exception("The model failed while running", cause)

class InputUnreadable(cause: Throwable) : Exception("The input could not be prepared for the model", cause)

fun <T> readInput(prepare: () -> T): T = try {
    prepare()
} catch (error: Exception) {
    throw InputUnreadable(error)
}
