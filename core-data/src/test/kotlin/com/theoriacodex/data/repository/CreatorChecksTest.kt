package com.theoriacodex.data.repository

import com.theoriacodex.domain.adapter.CreatorPostsSourceAdapter
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.theoriacodex.domain.testing.FakeSourceAdapter

@OptIn(ExperimentalCoroutinesApi::class)
class CreatorChecksTest {
    private val settings = StoredSettings()
    private val repository = CreatorFollowsRepository(settings)
    private val sources = GatedSources()
    private val checks = CreatorChecks(repository, sources, clock = { AT })
    private val errors = mutableListOf<String>()

    @Test fun `sources are checked side by side, each within its own limit`() = runTest {
        listOf(SourceKey.PIXIV, SourceKey.IWARA, SourceKey.GELBOORU).forEach(sources::add)
        repeat(2) { round -> listOf(SourceKey.PIXIV, SourceKey.IWARA, SourceKey.GELBOORU).forEach { follow("$it-$round", it) } }

        val run = start(CheckLanes(perSource = 1))
        while (run.isActive) { sources.answer(); runCurrent() }

        assertEquals(mapOf(SourceKey.PIXIV to 1, SourceKey.IWARA to 1, SourceKey.GELBOORU to 1), sources.peakPerSource)
        assertEquals(3, sources.peakOverall)
        assertEquals(6, follows().count { it.marks.checkedAtEpochMs == AT })
    }

    @Test fun `results are written every 25 checks and the rest when the run ends`() = runTest {
        sources.add(SourceKey.PIXIV)
        repeat(26) { follow("c$it") }

        val run = start()
        repeat(24) { sources.answer(); runCurrent() }
        assertEquals(emptyList<Int>(), settings.checkedPerWrite)
        sources.answer(); runCurrent()
        assertEquals(listOf(25), settings.checkedPerWrite)
        assertTrue(run.isActive)
        sources.answer(); runCurrent()

        assertTrue(run.isCompleted)
        assertEquals(listOf(25, 1), settings.checkedPerWrite)
    }

    @Test fun `results are written every few seconds while a slow source answers`() = runTest {
        listOf(SourceKey.PIXIV, SourceKey.IWARA).forEach(sources::add)
        follow("quick")
        follow("slow", SourceKey.IWARA)

        val run = start()
        sources.answer(); runCurrent()
        assertEquals(emptyList<Int>(), settings.checkedPerWrite)
        advanceTimeBy(3_001)

        assertEquals(listOf(1), settings.checkedPerWrite)
        assertTrue(run.isActive)
        sources.answer(); runCurrent()
        assertTrue(run.isCompleted)
        assertEquals(listOf(1, 1), settings.checkedPerWrite)
    }

    @Test fun `cancelling a run still writes the checks it finished`() = runTest {
        sources.add(SourceKey.PIXIV)
        repeat(5) { follow("c$it") }

        val run = start()
        repeat(3) { sources.answer(); runCurrent() }
        run.cancel()
        runCurrent()

        assertTrue(run.isCancelled)
        assertEquals(listOf(3), settings.checkedPerWrite)
        assertEquals(listOf("c0", "c1", "c2"), follows().filter { it.marks.checkedAtEpochMs == AT }.map { it.creator.displayName })
    }

    @Test fun `a creator no source can check is reported and only marked as attempted`() = runTest {
        sources.add(SourceKey.GELBOORU, supportsCreators = false)
        follow("unregistered", SourceKey.IWARA)
        follow("unsupported", SourceKey.GELBOORU)
        val before = follows()

        start().join()

        assertEquals(listOf("unregistered", "unsupported"), errors)
        assertEquals(before.map { it.copy(attemptedAtEpochMs = AT) }, follows())
        assertEquals(0, sources.calls)
    }

    @Test fun `a creator claimed elsewhere after the run listed it is skipped`() = runTest {
        sources.add(SourceKey.PIXIV)
        follow("first")
        val second = follow("second")
        val due = { follow: FollowedCreator -> follow.attemptedAtEpochMs == null }

        val run = start(due = due)
        repository.claimCheck(second, at = AT + 50, due)
        sources.answer(); runCurrent()

        assertTrue(run.isCompleted)
        assertEquals(1, sources.calls)
        assertEquals(AT + 50, follows().single { it.membershipId == second }.attemptedAtEpochMs)
        assertEquals(null, follows().single { it.membershipId == second }.marks.checkedAtEpochMs)
    }

    @Test fun `an older check never overwrites a newer claim`() = runTest {
        val id = follow("c")
        repository.claimCheck(id, at = 20) { true }
        val claimed = follows().single()

        repository.recordChecks(mapOf(id to CheckResult(listOf(post("new")), arrivedAtEpochMs = 10)), at = 10)

        assertEquals(claimed, follows().single())
    }

