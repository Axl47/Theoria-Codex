package com.theoriacodex.app.statistics

import com.theoriacodex.data.repository.CodexUsageTarget
import com.theoriacodex.data.repository.DailyUsageDuration
import com.theoriacodex.data.repository.InMemoryStatisticsRepository
import com.theoriacodex.data.repository.StatisticsThumbnailStore
import com.theoriacodex.data.repository.UsageDurationDelta
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class ThumbnailStatisticsRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `a post seen before the first snapshot keeps retained thumbnails (ADR 0037)`() = runTest {
        val delegate = InMemoryStatisticsRepository()
        delegate.recordCodexPostOpen(MAIN, "codex", "PIXIV:42", "Post")
        val store = StatisticsThumbnailStore(temporary.newFolder())
        store.reconcile(setOf("PIXIV:42"), mapOf("PIXIV:42" to { file -> file.writeText("image"); true }))
        val repository = ThumbnailStatisticsRepository(delegate, backgroundScope, store) { _, _ -> false }

        repository.recordPostAvailable(post("7"))
        runCurrent()

        assertTrue(repository.observeLifetime(MAIN).first().thumbnails.containsKey("PIXIV:42"))
    }

    @Test fun `fetch failure never blocks recording and only promotion or available post retries (ADR 0037)`() = runTest {
        val delegate = InMemoryStatisticsRepository()
        var requests = 0
        var offline = true
        val repository = ThumbnailStatisticsRepository(delegate, backgroundScope,
            StatisticsThumbnailStore(temporary.newFolder())) { _, file ->
            requests++
            if (offline) throw IOException("offline")
            file.writeText("image")
            true
        }
        runCurrent()
        val post = post("42")
        repository.recordPostAvailable(post)
        runCurrent()
        assertEquals(0, requests)
        repository.recordCodexPostOpen(MAIN, "codex", "PIXIV:42", "Post")
        runCurrent()
        assertEquals(1, requests)
        assertEquals(1L, delegate.observeLifetime(MAIN).first().codexStatistics.getValue("codex")
            .posts.getValue("PIXIV:42").opens)
        repository.addUsage(MAIN, listOf(DailyUsageDuration(LocalDate.of(2026, 1, 1), UsageDurationDelta(totalMs = 300L))), CodexUsageTarget("codex", "PIXIV:42"))
        repository.observeLifetime(MAIN).first()
        runCurrent()
        assertEquals(2, requests)
        assertTrue(repository.observeLifetime(MAIN).first().thumbnails.isEmpty())
        offline = false
        repository.recordPostAvailable(post)
        runCurrent()
        assertEquals(3, requests)
        assertTrue(repository.observeLifetime(MAIN).first().thumbnails.containsKey("PIXIV:42"))
        repository.observeLifetime(MAIN).first()
        runCurrent()
        assertEquals(3, requests)
    }

    @Test fun `a fetch that hangs is abandoned after 15 seconds and the next available post retries (ADR 0037)`() = runTest {
        val delegate = InMemoryStatisticsRepository()
        var requests = 0
        var hang = true
        val repository = ThumbnailStatisticsRepository(delegate, backgroundScope,
            StatisticsThumbnailStore(temporary.newFolder())) { _, file ->
            requests++
            if (hang) awaitCancellation()
            file.writeText("image")
            true
        }
        runCurrent()
        val post = post("42")
        repository.recordPostAvailable(post)
        repository.recordCodexPostOpen(MAIN, "codex", "PIXIV:42", "Post")
        runCurrent()
        hang = false
        repository.recordPostAvailable(post)

        advanceTimeBy(14_999)
        runCurrent()
        assertEquals(1, requests)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(2, requests)
        assertTrue(repository.observeLifetime(MAIN).first().thumbnails.containsKey("PIXIV:42"))
    }

    @Test fun `each fetch in a pass gets its own 15 seconds (ADR 0037)`() = runTest {
        val delegate = InMemoryStatisticsRepository()
        val started = mutableListOf<Long>()
        val repository = ThumbnailStatisticsRepository(delegate, backgroundScope,
            StatisticsThumbnailStore(temporary.newFolder())) { _, _ ->
            started += testScheduler.currentTime
            awaitCancellation()
        }
        runCurrent()
        listOf("42", "43").forEach { repository.recordPostAvailable(post(it)) }
        runCurrent()
        listOf("42", "43").forEach { repository.recordCodexPostOpen(MAIN, "codex", "PIXIV:$it", "Post") }
        runCurrent()
        val first = started.single()

        advanceTimeBy(30_001)
        runCurrent()

        assertEquals(listOf(first, first + 15_000), started)
    }

    @Test fun `statistics updates outside Codex rankings skip the thumbnail directory pass (ADR 0037)`() = runTest {
        val delegate = InMemoryStatisticsRepository()
        val directory = temporary.newFolder()
        val repository = ThumbnailStatisticsRepository(delegate, backgroundScope,
            StatisticsThumbnailStore(directory)) { _, _ -> false }
        repository.recordCodexPostOpen(MAIN, "codex", "PIXIV:42", "Post")
        runCurrent()
        val marker = directory.resolve("unowned").apply { writeText("x") }

        repository.recordWatchedPost(MAIN, SourceKey.PIXIV, setOf("tag"))
        repository.recordAppOpen(MAIN)
        runCurrent()
        assertTrue(marker.exists())

        repository.recordCodexPostOpen(MAIN, "codex", "PIXIV:7", "Other")
        runCurrent()
        assertFalse(marker.exists())
    }

    @Test fun `a yearly view carries thumbnails for its promoted posts`() = runTest {
        val clock = SettableClock(Instant.parse("2026-06-01T12:00:00Z"))
        val repository = fetchingRepository(InMemoryStatisticsRepository(clock = clock))
        repository.recordPostAvailable(post("1"))
        repository.recordCodexPostOpen(MAIN, "codex", "PIXIV:1", "Post")
        runCurrent()

        val year = repository.observeYear(MAIN, 2026).first()

        assertNotNull(year?.statistics?.thumbnails?.get("PIXIV:1"))
    }

    @Test fun `a post promoted in an earlier year keeps its thumbnail after later years shift the lifetime ranking (ADR 0037)`() = runTest {
        val clock = SettableClock(Instant.parse("2026-06-01T12:00:00Z"))
        val repository = fetchingRepository(InMemoryStatisticsRepository(clock = clock))
        repository.recordPostAvailable(post("1"))
        repository.recordCodexPostOpen(MAIN, "codex", "PIXIV:1", "Post")
        runCurrent()
        clock.now = Instant.parse("2027-06-01T12:00:00Z")
        (2..6).forEach { id ->
            repository.recordPostAvailable(post("$id"))
            repeat(2) { repository.recordCodexPostOpen(MAIN, "codex", "PIXIV:$id", "Post") }
        }
        runCurrent()

        val lifetime = repository.observeLifetime(MAIN).first()

        assertFalse("PIXIV:1" in lifetime.codexStatistics.getValue("codex").posts.entries
            .sortedByDescending { it.value.opens }.take(5).map { it.key })
        assertTrue(lifetime.thumbnails.containsKey("PIXIV:1"))
    }

    @Test fun `deleting a profile drops only the thumbnails no other profile promotes (ADR 0037)`() = runTest {
        val directory = temporary.newFolder()
        val repository = ThumbnailStatisticsRepository(
            InMemoryStatisticsRepository(), backgroundScope, StatisticsThumbnailStore(directory),
        ) { _, file -> file.writeText("image"); true }
        runCurrent()
        (1..3).forEach { repository.recordPostAvailable(post("$it")) }
        listOf("1", "2").forEach { repository.recordCodexPostOpen(MAIN, "codex", "PIXIV:$it", "Post") }
        listOf("2", "3").forEach { repository.recordCodexPostOpen(ALT, "codex", "PIXIV:$it", "Post") }
        runCurrent()
        assertEquals(setOf("PIXIV:1", "PIXIV:2"), repository.observeLifetime(MAIN).first().thumbnails.keys)
        assertEquals(setOf("PIXIV:2", "PIXIV:3"), repository.observeLifetime(ALT).first().thumbnails.keys)
        assertEquals(3, directory.listFiles().orEmpty().size)

        repository.deleteProfileStatistics(ALT)
        runCurrent()

        assertEquals(setOf("PIXIV:1", "PIXIV:2"), repository.observeLifetime(MAIN).first().thumbnails.keys)
        assertEquals(2, directory.listFiles().orEmpty().size)
    }

    @Test fun `deleting a profile does not block on an in-flight fetch or let it recreate the deleted thumbnail`() = runTest {
        val directory = temporary.newFolder()
        val fetchStarted = CompletableDeferred<Unit>()
        val releaseFetch = CompletableDeferred<Unit>()
        val repository = ThumbnailStatisticsRepository(
            InMemoryStatisticsRepository(), backgroundScope, StatisticsThumbnailStore(directory),
        ) { post, file ->
            if (post.id.sourcePostId == "3") {
                fetchStarted.complete(Unit)
                releaseFetch.await()
            }
            file.writeText("image")
            true
        }
        runCurrent()
        repository.recordPostAvailable(post("3"))
        repository.recordCodexPostOpen(ALT, "codex", "PIXIV:3", "Post")
        runCurrent()
        fetchStarted.await()

        repository.deleteProfileStatistics(ALT)
        releaseFetch.complete(Unit)
        runCurrent()

        assertTrue(repository.observeLifetime(ALT).first().thumbnails.isEmpty())
        assertEquals(0, directory.listFiles().orEmpty().size)
    }

    @Test fun `pruneUnpromoted reads the latest promotions inside the store lock so concurrent promotions survive`() = runTest {
        val directory = temporary.newFolder()
        val store = StatisticsThumbnailStore(directory)
        var promoted = setOf("PIXIV:1")
        store.reconcile(promoted, mapOf("PIXIV:1" to { file -> file.writeText("one"); true }))
        val holdingLock = CompletableDeferred<Unit>()
        val releaseLock = CompletableDeferred<Unit>()
        var delayedRead = false
        var calls = 0

        val first = async {
            store.reconcile(
                promoted = setOf("PIXIV:1", "PIXIV:2"),
                candidates = mapOf("PIXIV:2" to { file -> file.writeText("two"); true }),
                currentPromoted = {
                    if (++calls == 3) {
                        holdingLock.complete(Unit)
                        releaseLock.await()
                        promoted = setOf("PIXIV:1", "PIXIV:2")
                    }
                    setOf("PIXIV:1", "PIXIV:2")
                },
            )
        }
        holdingLock.await()
        val delayedPrune = async { store.pruneUnpromoted { delayedRead = true; promoted } }
        runCurrent()
        assertFalse(delayedRead)
        releaseLock.complete(Unit)
        first.await()
        val retained = delayedPrune.await()

        assertTrue(delayedRead)
        assertEquals(setOf("PIXIV:1", "PIXIV:2"), retained.keys)
        assertEquals(2, directory.listFiles().orEmpty().size)
    }

    private fun kotlinx.coroutines.test.TestScope.fetchingRepository(delegate: InMemoryStatisticsRepository) =
        ThumbnailStatisticsRepository(delegate, backgroundScope, StatisticsThumbnailStore(temporary.newFolder())) { _, file ->
            file.writeText("image")
            true
        }.also { runCurrent() }

    private class SettableClock(var now: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = now
    }

    private fun post(id: String) = Post(PostId(SourceKey.PIXIV, id), ImageRef("https://example.test/$id", null, null),
        null, pageUrl = null, width = null, height = null, canonicalTags = emptyList(),
        rawTags = emptyList(), authorName = null, createdAtEpochMs = null)

    private companion object {
        const val MAIN = "profile-main"
        const val ALT = "profile-alt"
    }
}
