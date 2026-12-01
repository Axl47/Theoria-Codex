package com.theoriacodex.app.update

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReleaseDiscoveryTest {
    @get:Rule val temporary = TemporaryFolder()

    private var now = 1_000_000L
    private val feed = ScriptedFeed()
    private val store = FakeUpdateStateStore()
    private val release = sampleRemote(releaseId = 12L, versionCode = 12)
    private val newer = sampleRemote(releaseId = 13L, versionCode = 13)

    private fun TestScope.updater(installed: Int = 10, feedClient: UpdateFeedClient = feed) =
        testUpdater(backgroundScope, feedClient, store, { now }, { installed }, temporary.root)

    @Test
    fun `a cached list answers automatic checks until the cooldown ends, then asks with its ETag (ADR 0237)`() = runTest {
        feed.serve(release, etag = "\"v1\"")
        val updater = updater()

        assertEquals(release, updater.checkForEligibleUpdate().getOrNull())
        assertEquals(ReleaseFeedCache(listOf(release), "\"v1\""), store.snapshot.releaseFeedCache)
        assertEquals(now + DiscoveryPolicy.SUCCESS_COOLDOWN_MS, store.snapshot.nextAutomaticCheckAtEpochMs)

        now += DiscoveryPolicy.SUCCESS_COOLDOWN_MS - 1L
        assertEquals(release, updater.checkForEligibleUpdate().getOrNull())
        assertEquals(listOf<String?>(null), feed.etags)

        now += 2L
        feed.answer = { ReleaseFeedResponse.NotModified }
        assertEquals(release, updater.checkForEligibleUpdate().getOrNull())
        assertEquals(listOf(null, "\"v1\""), feed.etags)
    }

    @Test
    fun `a 304 after a restart keeps the cached list and judges it by the current version and decisions (ADR 0237)`() = runTest {
        feed.serve(release, etag = "\"v1\"")
        updater(installed = 10).checkForEligibleUpdate()
        now += DiscoveryPolicy.SUCCESS_COOLDOWN_MS + 1L
        feed.answer = { ReleaseFeedResponse.NotModified }

        assertNull(updater(installed = 12).checkForEligibleUpdate().getOrNull())
        assertEquals(ReleaseFeedCache(listOf(release), "\"v1\""), store.snapshot.releaseFeedCache)
        assertEquals(now + DiscoveryPolicy.SUCCESS_COOLDOWN_MS, store.snapshot.nextAutomaticCheckAtEpochMs)
        assertEquals(release.releaseId, store.snapshot.lastSeenReleaseId)

        now += DiscoveryPolicy.SUCCESS_COOLDOWN_MS + 1L
        store.snapshot = store.snapshot.copy(ignoredReleaseId = release.releaseId)
        assertNull(updater(installed = 10).checkForEligibleUpdate().getOrNull())
        assertEquals(listOf(null, "\"v1\"", "\"v1\""), feed.etags)
    }

    @Test
    fun `a 304 without a cached list gets one unconditional retry inside the same check (ADR 0237)`() = runTest {
        feed.queued += { ReleaseFeedResponse.NotModified }
        feed.serve(release, etag = "\"v2\"")
        assertEquals(release, updater().checkForEligibleUpdate().getOrNull())
        assertEquals(listOf<String?>(null, null), feed.etags)

        store.snapshot = UpdateStateSnapshot()
        feed.answer = { ReleaseFeedResponse.NotModified }
        assertTrue(updater().checkForEligibleUpdate().isFailure)
        assertEquals(4, feed.calls)
        assertNull(store.snapshot.releaseFeedCache)
        assertEquals(now + DiscoveryPolicy.FAILURE_COOLDOWN_MS, store.snapshot.nextAutomaticCheckAtEpochMs)
    }

    @Test
    fun `a 200 replaces the list, ETag and deadlines in one write and drops a stale ETag (ADR 0237)`() = runTest {
        store.snapshot = UpdateStateSnapshot(
            releaseFeedCache = ReleaseFeedCache(listOf(release), "\"old\""),
            retryNotBeforeEpochMs = now - 1L,
        )
        feed.serve(newer)

        updater().checkForEligibleUpdate()

        assertEquals(listOf<String?>("\"old\""), feed.etags)
        assertEquals(ReleaseFeedCache(listOf(newer), etag = null), store.snapshot.releaseFeedCache)
        assertNull(store.snapshot.retryNotBeforeEpochMs)
        assertEquals(1, store.transactionCount)
    }

    @Test
    fun `403 and 429 hold every check, manual included, for at least an hour or the server's later deadline (ADR 0237)`() = runTest {
        feed.answer = { ReleaseFeedResponse.Throttled(retryAfterSeconds = 60L, resetEpochSeconds = null) }
        val updater = updater()

        val held = updater.checkForEligibleUpdate().exceptionOrNull()
        assertEquals(now + DiscoveryPolicy.MIN_THROTTLE_HOLD_MS, (held as UpdateCheckHeldException).retryNotBeforeEpochMs)
        assertEquals(now + DiscoveryPolicy.MIN_THROTTLE_HOLD_MS, store.snapshot.retryNotBeforeEpochMs)

        now += DiscoveryPolicy.MIN_THROTTLE_HOLD_MS - 1L
        updater.checkForEligibleUpdate()
        assertTrue(updater.checkNow().exceptionOrNull() is UpdateCheckHeldException)
        assertEquals(1, feed.calls)

        val hour = DiscoveryPolicy.MIN_THROTTLE_HOLD_MS
        fun hold(retryAfter: Long?, reset: Long?) =
            DiscoveryPolicy.throttleHold(0L, ReleaseFeedResponse.Throttled(retryAfter, reset))
        assertEquals(hour, hold(null, null))
        assertEquals(2L * hour, hold(7_200L, null))
        assertEquals(3L * hour, hold(60L, 3L * 3_600L))
        assertEquals(DiscoveryPolicy.MAX_THROTTLE_HOLD_MS, hold(Long.MAX_VALUE, Long.MAX_VALUE))
    }

    @Test
    fun `a failed check keeps the cached list, retries after fifteen minutes and only a manual check reports it (ADR 0237)`() = runTest {
        feed.serve(release)
        val updater = updater()
        updater.checkForEligibleUpdate()
        now += DiscoveryPolicy.SUCCESS_COOLDOWN_MS + 1L
        feed.answer = { throw IOException("offline") }

        assertEquals(release, updater.checkForEligibleUpdate().getOrNull())
        assertEquals(listOf(release), store.snapshot.releaseFeedCache?.entries)
        assertEquals(now + DiscoveryPolicy.FAILURE_COOLDOWN_MS, store.snapshot.nextAutomaticCheckAtEpochMs)
        assertEquals(ReleaseFeedState(listOf(release), ReleaseFeedPhase.Unavailable), updater.feed.value)
        assertTrue(updater.checkNow().isFailure)
        assertEquals(3, feed.calls)
    }

    @Test
    fun `an empty release list is cached and differs from having no cache (ADR 0237)`() = runTest {
        feed.serve()
        val updater = updater()

        assertNull(updater.checkForEligibleUpdate().getOrNull())
        assertEquals(ReleaseFeedCache(emptyList(), etag = null), store.snapshot.releaseFeedCache)
        assertEquals(emptyList<RemoteUpdate>(), updater.releaseHistory())
        assertEquals(1, feed.calls)
    }

    @Test
    fun `a crowded search cut off by the time budget caches nothing (ADR 0237)`() = runTest {
        val next = "https://api.github.com/repositories/1/releases?per_page=50&page=2"
        val http = PagedHttp(
            mapOf(
                FIRST_PAGE to { page(200, "[${releaseJson(1L, "models-vision-1")}]", "Link" to "<$next>; rel=\"next\"") },
                next to { awaitCancellation() },
            ),
        )
        val client = GitHubReleaseFeedClient("owner", "repo", "app.apk", "https://api.github.com", http)

        assertTrue(updater(feedClient = client).checkForEligibleUpdate().isFailure)

        assertEquals(DiscoveryPolicy.BUDGET_MS, testScheduler.currentTime)
        assertEquals(listOf(FIRST_PAGE, next), http.urls)
        assertNull(store.snapshot.releaseFeedCache)
        assertEquals(now + DiscoveryPolicy.FAILURE_COOLDOWN_MS, store.snapshot.nextAutomaticCheckAtEpochMs)
    }

    @Test
    fun `automatic, manual and What's New checks share one request (ADR 0237)`() = runTest {
        val gate = CompletableDeferred<Unit>()
        feed.answer = {
            gate.await()
            ReleaseFeedResponse.Releases(listOf(release), etag = null)
        }
        val updater = updater()

        val automatic = async { updater.checkForEligibleUpdate() }
        val manual = async { updater.checkNow() }
        val history = async { updater.releaseHistory() }
        runCurrent()
        gate.complete(Unit)

        assertEquals(release, automatic.await().getOrNull())
        assertEquals(release, manual.await().getOrNull())
        assertEquals(listOf(release), history.await())
        assertEquals(1, feed.calls)
    }

    @Test
    fun `a manual check skips the success cooldown, repeats within a minute reuse it, later ones ask again (ADR 0237)`() = runTest {
        feed.serve(release)
        val updater = updater()
        updater.checkForEligibleUpdate()

        assertEquals(release, updater.checkNow().getOrNull())
        assertEquals(2, feed.calls)
        now += DiscoveryPolicy.MANUAL_DEBOUNCE_MS - 1L
        assertEquals(release, updater.checkNow().getOrNull())
        assertEquals(2, feed.calls)
        now += 1L
        updater.checkNow()
        assertEquals(3, feed.calls)
    }

    @Test
    fun `a manual check that joins a running automatic check counts toward the debounce (ADR 0237)`() = runTest {
        val gate = CompletableDeferred<Unit>()
        feed.answer = {
            gate.await()
            ReleaseFeedResponse.Releases(listOf(release), etag = null)
        }
        val updater = updater()
        val automatic = async { updater.checkForEligibleUpdate() }
        runCurrent()
        val manual = async { updater.checkNow() }
        runCurrent()
        gate.complete(Unit)
        automatic.await()
        manual.await()

        assertEquals(release, updater.checkNow().getOrNull())
        assertEquals(1, feed.calls)
    }

    @Test
    fun `a deadline further ahead than its own longest window no longer holds checks (ADR 0237)`() = runTest {
        store.snapshot = UpdateStateSnapshot(
            nextAutomaticCheckAtEpochMs = now + DiscoveryPolicy.SUCCESS_COOLDOWN_MS + 1L,
            retryNotBeforeEpochMs = now + DiscoveryPolicy.MAX_THROTTLE_HOLD_MS + 1L,
        )
        feed.serve(release)

        assertEquals(release, updater().checkForEligibleUpdate().getOrNull())
        assertEquals(1, feed.calls)
        val full = UpdateStateSnapshot(
            nextAutomaticCheckAtEpochMs = now + DiscoveryPolicy.SUCCESS_COOLDOWN_MS,
            retryNotBeforeEpochMs = now + DiscoveryPolicy.MAX_THROTTLE_HOLD_MS,
        )
        assertFalse(DiscoveryPolicy.automaticDue(full.copy(retryNotBeforeEpochMs = null), now))
        assertTrue(DiscoveryPolicy.held(full, now))
    }

    @Test
    fun `initialization publishes the stored list before the first request and runs once (ADR 0237)`() = runTest {
        val pending = PendingPostInstallChangelog(
            releaseId = release.releaseId,
            fromVersionCode = 11,
            versionCode = 12,
            tagName = release.tagName,
            commitShaShort = release.commitShaShort,
        )
        store.snapshot = UpdateStateSnapshot(
            releaseFeedCache = ReleaseFeedCache(listOf(release)),
            pendingPostInstallChangelog = pending,
        )
        val updater = updater(installed = 12)
        var seenAtRequest: ReleaseFeedState? = null
        feed.answer = {
            seenAtRequest = updater.feed.value
            ReleaseFeedResponse.NotModified
        }
        assertEquals(ReleaseFeedState(), updater.feed.value)

        updater.checkForEligibleUpdate()

        assertEquals(ReleaseFeedState(listOf(release), ReleaseFeedPhase.Checking), seenAtRequest)
        assertEquals(pending, store.snapshot.lastInstalledChangelog)
        store.snapshot = store.snapshot.copy(lastInstalledChangelog = null)
        updater.releaseHistory()
        assertNull(store.snapshot.lastInstalledChangelog)
    }

    @Test
    fun `What's New answers from the cache at once and refreshes a due list in the background (ADR 0237)`() = runTest {
        store.snapshot = UpdateStateSnapshot(releaseFeedCache = ReleaseFeedCache(listOf(release)))
        val gate = CompletableDeferred<Unit>()
        feed.answer = {
            gate.await()
            ReleaseFeedResponse.Releases(listOf(newer, release), etag = null)
        }
        val updater = updater()

        assertEquals(listOf(release), updater.releaseHistory())
        runCurrent()
        assertEquals(1, feed.calls)
        gate.complete(Unit)
        runCurrent()

        assertEquals(listOf(newer, release), updater.releaseHistory())
        assertEquals(1, feed.calls)
    }
}
