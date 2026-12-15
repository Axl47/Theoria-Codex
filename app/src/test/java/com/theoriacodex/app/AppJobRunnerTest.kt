package com.theoriacodex.app

import android.app.job.JobParameters
import com.theoriacodex.app.series.SeriesDownloadPolicy
import com.theoriacodex.app.series.SeriesUpdatePolicy
import com.theoriacodex.app.vision.LibraryJob
import com.theoriacodex.app.vision.LibraryJobPolicy
import com.theoriacodex.domain.diagnostics.DiagnosticSink
import com.theoriacodex.domain.diagnostics.Diagnostics
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppJobRunnerTest {
    private val events = mutableListOf<String>()
    private val previousSink: DiagnosticSink? = Diagnostics.install { area, message, _ -> events += "$area: $message" }
    private val runner = AppJobRunner({ _, _ -> error("No test starts a run from job parameters") }, Dispatchers.Unconfined)

    @After
    fun restore() {
        runner.close()
        Diagnostics.install(previousSink ?: DiagnosticSink { _, _, _ -> })
        LibraryJob.entries.forEach {
            it.running.set(false)
            it.requested.set(false)
        }
    }

    @Test
    fun `a download run ends with its queue's answer, and the automatic lane on a metered network asks to run again without opening the queue (ADR 0191)`() {
        fun run(automatic: Boolean, metered: Boolean, again: Boolean): String {
            val policy = downloads(automatic)
            return eventsOf(policy) {
                policy.drain({ metered }) {
                    events += "queue opened"
                    again
                }
            }
        }

        assertEquals("progress hidden, again=true", run(automatic = true, metered = true, again = false))
        for (lane in listOf(true to false, false to false, false to true)) {
            for (again in listOf(true, false)) {
                assertEquals("queue opened, progress hidden, again=$again", run(automatic = lane.first, metered = lane.second, again = again))
            }
        }
    }

    @Test
    fun `a download run that cannot read or save pauses and runs again, any other failure stops it, and both take down its waiting notice (ADR 0191)`() {
        assertEquals(
            "series: Chapter downloads paused, progress hidden, notice cleared, again=true",
            eventsOf(downloads()) { throw IOException("No space left") },
        )
        assertEquals(
            "series: Chapter downloads stopped, progress hidden, notice cleared, again=false",
            eventsOf(downloads()) { error("Broken container") },
        )
    }

    @Test
    fun `a stopped download run is asked for again unless the user stopped it (ADR 0191)`() {
        assertFalse(downloads().afterStop(JobParameters.STOP_REASON_USER))
        assertTrue(downloads().afterStop(JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY))
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `an update check waits for its next period whether it ends, fails or is stopped, and a failure is reported (ADR 0191)`() {
        assertEquals("again=false", eventsOf(SeriesUpdatePolicy) {})
        assertEquals(
            "series: The check for new chapters and episodes failed, again=false",
            eventsOf(SeriesUpdatePolicy) { throw IOException("Saved data cannot open") },
        )
        assertFalse(SeriesUpdatePolicy.afterStop(JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY))
    }

    @Test
    fun `a Library run is asked for again when it left work or another request arrived meanwhile, after a failure only for the request, and always when stopped (ADR 0198)`() {
        for (job in LibraryJob.entries) {
            val policy = LibraryJobPolicy(job, "Could not be indexed")
            fun run(requested: Boolean, work: () -> Boolean): String {
                job.running.set(true)
                job.requested.set(false)
                return eventsOf(policy) {
                    job.requested.set(requested)
                    work()
                }.also { assertFalse(job.running.get()) }
            }

            assertEquals("again=true", run(requested = false) { true })
            assertEquals("again=true", run(requested = true) { false })
            assertFalse(job.requested.get())
            assertEquals("again=false", run(requested = false) { false })
            assertEquals("similarity: Could not be indexed, again=true", run(requested = true) { throw IOException("Unreadable") })
            assertFalse(job.requested.get())
            assertEquals("similarity: Could not be indexed, again=false", run(requested = false) { throw IOException("Unreadable") })
            assertTrue(policy.afterStop(JobParameters.STOP_REASON_USER))
        }
    }

    @Test
    fun `a run that ends leaves the replacement under its id running and within reach of a stop (ADR 0191)`() {
        val first = CompletableDeferred<Unit>()
        runner.start(JOB, SeriesUpdatePolicy, { events += "first finished" }) { first.await() }
        runner.start(JOB, SeriesUpdatePolicy, { events += "replacement finished" }) { untilCancelled() }

        first.complete(Unit)
        assertEquals(listOf("first finished"), events)

        runner.stop(JOB, JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY)
        assertEquals(listOf("first finished", "cancelled"), events)
    }

    @Test
    fun `a stopped run is cancelled without being reported failed or finished, and the stop gets the policy's answer (ADR 0191, 0198)`() {
        runner.start(JOB, downloads(), { events += "finished" }) { untilCancelled() }

        assertTrue(runner.stop(JOB, JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY))
        assertFalse(runner.stop(JOB, JobParameters.STOP_REASON_USER))
        assertEquals(listOf("cancelled"), events)
    }

    private fun downloads(automatic: Boolean = false) =
        SeriesDownloadPolicy(automatic, hideProgress = { events += "progress hidden" }, clearWaiting = { events += "notice cleared" })

    private fun <T> eventsOf(policy: AppJobPolicy<T>, work: suspend () -> T): String {
        events.clear()
        runner.start(JOB, policy, { again -> events += "again=$again" }, work)
        return events.joinToString().also { events.clear() }
    }

    private suspend fun untilCancelled(): Nothing = try {
        awaitCancellation()
    } catch (cancelled: CancellationException) {
        events += "cancelled"
        throw cancelled
    }

    private companion object {
        const val JOB = 1
    }
}
