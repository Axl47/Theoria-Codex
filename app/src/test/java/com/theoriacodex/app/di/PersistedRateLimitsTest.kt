package com.theoriacodex.app.di

import com.theoriacodex.data.storage.AtomicJsonFileStore
import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.RateLimit
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistedRateLimitsTest {
    private val directory = Files.createTempDirectory("rate-limits").toFile()
    private val file = File(directory, "rate_limits.json")
    private val now = AtomicLong(1_700_000_000_000L)
    private val processes = mutableListOf<CoroutineScope>()

    @After fun tearDown() {
        kill()
        directory.deleteRecursively()
    }

    private fun tracker(ownsSite: (String) -> Boolean = { true }) = HostOutageTracker(clock = now::get, ownsSite = ownsSite)

    private fun TestScope.start(tracker: HostOutageTracker = tracker(), at: File = file): HostOutageTracker {
        val process = CoroutineScope(StandardTestDispatcher(testScheduler) + Job()).also(processes::add)
        persistRateLimits(at, tracker, process, AtomicJsonFileStore(StandardTestDispatcher(testScheduler)))
        advanceUntilIdle()
        return tracker
    }

    private fun TestScope.record429(tracker: HostOutageTracker, url: String, retryAfter: String? = null) {
        tracker.recordResponse(url, 429, retryAfter?.let { mapOf("Retry-After" to listOf(it)) } ?: emptyMap())
        advanceUntilIdle()
    }

    private fun store(host: String, untilEpochMs: Long) =
        file.writeText("""{"$host":{"untilEpochMs":$untilEpochMs,"coversSubdomains":true}}""")

    private fun kill() {
        processes.forEach { it.cancel() }
        processes.clear()
    }

    @Test fun `a hold outlives the process with its original expiry (ADR 0315)`() = runTest {
        val start = now.get()
        record429(start(), "https://nhentai.net/api", retryAfter = "1800")
        kill()
        now.addAndGet(600_000L)

        val restarted = start()

        assertTrue(restarted.isRateLimited("https://i.nhentai.net/1.jpg"))
        assertEquals(mapOf("nhentai.net" to RateLimit(start + 1_800_000L, coversSubdomains = true)), restarted.rateLimits())
    }

    @Test fun `a shared host's hold still leaves its subdomains alone after a restart, a site's own hold still covers them (ADR 0315)`() = runTest {
        val tracker = start(tracker(ownsSite = { it == "nhentai.net" }))
        record429(tracker, "https://google.com/search")
        record429(tracker, "https://nhentai.net/api")
        kill()

        val restarted = start()

        assertEquals(
            listOf(true, false, true),
            listOf("https://google.com/", "https://drive.google.com/", "https://i.nhentai.net/1.jpg").map(restarted::isRateLimited),
        )
    }

    @Test fun `a missing or corrupt file means no holds, a corrupt one is set aside, and the next hold replaces it (ADR 0315)`() = runTest {
        file.writeText("{not json")
        val tracker = start()
        assertTrue(tracker.rateLimits().isEmpty())
        assertTrue(directory.list()!!.any { it.startsWith("rate_limits.json.corrupt-") })

        record429(tracker, "https://iwara.tv/")
        assertTrue(file.readText().contains("iwara.tv"))
        kill()
        file.delete()
        assertTrue(start().rateLimits().isEmpty())
    }

    @Test fun `stored holds are merged with a limit that arrived first and are never overwritten by an empty start (ADR 0315)`() = runTest {
        store("stored.test", now.get() + 1_200_000L)
        val tracker = tracker()
        tracker.recordResponse("https://early.test/", 429, emptyMap())

        start(tracker)

        assertTrue(file.readText().contains("stored.test"))
        assertTrue(file.readText().contains("early.test"))
        assertEquals(setOf("stored.test", "early.test"), tracker.rateLimits().keys)
    }

    @Test fun `more 429s during a hold rewrite the file only when the hold moves a minute or more (ADR 0315)`() = runTest {
        val tracker = start()
        val first = now.get() + 600_000L
        record429(tracker, "https://nhentai.net/")
        assertTrue(file.readText().contains("$first"))
        now.addAndGet(30_000L)
        record429(tracker, "https://nhentai.net/")
        record429(tracker, "https://nhentai.net/")
        assertTrue(file.readText().contains("$first"))

        now.addAndGet(60_000L)
        record429(tracker, "https://nhentai.net/")
        assertTrue(file.readText().contains("${now.get() + 600_000L}"))
    }

    @Test fun `a save that failed is made on the next change (ADR 0315)`() = runTest {
        val blocker = File(directory, "blocked").apply { createNewFile() }
        val held = File(blocker, "rate_limits.json")
        val tracker = start(at = held)
        record429(tracker, "https://nhentai.net/")
        assertFalse(held.exists())

        blocker.delete()
        blocker.mkdir()
        now.addAndGet(1_000L)
        record429(tracker, "https://nhentai.net/")

        assertTrue(held.readText().contains("nhentai.net"))
    }

    @Test fun `a hold the restore shortened is written back, so a clock set back holds a site at most an hour in all (ADR 0315)`() = runTest {
        store("ahead.test", now.get() + 36_000_000L)
        assertEquals(mapOf("ahead.test" to RateLimit(now.get() + 3_600_000L, coversSubdomains = true)), start().rateLimits())
        assertTrue(file.readText().contains("${now.get() + 3_600_000L}"))
        kill()
        now.addAndGet(7_200_000L)

        assertTrue(start().rateLimits().isEmpty())
    }

    @Test fun `an ordinary start with nothing held writes nothing (ADR 0315)`() = runTest {
        start().record("https://down.test/", HostOutageKind.MAINTENANCE)
        advanceUntilIdle()
        assertFalse(file.exists())
    }
}
