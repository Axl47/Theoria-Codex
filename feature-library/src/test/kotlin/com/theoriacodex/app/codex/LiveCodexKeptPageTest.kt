package com.theoriacodex.app.codex

import com.theoriacodex.app.search.state.CachedFirstPage
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.FirstPageStore
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import java.io.IOException
import java.nio.file.Files
import kotlin.random.Random
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveCodexKeptPageTest {
    private val main = KeptShelfKey("main", "a\nb")

    @Test fun `the kept page shows at once and the complete answer replaces it while unscrolled (ADR 0337)`() = runTest {
        val kept = FakeKeptPage(main to listOf(post("k1", 50), post("k2", 40)))
        val feed = controller(kept) { id, _ -> delay(if (id == "a") 100 else 200); listOf(post("f-$id", if (id == "a") 100L else 90L)) }
        feed.reset(branches("a", "b"), main)
        runCurrent()
        assertEquals(listOf("k1", "k2"), feed.ids())
        assertEquals(CachedFirstPage.SHOWN, feed.state.value.kept)
        assertTrue(feed.state.value.loading)
        advanceTimeBy(150)
        assertEquals(listOf("k1", "k2"), feed.ids())
        advanceUntilIdle()
        assertEquals(listOf("f-a", "f-b"), feed.ids())
        assertEquals(CachedFirstPage.NONE, feed.state.value.kept)
        assertEquals(1, feed.state.value.refreshes)
        assertEquals(main to listOf("f-a", "f-b"), kept.writes.last().let { (key, posts) -> key to posts.map { it.id.sourcePostId } })
    }

    @Test fun `a scrolled kept page stays in place, takes fresh copies and fresh posts go after it (ADR 0337)`() = runTest {
        val kept = FakeKeptPage(main to listOf(post("k1", 50), post("k2", 40)))
        val feed = controller(kept) { id, _ ->
            delay(100)
            if (id == "a") listOf(post("k1", 50).copy(title = "fresh"), post("f-a", 100)) else listOf(post("f-b", 90))
        }
        feed.reset(branches("a", "b"), main)
        runCurrent()
        feed.keptScrolled()
        assertEquals(CachedFirstPage.SCROLLED, feed.state.value.kept)
        advanceUntilIdle()
        assertEquals(listOf("k1", "k2", "f-a", "f-b"), feed.ids())
        assertEquals("fresh", feed.state.value.posts.first().title)
        assertEquals(0, feed.state.value.refreshes)
        assertEquals(listOf("f-a", "f-b", "k1"), kept.writes.last().second.map { it.id.sourcePostId })
    }

    @Test fun `a load where no branch answers keeps the kept page with a refresh failure until Retry answers (ADR 0337)`() = runTest {
        val kept = FakeKeptPage(main to listOf(post("k1", 50)))
        var down = true
        val feed = controller(kept) { id, _ -> if (down) throw IOException("down"); listOf(post("f-$id", 100)) }
        feed.reset(branches("a", "b"), main)
        advanceUntilIdle()
        assertEquals(listOf("k1"), feed.ids())
        assertTrue(feed.state.value.refreshFailedOnly)
        assertEquals(setOf("a", "b"), feed.state.value.errors.keys)
        assertFalse(feed.state.value.loading)
        assertTrue(kept.writes.isEmpty())
        down = false
        feed.retry(branches("a", "b"))
        advanceUntilIdle()
        assertEquals(setOf("f-a", "f-b"), feed.ids().toSet())
        assertEquals(CachedFirstPage.NONE, feed.state.value.kept)
        assertEquals(2, kept.writes.single().second.size)
    }

    @Test fun `a page kept under another key reads as nothing (ADR 0337)`() = runTest {
        val kept = FakeKeptPage(KeptShelfKey("other", "a\nb") to listOf(post("k1", 50)))
        val feed = controller(kept) { id, _ -> delay(100); listOf(post("f-$id", 100)) }
        feed.reset(branches("a", "b"), main)
        runCurrent()
        assertEquals(emptyList<String>(), feed.ids())
        assertEquals(CachedFirstPage.NONE, feed.state.value.kept)
    }

    @Test fun `a reset under the same key keeps the kept page and one under another key drops it (ADR 0337)`() = runTest {
        val kept = FakeKeptPage(main to listOf(post("k1", 50), post("g1", 40, SourceKey.GELBOORU)))
        val feed = controller(kept) { id, _ -> delay(1_000); listOf(post("f-$id", 100)) }
        feed.reset(branches("a", "b"), main) { it.id.source == SourceKey.PIXIV }
        runCurrent()
        assertEquals(listOf("k1"), feed.ids())
        advanceTimeBy(500)
        feed.reset(branches("a", "b"), main)
        runCurrent()
        assertEquals(listOf("k1", "g1"), feed.ids())
        feed.reset(branches("a"), KeptShelfKey("second", "a\nb"))
        runCurrent()
        assertEquals(emptyList<String>(), feed.ids())
        assertEquals(1, kept.reads)
    }

    @Test fun `a kept page read after fresh posts showed is ignored (ADR 0337)`() = runTest {
        val kept = FakeKeptPage(main to listOf(post("k1", 50)), readDelay = 500)
        val feed = controller(kept) { id, _ -> delay(if (id == "a") 100 else 1_000); listOf(post("f-$id", 100)) }
        feed.reset(branches("a", "b"), main)
        advanceTimeBy(600)
        assertEquals(listOf("f-a"), feed.ids())
        advanceUntilIdle()
        assertEquals(setOf("f-a", "f-b"), feed.ids().toSet())
    }

    @Test fun `load more is not kept and a pull to refresh writes the new first page without kept leftovers (ADR 0337)`() = runTest {
        val kept = FakeKeptPage(main to listOf(post("k1", 50)))
        var round = 0
        val feed = controller(kept) { id, token -> delay(100); listOf(post("f-$id-${token ?: "0"}-$round", 100L - (token?.toLong() ?: 0))) }
        feed.reset(branches("a"), main)
        runCurrent()
        feed.keptScrolled()
        advanceUntilIdle()
        assertEquals(listOf("k1", "f-a-0-0"), feed.ids())
        feed.loadMore()
        advanceUntilIdle()
        assertEquals(1, kept.writes.size)
        round = 1
        feed.reload(branches("a"))
        advanceUntilIdle()
        assertFalse("k1" in feed.ids())
        assertEquals(listOf("f-a-0-1"), kept.writes.last().second.map { it.id.sourcePostId })
    }

    @Test fun `a slow branch holds the kept page for at most the wait and a scrolled page settles at the first answer (ADR 0337)`() = runTest {
        val slow = controller(FakeKeptPage(main to listOf(post("k1", 50)))) { id, _ -> delay(if (id == "a") 100 else 60_000); listOf(post("f-$id", 100)) }
        slow.reset(branches("a", "b"), main)
        advanceTimeBy(4_900)
        assertEquals(listOf("k1"), slow.ids())
        advanceTimeBy(200)
        assertEquals(listOf("f-a"), slow.ids())
        assertTrue(slow.state.value.loading)
        advanceUntilIdle()
        assertEquals(setOf("f-a", "f-b"), slow.ids().toSet())

        val scrolled = controller(FakeKeptPage(main to listOf(post("k1", 50)))) { id, _ -> delay(if (id == "a") 100 else 60_000); listOf(post("f-$id", 100)) }
        scrolled.reset(branches("a", "b"), main)
        runCurrent()
        scrolled.keptScrolled()
        advanceTimeBy(150)
        assertEquals(listOf("k1", "f-a"), scrolled.ids())
        advanceUntilIdle()
        assertEquals(listOf("k1", "f-a", "f-b"), scrolled.ids())
    }

    @Test fun `a reload during the wait keeps the kept page until the reload ends (ADR 0337)`() = runTest {
        val kept = FakeKeptPage(main to listOf(post("k1", 50)))
        var reloaded = false
        val feed = controller(kept) { id, _ ->
            delay(if (!reloaded) 60_000 else if (id == "a") 1_000 else 7_000)
            listOf(post("f-$id", 100))
        }
        feed.reset(branches("a", "b"), main)
        advanceTimeBy(1_000)
        reloaded = true
        feed.reload(branches("a", "b"))
        advanceTimeBy(6_000)
        assertEquals(listOf("k1"), feed.ids())
        advanceUntilIdle()
        assertEquals(setOf("f-a", "f-b"), feed.ids().toSet())
        assertEquals(CachedFirstPage.NONE, feed.state.value.kept)
    }

    @Test fun `a reload during the wait that fails keeps the kept page with a refresh failure until Retry answers (ADR 0337)`() = runTest {
        val kept = FakeKeptPage(main to listOf(post("k1", 50)))
        var phase = 0
        val feed = controller(kept) { id, _ ->
            when (phase) {
                0 -> delay(60_000)
                1 -> throw IOException("down")
            }
            listOf(post("f-$id", 100))
        }
        feed.reset(branches("a", "b"), main)
        advanceTimeBy(1_000)
        phase = 1
        feed.reload(branches("a", "b"))
        advanceUntilIdle()
        assertEquals(listOf("k1"), feed.ids())
        assertEquals(setOf("a", "b"), feed.state.value.errors.keys)
        assertTrue(feed.state.value.refreshFailedOnly)
        assertEquals(0, feed.state.value.refreshes)
        assertTrue(kept.writes.isEmpty())
        phase = 2
        feed.retry(branches("a", "b"))
        advanceUntilIdle()
        assertEquals(setOf("f-a", "f-b"), feed.ids().toSet())
        assertEquals(CachedFirstPage.NONE, feed.state.value.kept)
    }

    @Test fun `a failed reload settles the kept page on the posts that answered before it (ADR 0337)`() = runTest {
        val kept = FakeKeptPage(main to listOf(post("k1", 50)))
        var reloaded = false
        val feed = controller(kept) { id, _ ->
            if (reloaded) throw IOException("down")
            delay(if (id == "a") 100 else 60_000)
            listOf(post("f-$id", 100))
        }
        feed.reset(branches("a", "b"), main)
        advanceTimeBy(1_000)
        assertEquals(listOf("k1"), feed.ids())
        reloaded = true
        feed.reload(branches("a", "b"))
        advanceUntilIdle()
        assertEquals(listOf("f-a"), feed.ids())
        assertEquals(CachedFirstPage.NONE, feed.state.value.kept)
        assertEquals(setOf("a", "b"), feed.state.value.errors.keys)
        assertTrue(kept.writes.isEmpty())
    }

    @Test fun `scrolling after a branch answered settles the kept page at once (ADR 0337)`() = runTest {
        val feed = controller(FakeKeptPage(main to listOf(post("k1", 50)))) { id, _ -> delay(if (id == "a") 100 else 60_000); listOf(post("f-$id", 100)) }
        feed.reset(branches("a", "b"), main)
        advanceTimeBy(1_000)
        assertEquals(listOf("k1"), feed.ids())
        feed.keptScrolled()
        assertEquals(listOf("k1", "f-a"), feed.ids())
        assertTrue(feed.state.value.loading)
    }

    @Test fun `a pull to refresh that fails after more pages loaded writes nothing (ADR 0337)`() = runTest {
        val kept = FakeKeptPage()
        var down = false
        val feed = controller(kept) { id, token ->
            if (down) throw IOException("down")
            listOf(post("f-$id-${token ?: "0"}", 100L - (token?.toLong() ?: 0)))
        }
        feed.reset(branches("a"), main)
        advanceUntilIdle()
        feed.loadMore()
        advanceUntilIdle()
        down = true
        feed.reload(branches("a"))
        advanceUntilIdle()
        assertEquals(listOf("f-a-0", "f-a-1"), feed.ids())
        assertEquals(listOf(listOf("f-a-0")), kept.writes.map { (_, posts) -> posts.map { it.id.sourcePostId } })
    }

    @Test fun `a retry after more pages loaded does not overwrite the kept first page (ADR 0337)`() = runTest {
        val kept = FakeKeptPage()
        var failNext = false
        val feed = controller(kept) { id, token ->
            if (failNext) throw IOException("down")
            listOf(post("f-$id-${token ?: "0"}", 100L - (token?.toLong() ?: 0)))
        }
        feed.reset(branches("a"), main)
        advanceUntilIdle()
        failNext = true
        feed.loadMore()
        advanceUntilIdle()
        failNext = false
        feed.retry(branches("a"))
        advanceUntilIdle()
        assertEquals(listOf("f-a-0", "f-a-1"), feed.ids())
        assertEquals(listOf(listOf("f-a-0")), kept.writes.map { (_, posts) -> posts.map { it.id.sourcePostId } })
    }

    @Test fun `a kept page hidden by unavailable sources never returns once fresh posts show (ADR 0337)`() = runTest {
        val kept = FakeKeptPage(main to listOf(post("g1", 50, SourceKey.GELBOORU)))
        val feed = controller(kept) { id, _ -> delay(if (id == "a") 100 else 1_000); listOf(post("f-$id", 100)) }
        feed.reset(branches("a", "b"), main) { it.id.source == SourceKey.PIXIV }
        advanceTimeBy(150)
        assertEquals(listOf("f-a"), feed.ids())
        feed.reset(branches("a", "b"), main)
        runCurrent()
        assertEquals(CachedFirstPage.NONE, feed.state.value.kept)
        assertFalse("g1" in feed.ids())
    }

    @Test fun `an empty answer beside a failure keeps the kept page and writes nothing (ADR 0337)`() = runTest {
        val kept = FakeKeptPage(main to listOf(post("k1", 50)))
        val feed = controller(kept) { id, _ -> if (id == "b") throw IOException("down"); emptyList() }
        feed.reset(branches("a", "b"), main)
        advanceUntilIdle()
        assertEquals(listOf("k1"), feed.ids())
        assertTrue(feed.state.value.refreshFailedOnly)
        assertTrue(kept.writes.isEmpty())
    }

    @Test fun `random timings never mix a kept page with partial fresh posts and always settle on fresh posts (ADR 0337)`() {
        repeat(200) { seed -> randomRun(Random(seed), seed) }
    }

    @Test fun `the stored page refuses writes for a retired profile and reads nothing for another key (ADR 0337)`() = runTest {
        val file = Files.createTempDirectory("kept-shelf").resolve("shelf.json").toFile()
        var retired = false
        val page = StoredShelfPage(FirstPageStore(file, StandardTestDispatcher(testScheduler))) { !retired }
        page.save(main, listOf(post("k1", 50)))
        assertEquals(listOf("k1"), page.load(main).map { it.id.sourcePostId })
        assertEquals(emptyList<Post>(), page.load(KeptShelfKey("second", main.branches)))
        retired = true
        page.save(main, listOf(post("k2", 50)))
        assertEquals(listOf("k1"), page.load(main).map { it.id.sourcePostId })
    }

    private fun randomRun(random: Random, seed: Int) = runTest {
        val keptIds = listOf("k1", "k2", "k3")
        val kept = FakeKeptPage(main to keptIds.mapIndexed { i, id -> post(id, 50L - i) }, readDelay = random.nextLong(0, 300))
        val failing = random.nextInt(4)
        val feed = controller(kept) { id, _ ->
            delay(random.nextLong(1, 400))
            if (failing == 0 || id == "b" && failing == 1) throw IOException("down")
            listOf(post("f-$id", 100), post("k2", 45).takeIf { id == "a" }).filterNotNull()
        }
        val scrollAt = random.nextLong(0, 500).takeIf { random.nextBoolean() }
        val resetAt = random.nextLong(0, 500).takeIf { random.nextBoolean() }
        feed.reset(branches("a", "b"), main)
        var scrolledWhileKept = false
        var everKept = false
        var resetAfterSettle = false
        val trace = mutableListOf("read=${kept.readDelayMs} failing=$failing scrollAt=$scrollAt resetAt=$resetAt")
        for (time in 0L..600L step 10) {
            if (scrollAt != null && time >= scrollAt && !scrolledWhileKept && feed.state.value.kept == CachedFirstPage.SHOWN) {
                feed.keptScrolled()
                scrolledWhileKept = true
                trace += "$time scrolled"
            }
            if (resetAt != null && time == resetAt / 10 * 10) {
                resetAfterSettle = everKept && feed.state.value.kept == CachedFirstPage.NONE
                feed.reset(branches("a", "b"), main)
                trace += "$time reset"
            }
            advanceTimeBy(10)
            runCurrent()
            val state = feed.state.value
            val ids = feed.ids()
            trace += "$time ${state.kept} ${state.loading} $ids"
            if (state.kept != CachedFirstPage.NONE) {
                everKept = true
                assertTrue("seed $seed: kept page mixed with fresh $ids\n${trace.distinctBy { it.substringAfter(' ') }.joinToString("\n")}", ids.all { it in keptIds })
            } else if (everKept && !scrolledWhileKept) {
                assertTrue("seed $seed: unscrolled kept leftovers $ids", ids.none { it == "k1" || it == "k3" })
            }
        }
        advanceUntilIdle()
        val ids = feed.ids()
        val answered = failing >= 2 || failing == 1
        if (answered) {
            assertEquals("seed $seed", CachedFirstPage.NONE, feed.state.value.kept)
            assertTrue("seed $seed: no fresh posts in $ids", "f-a" in ids)
            if (everKept && scrolledWhileKept && !resetAfterSettle) assertEquals("seed $seed", keptIds, ids.take(3))
            assertTrue("seed $seed: a kept leftover was written", kept.writes.all { (_, posts) -> posts.none { it.id.sourcePostId in setOf("k1", "k3") } })
        } else {
            assertTrue("seed $seed: a failed load wrote", kept.writes.isEmpty())
            if (everKept) assertEquals("seed $seed", keptIds, ids)
        }
    }

    private fun LiveCodexFeedController<Branch>.ids() = state.value.posts.map { it.id.sourcePostId }

    private fun post(id: String, createdAt: Long, source: SourceKey = SourceKey.PIXIV) = testPost(source, id, createdAtEpochMs = createdAt)

    private fun branches(vararg ids: String) = ids.map(::Branch)

    private data class Branch(
        override val id: String,
        override val posts: List<Post> = emptyList(),
        val pages: Int = 0,
        override val error: String? = null,
    ) : LiveCodexBranch {
        override val canLoadMore get() = error == null && pages < 2
    }

    private fun TestScope.controller(kept: KeptShelfPage, fetch: suspend (String, String?) -> List<Post>) =
        LiveCodexFeedController<Branch>(
            this,
            fetch = { branch, _ ->
                try {
                    val page = fetch(branch.id, branch.pages.takeIf { it > 0 }?.toString())
                    branch.copy(posts = (branch.posts + page).distinctBy(Post::id), pages = branch.pages + 1, error = null)
                } catch (error: IOException) {
                    branch.copy(error = error.message)
                }
            },
            cacheCover = {},
            keptPage = kept,
        )
}
