package com.theoriacodex.app.codex

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.checks.UnitAlert
import com.theoriacodex.data.repository.InMemorySavedSearchRepository
import com.theoriacodex.data.repository.InMemoryUiRestoreRepository
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.SavedSearchNewPosts
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SavedSearchNewPostsTest {
    private val hour = 60 * 60 * 1000L
    private val store = InMemoryUiRestoreRepository()
    private var pages = mapOf<String, List<String>?>()
    private val checked = mutableListOf<String>()
    private val checkedSorts = mutableListOf<SortMode>()
    private var hang = false
    private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
    private var stored = listOf<SavedSearchEntry>()
    private var arrivedAt = 0L
    private val checker = SavedSearchNewPostsChecker(store, { stored }, clock = { arrivedAt }) { entry ->
        checked += entry.id
        checkedSorts += entry.search.query.sort
        if (hang) awaitCancellation()
        gates[entry.id]?.await()
        pages[entry.id]?.map { testPost(SourceKey.PIXIV, it) }
    }

    private suspend fun check(entries: List<SavedSearchEntry>, now: Long) {
        stored = entries
        checker.checkIfStale(now)
    }

    private suspend fun counts() = store.observeSavedSearchNewPosts().first().marks.mapValues { it.value.newPostCount }

    @Test fun `first check sets the baseline, later ones count, and seeing them clears them`() = runTest {
        val searches = listOf(entry("a", 1))
        pages = mapOf("a" to listOf("1"))
        check(searches, 0L)
        assertEquals(mapOf("a" to 0), counts())
        pages = mapOf("a" to listOf("2", "1"))
        check(searches, 3 * hour)
        assertEquals(mapOf("a" to 1), counts())
        store.markSavedSearchPostsSeen(setOf("PIXIV:2"))
        assertEquals(mapOf("a" to 0), counts())
    }

    @Test fun `a feed clears only the posts it showed and leaves already-seen posts alone`() = runTest {
        val searches = listOf(entry("a", 1))
        pages = mapOf("a" to listOf("1"))
        check(searches, 0L)
        pages = mapOf("a" to listOf("2", "1"))
        check(searches, 3 * hour)
        store.markSavedSearchPostsSeen(setOf("PIXIV:9"))
        assertEquals(mapOf("a" to 1), counts())
        store.markSavedSearchPostsSeen(setOf("PIXIV:2"))
        assertEquals(mapOf("a" to 0), counts())
        val settled = store.observeSavedSearchNewPosts().first()
        store.markSavedSearchPostsSeen(setOf("PIXIV:2"))
        assertEquals(settled, store.observeSavedSearchNewPosts().first())
    }

    @Test fun `a listed post the user is shown while nothing is new becomes seen (ADR 0019)`() = runTest {
        pages = mapOf("a" to listOf("1", "2"))
        check(listOf(entry("a", 1)), 0L)
        store.markSavedSearchPostsSeen(setOf("PIXIV:1"))
        val marks = store.observeSavedSearchNewPosts().first().marks.getValue("a")
        assertEquals(listOf("PIXIV:1"), marks.userSeenPostIds)
        assertEquals(listOf("PIXIV:2"), marks.unseenPostIds)
    }

    @Test fun `checks wait out the interval after a failure and take the eight newest`() = runTest {
        val searches = (1..10).map { entry("s$it", it.toLong()) }
        pages = searches.associate { it.id to null }
        check(searches, 0L)
        check(searches, 2 * hour)
        assertEquals((10 downTo 3).map { "s$it" }.toSet(), checked.toSet())
        assertEquals(8, checked.size)
        assertEquals(emptyMap<String, Int>(), counts())
    }

    @Test fun `searches are checked newest first whatever sort they were saved with`() = runTest {
        pages = mapOf("a" to listOf("1"))
        check(listOf(entry("a", 1, SortMode.RANDOM)), 0L)
        assertEquals(listOf(SortMode.NEWEST), checkedSorts)
    }

    @Test fun `a search cancelled by leaving the app is not sent again within the interval`() = runTest {
        val searches = listOf(entry("a", 1))
        hang = true
        val cancelled = launch { check(searches, 0L) }
        runCurrent()
        cancelled.cancelAndJoin()
        hang = false
        pages = mapOf("a" to listOf("1"))
        check(searches, hour)
        assertEquals(listOf("a"), checked)
        check(searches, 3 * hour)
        assertEquals(listOf("a", "a"), checked)
        assertEquals(mapOf("a" to 0), counts())
    }

    @Test fun `overlapping checks send each search once`() = runTest {
        val searches = listOf(entry("a", 1), entry("b", 2))
        hang = true
        val first = launch { check(searches, 0L) }
        val second = launch { check(searches, 0L) }
        runCurrent()
        assertEquals(setOf("a", "b"), checked.toSet())
        assertEquals(2, checked.size)
        first.cancelAndJoin()
        second.cancelAndJoin()
    }

    @Test fun `a check still running never forgets the query of a search saved after it started (ADR 0306)`() = runTest {
        val answers = listOf("a", "b").associateWith { CompletableDeferred<Unit>() }
        gates.putAll(answers)
        pages = mapOf("a" to listOf("1"), "b" to listOf("2"))
        val older = launch { check(listOf(entry("a", 1)), 0L) }
        runCurrent()
        val newer = launch { check(listOf(entry("a", 1), entry("b", 2)), 1L) }
        runCurrent()
        answers.getValue("a").complete(Unit)
        older.join()
        answers.getValue("b").complete(Unit)
        newer.join()

        assertEquals(mapOf("a" to 0, "b" to 0), counts())
        assertEquals(setOf("a", "b"), store.observeSavedSearchNewPosts().first().queries.keys)
    }

    @Test fun `editing a saved search starts its new posts over and drops a check of the old query still running (ADR 0218)`() = runTest {
        val saved = savedSearchWithTwoNew()
        val oldQueryAnswer = CompletableDeferred<Unit>().also { gates["a"] = it }
        pages = mapOf("a" to listOf("old2", "old1"))
        val running = launch { check(listOf(saved), 6 * hour) }
        runCurrent()
        val edited = saved.searching("other")
        stored = listOf(edited)
        store.followSavedSearchQueries(stored)
        oldQueryAnswer.complete(Unit)
        running.join()
        assertEquals(emptyMap<String, Int>(), counts())
        gates.clear()
        pages = mapOf("a" to listOf("9", "3"))
        check(listOf(edited), 6 * hour + 1)
        assertEquals(mapOf("a" to 0), counts())
    }

    @Test fun `a search edited while it waits its turn drops what the old query found and stays due (ADR 0218)`() = runTest {
        val original = entry("a", 1)
        val busy = listOf(entry("b", 2), entry("c", 3))
        val answers = busy.associate { it.id to CompletableDeferred<Unit>() }
        gates.putAll(answers)
        pages = mapOf("a" to listOf("old2", "old1"), "b" to listOf("1"), "c" to listOf("1"))
        val running = launch { check(busy + original, 0L) }
        runCurrent()
        val edited = original.searching("edited")
        stored = busy + edited
        store.followSavedSearchQueries(stored)
        answers.values.forEach { it.complete(Unit) }
        running.join()
        assertEquals(mapOf("b" to 0, "c" to 0), counts())
        pages = mapOf("a" to listOf("9", "3"))
        checker.checkIfStale(1L)
        assertEquals(mapOf("a" to 0, "b" to 0, "c" to 0), counts())
    }

    @Test fun `a result that lands after a refresh began is stamped when it arrived, so the feed reloads for it (ADR 0152)`() = runTest {
        val searches = listOf(entry("a", 1))
        pages = mapOf("a" to listOf("1"))
        check(searches, 0L)
        val started = 3 * hour + 100
        val answer = CompletableDeferred<Unit>().also { gates["a"] = it }
        pages = mapOf("a" to listOf("2", "1"))
        val running = launch { check(searches, started) }
        runCurrent()
        val feed = LiveCodexFeedState(loadedAtEpochMs = started + 10)
        arrivedAt = started + 20
        answer.complete(Unit)
        running.join()

        val state = store.observeSavedSearchNewPosts().first()
        assertEquals(started + 20, state.marks.getValue("a").checkedAtEpochMs)
        assertEquals(started, state.attempts["a"])
        assertTrue(feed.predates(state.marks.values))
    }

    @Test fun `marks taken for another query are dropped with their attempt, and others are kept (ADR 0306)`() = runTest {
        val saved = savedSearchWithTwoNew()
        val other = entry("b", 2)
        pages = mapOf("a" to listOf("3"), "b" to listOf("1"))
        check(listOf(saved, other), 6 * hour)
        val before = store.observeSavedSearchNewPosts().first()

        val ignored = UnitAlert(pending = 3, since = 1L, listed = true, witness = "seen")
        store.updateUnitAlerts { mapOf("search:a" to ignored, "search:b" to ignored) }

        store.followSavedSearchQueries(listOf(saved.copy(name = "Renamed"), other))
        assertEquals(before, store.observeSavedSearchNewPosts().first())
        store.followSavedSearchQueries(listOf(saved.searching("other"), other))

        val after = store.observeSavedSearchNewPosts().first()
        assertEquals(setOf("b"), after.marks.keys)
        assertEquals(setOf("b"), after.attempts.keys)
        assertEquals(mapOf("search:a" to ignored.reset(), "search:b" to ignored), store.observeUnitAlerts().first())
    }

    @Test fun `marks stored before queries were recorded are kept and tied to the search as it stands (ADR 0306)`() = runTest {
        val saved = savedSearchWithTwoNew()
        store.updateSavedSearchNewPosts { it.copy(queries = emptyMap()) }

        store.followSavedSearchQueries(listOf(saved))
        assertEquals(mapOf("a" to 2), counts())
        store.followSavedSearchQueries(listOf(saved.searching("other")))

        assertEquals(emptyMap<String, Int>(), counts())
    }

    @Test fun `restoring a backup over an edited saved search drops the edited query's marks (ADR 0306)`() = runTest {
        val backedUp = entry("a", 1)
        val searches = InMemorySavedSearchRepository(listOf(backedUp.searching("edited")))
        suspend fun current() = searches.observeSavedSearches().first()
        pages = mapOf("a" to listOf("1"))
        check(current(), 0L)
        pages = mapOf("a" to listOf("2", "1"))
        check(current(), 3 * hour)
        assertEquals(mapOf("a" to 1), counts())

        searches.merge(listOf(backedUp))
        store.followSavedSearchQueries(current())

        assertEquals(emptyMap<String, Int>(), counts())
    }

    @Test fun `a deleted search's marks never come back under another query (ADR 0306)`() = runTest {
        val saved = savedSearchWithTwoNew()
        pages = mapOf("b" to null)
        check(listOf(entry("b", 2)), 6 * hour)

        store.followSavedSearchQueries(listOf(saved.searching("other")))

        assertEquals(emptyMap<String, Int>(), counts())
    }

    @Test fun `no mix of edits, restores, checks and restarts leaves marks from another query (ADR 0306)`() = runTest {
        val random = Random(587)
        repeat(200) {
            store.updateSavedSearchNewPosts { SavedSearchNewPosts() }
            var entries = listOf(entry("a", 1), entry("b", 2))
            var now = 0L
            val running = mutableListOf<Job>()
            val answers = mutableListOf<CompletableDeferred<Unit>>()
            val checker = SavedSearchNewPostsChecker(store, { entries }, clock = { now }) { entry ->
                CompletableDeferred<Unit>().also { answers += it }.await()
                listOf(testPost(SourceKey.PIXIV, "${entry.term()}:${random.nextInt(4)}"))
            }
            repeat(30) {
                now += 3 * hour
                when (random.nextInt(7)) {
                    0 -> entries = entries.map { entry -> if (random.nextBoolean()) entry.searching("q${random.nextInt(3)}") else entry }
                    1 -> running += launch { checker.checkIfStale(now) }
                    2 -> answers.removeFirstOrNull()?.complete(Unit)
                    3 -> store.followSavedSearchQueries(entries)
                    4 -> entries = entries.filterNot { it.id == "a" }
                    5 -> if (entries.none { it.id == "a" }) entries = entries + entry("a", 1).searching("q${random.nextInt(3)}")
                    else -> { running.forEach { it.cancel() }; answers.clear(); store.followSavedSearchQueries(entries) }
                }
                runCurrent()
            }
            while (answers.isNotEmpty()) { answers.removeFirst().complete(Unit); runCurrent() }
            running.forEach { it.cancelAndJoin() }
            store.followSavedSearchQueries(entries)

            val marks = store.observeSavedSearchNewPosts().first().marks
            entries.forEach { entry ->
                val ids = marks[entry.id]?.let { it.latestPostIds + it.knownPostIds }.orEmpty()
                assertTrue("${entry.term()} kept $ids", ids.all { id -> id.startsWith("PIXIV:${entry.term()}:") || id.startsWith("pixiv:${entry.term()}:") })
            }
        }
    }

    private fun SavedSearchEntry.term() = search.query.includeTags.single()

    private fun SavedSearchEntry.searching(tag: String) =
        copy(search = search.copy(query = Query(search.query.mode, listOf(tag), emptyList(), search.query.sort, null)))

    private suspend fun savedSearchWithTwoNew(): SavedSearchEntry {
        val saved = entry("a", 1)
        pages = mapOf("a" to listOf("1"))
        check(listOf(saved), 0L)
        pages = mapOf("a" to listOf("3", "2", "1"))
        check(listOf(saved), 3 * hour)
        assertEquals(mapOf("a" to 2), counts())
        return saved
    }

    private fun entry(id: String, savedAt: Long, sort: SortMode = SortMode.NEWEST) = SavedSearchEntry(id, id, RecentSearchEntry(
        Query(QueryMode.Unified, listOf("tag"), emptyList(), sort, null), id, 1,
    ), savedAt)
}
