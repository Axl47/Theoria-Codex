package com.theoriacodex.app.vision

import android.graphics.Bitmap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ModelHolderTest {
    private class Counting {
        val opens = AtomicInteger()
        val closes = AtomicInteger()
        fun open(): PictureModel {
            opens.incrementAndGet()
            return object : PictureModel {
                override fun analyze(picture: Bitmap): PictureAnalysis = error("not used")
                override fun close() {
                    closes.incrementAndGet()
                }
            }
        }
    }

    private fun TestScope.holder(counting: Counting) =
        ModelHolder<PictureModel>(CoroutineScope(StandardTestDispatcher(testScheduler)), idleMs = IDLE, open = counting::open)

    @Test
    fun `any failure inside the model run closes it and is model-wide, and the next use opens a fresh one (ADR 0261)`() = runTest {
        val counting = Counting()
        val holder = holder(counting)
        holder.use { }

        val broken = runCatching { holder.use { error("broken session") } }.exceptionOrNull()
        val exhausted = runCatching { holder.use { throw OutOfMemoryError("full") } }.exceptionOrNull()

        assertEquals(listOf(true, true), listOf(broken is ModelRunFailed, exhausted is ModelRunFailed))
        assertEquals(2, counting.opens.get())
        assertEquals(2, counting.closes.get())
    }

    @Test
    fun `an input that cannot be prepared reaches the caller as unreadable and keeps the model open (ADR 0261)`() = runTest {
        val counting = Counting()
        val holder = holder(counting)

        val unreadable = runCatching { holder.use { readInput { error("bad picture") } } }.exceptionOrNull()

        assertEquals(true, unreadable is InputUnreadable)
        assertEquals(0, counting.closes.get())
    }

    @Test
    fun `loads once for consecutive uses and closes after the idle delay (ADR 0096)`() = runTest {
        val counting = Counting()
        val holder = holder(counting)

        holder.use { }
        holder.use { }
        advanceTimeBy(IDLE - 1)
        runCurrent()
        assertEquals(1, counting.opens.get())
        assertEquals(0, counting.closes.get())

        advanceTimeBy(2)
        runCurrent()
        assertEquals(1, counting.closes.get())
    }

    @Test
    fun `a use before the delay ends restarts it (ADR 0096)`() = runTest {
        val counting = Counting()
        val holder = holder(counting)

        holder.use { }
        advanceTimeBy(IDLE - 1)
        holder.use { }
        advanceTimeBy(IDLE - 1)
        runCurrent()
        assertEquals(0, counting.closes.get())

        advanceTimeBy(2)
        runCurrent()
        assertEquals(1, counting.closes.get())
    }

    @Test
    fun `reopens after the idle close (ADR 0096)`() = runTest {
        val counting = Counting()
        val holder = holder(counting)

        holder.use { }
        advanceTimeBy(IDLE + 1)
        runCurrent()
        holder.use { }

        assertEquals(2, counting.opens.get())
        assertEquals(1, counting.closes.get())
    }

    @Test
    fun `release closes at once and the next use loads again (ADR 0096)`() = runTest {
        val counting = Counting()
        val holder = holder(counting)

        holder.use { }
        holder.release()
        assertEquals(1, counting.closes.get())

        advanceTimeBy(IDLE + 1)
        runCurrent()
        assertEquals(1, counting.closes.get())

        holder.use { }
        assertEquals(2, counting.opens.get())
    }

    @Test
    fun `release waits for the picture under way before closing the model (ADR 0096)`() = runBlocking {
        val counting = Counting()
        val holderScope = CoroutineScope(Job() + Dispatchers.Default)
        val holder = ModelHolder<PictureModel>(holderScope, idleMs = IDLE, open = counting::open)
        val started = CompletableDeferred<Unit>()
        val closedDuringUse = AtomicInteger(-1)
        val running = launch(Dispatchers.Default) {
            holder.use {
                started.complete(Unit)
                Thread.sleep(200)
                closedDuringUse.set(counting.closes.get())
            }
        }
        withTimeout(5_000) { started.await() }

        holder.release()
        running.join()
        holderScope.cancel()

        assertEquals(0, closedDuringUse.get())
        assertEquals(1, counting.closes.get())
    }

    @Test
    fun `concurrent uses run one at a time on one model (ADR 0096, 0097)`() = runTest {
        val counting = Counting()
        val holder = holder(counting)
        val running = AtomicInteger()
        val peak = AtomicInteger()

        List(3) {
            async {
                holder.use {
                    peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                    Thread.sleep(30)
                    running.decrementAndGet()
                }
            }
        }.awaitAll()

        assertEquals(1, peak.get())
        assertEquals(1, counting.opens.get())
    }

    @Test
    fun `every close tells its owner once, idle, failed or released, and a release tells it even with nothing loaded (ADR 0135)`() = runTest {
        val counting = Counting()
        val closed = AtomicInteger()
        val holder = ModelHolder<PictureModel>(
            CoroutineScope(StandardTestDispatcher(testScheduler)), idleMs = IDLE, onClose = { closed.incrementAndGet() }, open = counting::open,
        )
        holder.release()
        holder.use { }
        advanceTimeBy(IDLE + 1)
        runCurrent()
        runCatching { holder.use { error("broken session") } }
        holder.use { }
        holder.release()

        assertEquals(listOf(3, 4), listOf(counting.closes.get(), closed.get()))
    }

    private companion object {
        const val IDLE = 1_000L
    }
}