    @Test fun `posts from another source are not recorded as seen`() = runTest {
        sources.add(SourceKey.PIXIV)
        follow("c")

        val run = start()
        sources.answer(post("mine"), post("theirs", SourceKey.GELBOORU))
        run.join()

        val checked = follows().single()
        assertEquals(listOf("mine"), checked.marks.knownPostIds)
        assertEquals(listOf("mine"), checked.marks.latestPostIds)
    }

    @Test fun `a check that runs past its time limit is reported`() = runTest {
        sources.add(SourceKey.PIXIV)
        follow("slow")

        val run = start()
        advanceTimeBy(CHECK_TIMEOUT_MS - 1)
        runCurrent()
        assertEquals(emptyList<String>(), errors)
        advanceTimeBy(1)
        runCurrent()

        assertTrue(run.isCompleted)
        assertEquals(listOf("slow"), errors)
        assertEquals(null, follows().single().marks.checkedAtEpochMs)
        assertEquals(AT, follows().single().attemptedAtEpochMs)
    }

    @Test fun `a failed mid-run write loses its batch and ends the run with the write's error`() = runTest {
        sources.add(SourceKey.PIXIV)
        repeat(26) { follow("c$it") }
        settings.failRecords = true

        val outcome = async { runCatching { checks.run(AT, { true }, CheckLanes(perSource = 1)) }.exceptionOrNull() }
        runCurrent()
        repeat(25) { sources.answer(); runCurrent() }

        assertTrue(outcome.await() is IOException)
        assertEquals(0, follows().count { it.marks.checkedAtEpochMs != null })
        assertEquals(25, follows().count { it.attemptedAtEpochMs == AT })
        assertEquals(25, sources.calls)
    }

    private fun TestScope.start(lanes: CheckLanes = CheckLanes(perSource = 1), due: (FollowedCreator) -> Boolean = { true }) =
        launch { checks.run(AT, due, lanes) { follow, _ -> errors += follow.creator.displayName } }.also { runCurrent() }

    private suspend fun follow(name: String, source: SourceKey = SourceKey.PIXIV): String {
        repository.follow(CreatorProfile(source, name, name, uploadsQuery = "user:$name"), emptyList())
        return follows().last().membershipId
    }

    private suspend fun follows() = repository.observe().first()

    private class StoredSettings(private val settings: SettingsRepository = InMemorySettingsRepository()) : SettingsRepository by settings {
        val checkedPerWrite = mutableListOf<Int>()
        var failRecords = false

        override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
            yield()
            settings.updateSettings { current ->
                val next = transform(current)
                val checked = next.followedCreators.count { it.marks.checkedAtEpochMs != null } - current.followedCreators.count { it.marks.checkedAtEpochMs != null }
                if (checked != 0 && failRecords) throw IOException("disk full")
                if (checked != 0) checkedPerWrite += checked
                next
            }
        }
    }

    private class GatedSources : SourceAdapterRegistry {
        private val adapters = LinkedHashMap<SourceKey, SourceAdapter>()
        private val waiting = ArrayDeque<CompletableDeferred<List<Post>>>()
        private val inFlight = HashMap<SourceKey, Int>()
        val peakPerSource = HashMap<SourceKey, Int>()
        var peakOverall = 0
        var calls = 0

        fun add(source: SourceKey, supportsCreators: Boolean = true) {
            adapters[source] = Adapter(source, supportsCreators)
        }

        fun answer(vararg posts: Post) {
            waiting.removeFirst().complete(posts.toList())
        }

        override fun availableSources() = adapters.keys
        override fun adapterFor(sourceKey: SourceKey) = adapters[sourceKey]
        override fun unifiedOrchestrator() = error("unused")

        private inner class Adapter(source: SourceKey, private val supportsCreators: Boolean) :
            SourceAdapter by FakeSourceAdapter(source),
            CreatorPostsSourceAdapter {
            override fun supportsCreator(creator: CreatorProfile) = supportsCreators

            override suspend fun searchCreatorPosts(creator: CreatorProfile, pageToken: String?): Page<Post> {
                calls++
                val reply = CompletableDeferred<List<Post>>().also(waiting::addLast)
                val running = inFlight.getOrDefault(sourceKey, 0) + 1
                inFlight[sourceKey] = running
                peakPerSource[sourceKey] = maxOf(peakPerSource[sourceKey] ?: 0, running)
                peakOverall = maxOf(peakOverall, inFlight.values.sum())
                try {
                    return Page(reply.await(), null)
                } finally {
                    inFlight[sourceKey] = inFlight.getValue(sourceKey) - 1
                }
            }
        }
    }

    private companion object {
        const val AT = 100L
        const val CHECK_TIMEOUT_MS = 15_000L

        fun post(id: String, source: SourceKey = SourceKey.PIXIV) = Post(
            id = PostId(source, id),
            preview = ImageRef(null, null, null),
            full = null,
            pageUrl = null,
            width = null,
            height = null,
            canonicalTags = emptyList(),
            rawTags = emptyList(),
            authorName = null,
            createdAtEpochMs = null,
        )
    }
}
