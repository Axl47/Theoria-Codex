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
    fun `a reused model that fails on a picture is replaced and tried once more, and a failure on the fresh one reaches the caller (ADR 0261)`() = runTest {
        val counting = Counting()
        val holder = holder(counting)
        holder.use { }
        var calls = 0

        holder.use { if (calls++ == 0) error("broken session") }
        val fresh = runCatching { holder.use { error("unreadable picture") } }

        assertEquals(2, calls)
        assertEquals(3, counting.opens.get())
        assertEquals(2, counting.closes.get())
        assertEquals("unreadable picture", fresh.exceptionOrNull()?.message)
    }

    @Test
    fun `running out of memory closes the model and reports it as model-wide (ADR 0261)`() = runTest {
        val counting = Counting()
        val holder = holder(counting)

        val failure = runCatching { holder.use { throw OutOfMemoryError("full") } }.exceptionOrNull()

        assertEquals(true, failure is ModelExhausted)
        assertEquals(1, counting.closes.get())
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

    private companion object {
        const val IDLE = 1_000L
    }
}
