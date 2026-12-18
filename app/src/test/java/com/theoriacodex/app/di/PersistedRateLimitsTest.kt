package com.theoriacodex.app.di

import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.sources.http.HostOutageTracker
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistedRateLimitsTest {
    private val directory = Files.createTempDirectory("rate-limits").toFile()
    private val file = File(directory, "rate_limit_holds.json")
    private var now = 1_700_000_000_000L
    private val scopes = mutableListOf<CoroutineScope>()

    @After fun tearDown() {
        scopes.forEach { it.cancel() }
        directory.deleteRecursively()
    }

    private suspend fun start(tracker: HostOutageTracker = HostOutageTracker(clock = { now })): HostOutageTracker {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also(scopes::add)
        PersistedRateLimits(file, tracker, scope).restoring.join()
        return tracker
    }

    private suspend fun awaitFile(expected: String) = withTimeout(5_000L) {
        while (!file.exists() || !file.readText().contains(expected)) delay(10L)
    }

    @Test fun `a hold outlives the process with its original expiry (ADR 0315)`() = runBlocking {
        start().recordResponse("https://nhentai.net/api", 429, mapOf("Retry-After" to listOf("1800")))
        awaitFile("nhentai.net")
        scopes.forEach { it.cancel() }
        now += 600_000L

        val restarted = start()

        assertTrue(restarted.isRateLimited("https://i.nhentai.net/1.jpg"))
        assertEquals(mapOf("nhentai.net" to 1_700_000_000_000L + 1_800_000L), restarted.rateLimits())
    }

    @Test fun `a missing or corrupt file means no holds, and the next hold replaces it (ADR 0315)`() = runBlocking {
        file.writeText("{not json")
        val tracker = start()
        assertTrue(tracker.rateLimits().isEmpty())

        tracker.recordResponse("https://iwara.tv/", 429, emptyMap())
        awaitFile("iwara.tv")
        file.delete()
        assertTrue(start(HostOutageTracker(clock = { now })).rateLimits().isEmpty())
    }

    @Test fun `stored holds are merged with a limit that arrived first and are never overwritten by an empty start (ADR 0315)`() = runBlocking {
        file.writeText("""{"stored.test":${now + 1_200_000L}}""")
        val tracker = HostOutageTracker(clock = { now })
        tracker.recordResponse("https://early.test/", 429, emptyMap())

        start(tracker)
        awaitFile("early.test")

        assertTrue(file.readText().contains("stored.test"))
        assertEquals(setOf("stored.test", "early.test"), tracker.rateLimits().keys)
    }

    @Test fun `more 429s during a hold rewrite the file only when the hold moves a minute or more (ADR 0315)`() = runBlocking {
        val tracker = start()
        val first = now + 600_000L
        tracker.recordResponse("https://nhentai.net/", 429, emptyMap())
        awaitFile("$first")
        now += 30_000L
        tracker.recordResponse("https://nhentai.net/", 429, emptyMap())
        tracker.recordResponse("https://nhentai.net/", 429, emptyMap())
        delay(200L)
        assertTrue(file.readText().contains("$first"))

        now += 60_000L
        tracker.recordResponse("https://nhentai.net/", 429, emptyMap())
        awaitFile("${now + 600_000L}")
    }

    @Test fun `a hold the restore shortened is written back, so a clock set back holds a site at most an hour in all (ADR 0315)`() = runBlocking {
        file.writeText("""{"ahead.test":${now + 36_000_000L}}""")
        assertEquals(mapOf("ahead.test" to now + 3_600_000L), start().rateLimits())
        awaitFile("${now + 3_600_000L}")
        scopes.forEach { it.cancel() }
        now += 7_200_000L

        assertTrue(start(HostOutageTracker(clock = { now })).rateLimits().isEmpty())
    }

    @Test fun `an ordinary start with nothing held writes nothing (ADR 0315)`() = runBlocking {
        start().record("https://down.test/", HostOutageKind.MAINTENANCE)
        delay(200L)
        assertFalse(file.exists())
    }
}
