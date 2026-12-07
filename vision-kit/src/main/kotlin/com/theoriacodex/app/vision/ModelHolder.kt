package com.theoriacodex.app.vision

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
            closing = scope.launch {
                delay(idleMs)
                lock.withLock { closeModel() }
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
        val reused = model
        return try {
            block(reused ?: load())
        } catch (error: Error) {
            closeModel()
            throw ModelExhausted(error)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (reused == null || error is ModelLoadFailed) throw error
            closeModel()
            block(load())
        }
    }

    private fun load(): M = try {
        open().also { model = it }
    } catch (error: Throwable) {
        throw ModelLoadFailed(error)
    }

    private fun closeModel() {
        model?.close()
        model = null
    }

    private companion object {
        const val IDLE_MS = 60_000L
    }
}

class ModelLoadFailed(cause: Throwable) : Exception("The model could not be loaded", cause)

class ModelExhausted(cause: Throwable) : Exception("The model ran out of resources", cause)
