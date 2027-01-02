package com.theoriacodex.app.media

import com.theoriacodex.data.repository.FileBackedCacheRepository
import com.theoriacodex.data.repository.OfflineMediaStore
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoQuality
import com.theoriacodex.domain.model.VideoVariant
import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.sources.http.HostUnavailableException
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineMediaCoordinatorTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `retry skips complete posts and multiple owners share offline media`() = runTest {
        val store = OfflineMediaStore(temporary.newFolder(), ioDispatcher = StandardTestDispatcher(testScheduler))
        var fail = true
        val acquisitions = mutableListOf<String>()
        val coordinator = OfflineMediaCoordinator(store, backgroundScope, { it }, { it.media }, { post, _, file ->
            acquisitions += post.id.sourcePostId
            if (post.id.sourcePostId == "b" && fail) throw IOException("offline")
            file.writeText("bytes")
        })
        coordinator.makeAvailableOffline("codex:a", listOf(post("a"), post("b"), post("a")))
        val first = coordinator.jobs.first { it["codex:a"]?.isRunning == false }.getValue("codex:a")
        assertEquals(1, first.completedPosts)
        assertEquals(setOf(post("b").id), first.failedPosts)
        assertNotNull(first.failureMessage)
        fail = false
        coordinator.retry("codex:a")
        val retried = coordinator.jobs.first { it["codex:a"]?.let { job -> !job.isRunning && job.failedPosts.isEmpty() } == true }
        assertEquals(2, retried.getValue("codex:a").completedPosts)
        assertEquals(listOf("a", "b", "b"), acquisitions)
        coordinator.makeAvailableOffline("codex:b", listOf(post("a")))
        coordinator.jobs.first { it["codex:b"]?.isRunning == false }
        coordinator.remove("codex:a")
        assertNotNull(coordinator.find(post("a").id))
        assertNull(coordinator.find(post("b").id))
        coordinator.clear()
        assertEquals(0, store.snapshot.value!!.postCount)
        assertTrue(coordinator.jobs.value.isEmpty())
    }

    @Test
    fun `a save stopped by a site's rate limit says so instead of blaming the connection (ADR 0050)`() = runTest {
        val coordinator = OfflineMediaCoordinator(
            OfflineMediaStore(temporary.newFolder(), ioDispatcher = StandardTestDispatcher(testScheduler)), backgroundScope, { it },
            { it.media }, { _, _, _ -> throw HostUnavailableException("cdn.example", HostOutageKind.RATE_LIMITED) },
        )

        coordinator.makeAvailableOffline("limited", listOf(post("held")))
        val job = coordinator.jobs.first { it["limited"]?.isRunning == false }.getValue("limited")

        assertEquals("Some posts could not be saved because a site is limiting requests. Retry later.", job.failureMessage)
    }

    @Test
    fun `deadline fails one post while explicit cancellation remains cancellation`() = runTest {
        val started = CompletableDeferred<Unit>()
        val coordinator = OfflineMediaCoordinator(
            OfflineMediaStore(temporary.newFolder(), ioDispatcher = StandardTestDispatcher(testScheduler)), backgroundScope, { post ->
                if (post.id.sourcePostId == "slow") {
                    started.complete(Unit)
                    awaitCancellation()
                }
                post
            }, { it.media }, { _, _, file -> file.writeText("bytes") }, resolveTimeoutMs = 50L,
        )
        coordinator.makeAvailableOffline("timed", listOf(post("slow"), post("good")))
        started.await()
        val timed = coordinator.jobs.first { it["timed"]?.isRunning == false }.getValue("timed")
        assertEquals(1, timed.completedPosts)
        assertEquals(setOf(post("slow").id), timed.failedPosts)
        assertFalse(timed.isCancelled)

        coordinator.makeAvailableOffline("cancelled", listOf(post("slow")))
        coordinator.cancel("cancelled")
        val cancelled = coordinator.jobs.first { it["cancelled"]?.isCancelled == true }.getValue("cancelled")
        assertTrue(cancelled.failedPosts.isEmpty())
        assertFalse(cancelled.isRunning)
    }

    @Test
    fun `a long download is not cut off, as only looking the post up has a deadline`() = runTest {
        val coordinator = OfflineMediaCoordinator(
            OfflineMediaStore(temporary.newFolder(), ioDispatcher = StandardTestDispatcher(testScheduler)), backgroundScope, { it }, { it.media },
            { _, _, file ->
                delay(60 * 60_000L)
                file.writeText("bytes")
            },
        )

        coordinator.makeAvailableOffline("long", listOf(post("film")))
        val job = coordinator.jobs.first { it["long"]?.isRunning == false }.getValue("long")

        assertEquals(1, job.completedPosts)
        assertTrue(job.failedPosts.isEmpty())
    }

    @Test
    fun `cache on save stores actual bytes independently from disposable caches (ADR 0110)`() = runTest {
        val store = OfflineMediaStore(temporary.newFolder(), ioDispatcher = StandardTestDispatcher(testScheduler))
        val coordinator = OfflineMediaCoordinator(store, backgroundScope, { it }, { it.media }, { _, _, file ->
            file.writeText("real media")
        })
        val cache = OfflineAwareCacheRepository(FileBackedCacheRepository(temporary.newFolder()), coordinator)
        cache.cacheFull(post("saved"))
        coordinator.jobs.first { it[AUTOMATIC_OFFLINE_OWNER]?.isRunning == false }
        cache.clearFullImageCache()
        assertNotNull(coordinator.find(post("saved").id))
        assertEquals(mapOf(AUTOMATIC_OFFLINE_OWNER to setOf(post("saved").id)), store.snapshot.value!!.postsByOwner)
    }

    @Test
    fun `automatic saves return promptly accumulate during acquisition and drain without loss (ADR 0110)`() = runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val coordinator = OfflineMediaCoordinator(
            OfflineMediaStore(temporary.newFolder(), ioDispatcher = StandardTestDispatcher(testScheduler)), backgroundScope,
            { post ->
                if (post.id.sourcePostId == "first") { started.complete(Unit); finish.await() }
                post
            }, { it.media }, { _, _, file -> file.writeText("bytes") },
        )
        coordinator.saveOnCollectionSave(post("first"))
        started.await()
        coordinator.saveOnCollectionSave(post("second"))
        coordinator.saveOnCollectionSave(post("second"))
        coordinator.saveOnCollectionSave(post("third"))
        assertEquals(3, coordinator.jobs.value.getValue(AUTOMATIC_OFFLINE_OWNER).totalPosts)
        assertEquals(0, coordinator.store.snapshot.value!!.postCount)
        finish.complete(Unit)
        val completed = coordinator.jobs.first { it[AUTOMATIC_OFFLINE_OWNER]?.isRunning == false }
        assertEquals(3, completed.getValue(AUTOMATIC_OFFLINE_OWNER).completedPosts)
        assertEquals(3, coordinator.store.snapshot.value!!.postCount)
    }

    @Test
    fun `clear and owner removal cancel automatic saves still resolving and discard queued posts (ADR 0110)`() = runTest {
        for (clearAll in listOf(false, true)) {
            val started = CompletableDeferred<Unit>()
            val coordinator = OfflineMediaCoordinator(
                OfflineMediaStore(temporary.newFolder(), ioDispatcher = StandardTestDispatcher(testScheduler)), backgroundScope,
                { post ->
                    if (post.id.sourcePostId == "pending") { started.complete(Unit); awaitCancellation() }
                    post
                }, { it.media }, { _, _, file -> file.writeText("bytes") },
            )
            coordinator.saveOnCollectionSave(post("pending"))
            started.await()
            coordinator.saveOnCollectionSave(post("queued"))
            if (clearAll) coordinator.clear() else coordinator.remove(AUTOMATIC_OFFLINE_OWNER)
            assertNull(coordinator.find(post("pending").id))
            assertNull(coordinator.find(post("queued").id))
            assertTrue(coordinator.jobs.value.isEmpty())
        }
    }

    @Test
    fun `offline data saver playback restores original media duration identity`() = runTest {
        val canonical = ImageRef(
            "https://example.test/original.mp4", null, "video/mp4",
            videoVariants = listOf(VideoVariant("https://example.test/small.webm", 480, mime = "video/webm")),
        )
        val source = post("video").copy(full = canonical, media = listOf(canonical), mediaCount = null)
        val store = OfflineMediaStore(temporary.newFolder(), ioDispatcher = StandardTestDispatcher(testScheduler))
        val coordinator = OfflineMediaCoordinator(store, backgroundScope, { source },
            { it.media.map { ref -> ref.withVideoQuality(VideoQuality.DATA_SAVER, metered = true) } },
            { _, _, file -> file.writeText("webm bytes") },
        )
        coordinator.makeAvailableOffline("codex:video", listOf(source))
        coordinator.jobs.first { it["codex:video"]?.isRunning == false }
        val playback = requireNotNull(coordinator.find(source.id))
        assertEquals("video/webm", playback.full?.mime)
        assertEquals("https://example.test/small.webm", playback.full?.url)
        assertEquals(mediaDurationKey(source), mediaDurationKey(coordinator.withoutOfflineLocations(playback)))
        coordinator.clear()
        assertEquals(source, coordinator.withoutOfflineLocations(playback.copy()))
    }

    @Test
    fun `posts saved into a kept owner download alone and other owners are left alone (ADR 0110)`() = runTest {
        val store = OfflineMediaStore(temporary.newFolder(), ioDispatcher = StandardTestDispatcher(testScheduler))
        val acquisitions = mutableListOf<String>()
        val coordinator = OfflineMediaCoordinator(store, backgroundScope, { it }, { it.media }, { post, _, file ->
            acquisitions += post.id.sourcePostId
            file.writeText("bytes")
        })
        coordinator.keepOffline("codex:other", listOf(post("x")))
        coordinator.makeAvailableOffline("codex:a", listOf(post("a")))
        coordinator.jobs.first { it["codex:a"]?.isRunning == false }

        coordinator.keepOffline("codex:a", listOf(post("b")))
        val topped = coordinator.jobs.first { it["codex:a"]?.let { job -> !job.isRunning && job.completedPosts == 1 && job.totalPosts == 1 } == true }

        assertEquals(1, topped.getValue("codex:a").completedPosts)
        assertEquals(listOf("a", "b"), acquisitions)
        assertEquals(mapOf("codex:a" to setOf(post("a").id, post("b").id)), store.snapshot.value!!.postsByOwner)
        assertNull(coordinator.jobs.value["codex:other"])
    }

    @Test
    fun `posts saved before the first scan finishes wait for it to tell kept owners apart (ADR 0110)`() = runTest {
        val directory = temporary.newFolder()
        val acquisitions = mutableListOf<String>()
        val acquire: suspend (Post, ImageRef, java.io.File) -> Unit = { post, _, file ->
            acquisitions += post.id.sourcePostId
            file.writeText("bytes")
        }
        OfflineMediaStore(directory).save(post("a"), post("a").media, "codex:a") { _, file -> file.writeText("bytes"); null }
        val store = OfflineMediaStore(directory, ioDispatcher = StandardTestDispatcher(testScheduler))
        val coordinator = OfflineMediaCoordinator(store, backgroundScope, { it }, { it.media }, acquire)

        coordinator.keepOffline("codex:a", listOf(post("b")))
        coordinator.keepOffline("codex:other", listOf(post("x")))
        assertNull(store.snapshot.value)
        coordinator.jobs.first { it["codex:a"]?.isRunning == false }

        assertEquals(listOf("b"), acquisitions)
        assertEquals(mapOf("codex:a" to setOf(post("a").id, post("b").id)), store.snapshot.value!!.postsByOwner)
        assertNull(coordinator.jobs.value["codex:other"])
    }

    @Test
    fun `a cancelled request stays stopped when posts are saved until Retry runs it with them`() = runTest {
        val store = OfflineMediaStore(temporary.newFolder(), ioDispatcher = StandardTestDispatcher(testScheduler))
        val acquisitions = mutableListOf<String>()
        val coordinator = OfflineMediaCoordinator(store, backgroundScope, { it }, { it.media }, { post, _, file ->
            acquisitions += post.id.sourcePostId
            file.writeText("bytes")
        })
        coordinator.makeAvailableOffline("codex:a", listOf(post("a")))
        coordinator.cancel("codex:a")
        coordinator.keepOffline("codex:a", listOf(post("b")))
        testScheduler.advanceUntilIdle()

        assertTrue(acquisitions.isEmpty())
        assertTrue(coordinator.jobs.value.getValue("codex:a").isCancelled)

        coordinator.retry("codex:a")
        coordinator.jobs.first { it["codex:a"]?.let { job -> !job.isRunning && job.completedPosts == 2 } == true }
        assertEquals(listOf("a", "b"), acquisitions)
    }

    @Test
    fun `a post saved into an owner whose posts all failed is tried, and an owner never kept offline gets nothing (ADR 0110)`() = runTest {
        val store = OfflineMediaStore(temporary.newFolder(), ioDispatcher = StandardTestDispatcher(testScheduler))
        val acquisitions = mutableListOf<String>()
        val coordinator = OfflineMediaCoordinator(store, backgroundScope, { it }, { it.media }, { post, _, file ->
            acquisitions += post.id.sourcePostId
            if (post.id.sourcePostId == "a") throw IOException("offline")
            file.writeText("bytes")
        })
        coordinator.makeAvailableOffline("codex:a", listOf(post("a")))
        coordinator.jobs.first { it["codex:a"]?.isRunning == false }

        coordinator.keepOffline("codex:other", listOf(post("x")))
        coordinator.keepOffline("codex:a", listOf(post("b")))
        val topped = coordinator.jobs.first { it["codex:a"]?.isRunning == false }

        assertEquals(listOf("a", "b"), acquisitions)
        assertEquals(setOf(post("a").id), topped.getValue("codex:a").failedPosts)
        assertEquals(mapOf("codex:a" to setOf(post("b").id)), store.snapshot.value!!.postsByOwner)
        assertNull(topped["codex:other"])
    }

    @Test
    fun `a failed post stays for Retry through saves into a kept owner, and a post removed from it never comes back (ADR 0110)`() = runTest {
        for (removedBefore in listOf("a later save", "Retry", "making it available again")) {
            val members = mutableSetOf(post("a").id, post("x").id)
            val attempts = mutableListOf<String>()
            val coordinator = OfflineMediaCoordinator(
                OfflineMediaStore(temporary.newFolder(), ioDispatcher = StandardTestDispatcher(testScheduler)), backgroundScope, { it }, { it.media },
                { post, _, file ->
                    attempts += post.id.sourcePostId
                    if (post.id.sourcePostId == "x") throw IOException("offline")
                    file.writeText("bytes")
                }, stillWanted = { _, ids -> ids.toSet() intersect members },
            )
            suspend fun settled() = coordinator.jobs.first { it["codex:a"]?.isRunning == false }.getValue("codex:a")
            suspend fun save(id: String) {
                members += post(id).id
                coordinator.keepOffline("codex:a", listOf(post(id)))
                settled()
            }
            coordinator.makeAvailableOffline("codex:a", listOf(post("a"), post("x")))
            settled()
            save("b")
            assertEquals(setOf(post("x").id), coordinator.jobs.value.getValue("codex:a").failedPosts)
            assertEquals(listOf("a", "x", "b"), attempts)

            members -= post("x").id
            when (removedBefore) {
                "a later save" -> save("c")
                "Retry" -> coordinator.retry("codex:a")
                else -> coordinator.makeAvailableOffline("codex:a", listOf(post("a"), post("b")))
            }
            assertNull(removedBefore, settled().failureMessage)
            assertEquals(removedBefore, 1, attempts.count { it == "x" })
        }
    }

    @Test
    fun `saving a failed post again while another saves tries it again, and Cancel keeps the failure (ADR 0110)`() = runTest {
        val attempts = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val coordinator = OfflineMediaCoordinator(
            OfflineMediaStore(temporary.newFolder(), ioDispatcher = StandardTestDispatcher(testScheduler)), backgroundScope,
            { post ->
                attempts += post.id.sourcePostId
                when (post.id.sourcePostId) {
                    "x" -> throw IOException("offline")
                    "slow" -> gate.await()
                    "stopped" -> awaitCancellation()
                }
                post
            }, { it.media }, { _, _, file -> file.writeText("bytes") },
        )
        suspend fun settled() = coordinator.jobs.first { it[AUTOMATIC_OFFLINE_OWNER]?.isRunning == false }.getValue(AUTOMATIC_OFFLINE_OWNER)
        coordinator.saveOnCollectionSave(post("x"))
        settled()
        coordinator.saveOnCollectionSave(post("slow"))
        coordinator.saveOnCollectionSave(post("x"))
        gate.complete(Unit)
        assertEquals(setOf(post("x").id), settled().failedPosts)
        assertEquals(2, attempts.count { it == "x" })

        coordinator.saveOnCollectionSave(post("stopped"))
        while ("stopped" !in attempts) runCurrent()
        coordinator.cancel(AUTOMATIC_OFFLINE_OWNER)
        coordinator.saveOnCollectionSave(post("later"))
        assertEquals(1, settled().completedPosts)
        assertEquals(setOf(post("x").id), settled().failedPosts)
        assertFalse(settled().isCancelled)
    }

    @Test
    fun `an owner whose posts all left it has no job after Retry (ADR 0110)`() = runTest {
        var members = setOf(post("x").id)
        val coordinator = OfflineMediaCoordinator(
            OfflineMediaStore(temporary.newFolder(), ioDispatcher = StandardTestDispatcher(testScheduler)), backgroundScope,
            { throw IOException("offline") }, { it.media }, { _, _, _ -> }, stillWanted = { _, _ -> members },
        )
        coordinator.makeAvailableOffline("codex:a", listOf(post("x")))
        coordinator.jobs.first { it["codex:a"]?.isRunning == false }
        members = emptySet()
        coordinator.retry("codex:a")
        coordinator.jobs.first { it.isEmpty() }
    }

    @Test
    fun `the automatic queue keeps its newest 1,000 failures, leaving room for new saves (ADR 0110)`() = runTest {
        val coordinator = OfflineMediaCoordinator(
            OfflineMediaStore(temporary.newFolder(), ioDispatcher = StandardTestDispatcher(testScheduler)), backgroundScope,
            { throw IOException("offline") }, { it.media }, { _, _, _ -> },
        )
        suspend fun failures() = coordinator.jobs.first { it[AUTOMATIC_OFFLINE_OWNER]?.isRunning == false }.getValue(AUTOMATIC_OFFLINE_OWNER).failedPosts
        repeat(1_500) { coordinator.saveOnCollectionSave(post("dead-$it")) }
        assertEquals(1_500, failures().size)
        repeat(1_000) { coordinator.saveOnCollectionSave(post("new-$it")) }
        assertEquals((500 until 1_500).map { post("dead-$it").id } + (0 until 1_000).map { post("new-$it").id }, failures().toList())
    }

    @Test
    fun `a replaced preparation that already loaded cannot start a job after the removal (ADR 0110)`() = runTest {
        val (coordinator, store) = gatedCoordinator()
        val proceed = loadedPreparation(coordinator)
        coordinator.prepare("codex:a") { awaitCancellation() }
        coordinator.remove("codex:a")
        proceed.complete(Unit)
        runCurrent()
        assertTrue(coordinator.jobs.value.isEmpty())
        assertEquals(0, store.snapshot.value!!.postCount)
    }

    @Test
    fun `a cancelled preparation that already loaded cannot start a job (ADR 0110)`() = runTest {
        val (coordinator, _) = gatedCoordinator()
        val proceed = loadedPreparation(coordinator)
        coordinator.cancel("codex:a")
        proceed.complete(Unit)
        runCurrent()
        assertTrue(coordinator.jobs.value.isEmpty())
    }

    @Test
    fun `a save while clear waits on a preparation starts no job and leaves no copy (ADR 0110)`() = runTest {
        val (coordinator, store) = gatedCoordinator()
        val proceed = loadedPreparation(coordinator)
        val clearing = launch { coordinator.clear() }
        runCurrent()
        coordinator.saveOnCollectionSave(post("b"))
        proceed.complete(Unit)
        clearing.join()
        advanceUntilIdle()
        assertTrue(coordinator.jobs.value.isEmpty())
        assertEquals(0, store.snapshot.value!!.postCount)
    }

    @Test
    fun `a save made while clear or a removal runs publishes no job, and a removal leaves other owners alone (ADR 0110)`() = runTest {
        val (clearingCoordinator, _) = gatedCoordinator()
        val clearProceeds = loadedPreparation(clearingCoordinator)
        val clearing = launch { clearingCoordinator.clear() }
        runCurrent()
        clearingCoordinator.makeAvailableOffline("codex:b", listOf(post("b")))
        assertTrue(clearingCoordinator.jobs.value.isEmpty())
        clearProceeds.complete(Unit)
        clearing.join()

        val (removingCoordinator, _) = gatedCoordinator()
        val removalProceeds = loadedPreparation(removingCoordinator)
        val removing = launch { removingCoordinator.remove("codex:a") }
        runCurrent()
        removingCoordinator.makeAvailableOffline("codex:a", listOf(post("again")))
        removingCoordinator.makeAvailableOffline("codex:other", listOf(post("c")))
        assertEquals(setOf("codex:other"), removingCoordinator.jobs.value.keys)
        removalProceeds.complete(Unit)
        removing.join()
    }

    @Test
    fun `a save stays refused until the last of two removals of its owner ends (ADR 0110)`() = runTest {
        val (coordinator, _) = gatedCoordinator()
        val proceed = loadedPreparation(coordinator)
        val first = launch { coordinator.remove("codex:a") }
        val second = launch { coordinator.remove("codex:a") }
        runCurrent()
        var savedBetween: Job? = null
        val jobsBetween = mutableListOf<Set<String>>()
        listOf(first, second).forEach { removal ->
            removal.invokeOnCompletion {
                if (savedBetween == null && !(first.isCompleted && second.isCompleted)) {
                    savedBetween = launch(start = CoroutineStart.UNDISPATCHED) {
                        coordinator.makeAvailableOffline("codex:a", listOf(post("again")))
                        jobsBetween += coordinator.jobs.value.keys
                    }
                }
            }
        }
        proceed.complete(Unit)
        first.join()
        second.join()
        savedBetween?.join()

        assertEquals(listOf(emptySet<String>()), jobsBetween)
    }

    private fun TestScope.gatedCoordinator(): Pair<OfflineMediaCoordinator, OfflineMediaStore> {
        val store = OfflineMediaStore(temporary.newFolder(), ioDispatcher = StandardTestDispatcher(testScheduler))
        return OfflineMediaCoordinator(store, backgroundScope, { it }, { it.media }, { _, _, file -> file.writeText("bytes") }) to store
    }

    private suspend fun loadedPreparation(coordinator: OfflineMediaCoordinator): CompletableDeferred<Unit> {
        val loaded = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        coordinator.prepare("codex:a") { start ->
            withContext(NonCancellable) {
                loaded.complete(Unit)
                proceed.await()
            }
            start(listOf(post("a")))
        }
        loaded.await()
        return proceed
    }

    private fun post(id: String): Post {
        val ref = ImageRef("https://example.test/$id.png", null, "image/png")
        return Post(
            id = PostId(SourceKey.PIXIV, id), preview = ref, full = ref, media = listOf(ref), pageUrl = null,
            width = null, height = null, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null,
            createdAtEpochMs = null, mediaCount = 1,
        )
    }
}
