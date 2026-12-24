package com.theoriacodex.app.fixtures

import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable

internal class CountingDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
    private val running = AtomicInteger()

    val idle: Boolean get() = running.get() == 0

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        running.incrementAndGet()
        try {
            delegate.dispatch(context, Runnable {
                try {
                    block.run()
                } finally {
                    running.decrementAndGet()
                }
            })
        } catch (failure: Throwable) {
            running.decrementAndGet()
            throw failure
        }
    }
}
