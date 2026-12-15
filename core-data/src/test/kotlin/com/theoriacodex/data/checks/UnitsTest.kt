package com.theoriacodex.data.checks

import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnitsTest {
    private val day = 24 * 60 * 60 * 1000L
    private fun profile(source: SourceKey, id: String) = CreatorProfile(source, "Artist $id", id, uploadsQuery = "user:$id")
    private fun follow(profile: CreatorProfile, membership: String, marks: NewPostMarks = NewPostMarks()) =
        FollowedCreator(profile, membership).let {
            it.copy(seenPostIds = marks.seenPostIds, latestPostIds = marks.latestPostIds, checkedAtEpochMs = marks.checkedAtEpochMs,
                addedAtEpochMs = marks.addedAtEpochMs, unannouncedPostIds = marks.unannouncedPostIds, comeback = marks.comeback)
        }

    @Test fun `an alias group is one unit named after its first followed member with distinct unread`() {
        val a = profile(SourceKey.PIXIV, "1")
        val b = profile(SourceKey.DANBOORU, "2")
        val marksA = NewPostMarks().checked(listOf("p"), 0L).checked(listOf("n", "p"), 1L)
        val marksB = NewPostMarks().checked(listOf("q"), 0L).checked(listOf("m", "q"), 1L)
        val follows = listOf(follow(b, "mb", marksB), follow(a, "ma", marksA))
        val units = creatorUnits(follows, groups = listOf(listOf(a, b)))
        assertEquals(1, units.size)
        val unit = units.single()
        assertEquals(CheckUnitId("creator:ma"), unit.id)
        assertEquals(listOf("ma", "mb"), unit.members.map { it.key })
        assertEquals(2, unit.unread)
        assertTrue(unit.unannounced)
    }

    @Test fun `the unit id changes only when the head follow changes`() {
        val a = profile(SourceKey.PIXIV, "1")
        val b = profile(SourceKey.DANBOORU, "2")
        val follows = listOf(follow(a, "ma"), follow(b, "mb"))
        assertEquals(listOf("creator:ma", "creator:mb"), creatorUnits(follows).map { it.id.value })
        assertEquals(listOf("creator:ma"), creatorUnits(follows, listOf(listOf(a, b))).map { it.id.value })
        assertEquals(listOf("creator:mb"), creatorUnits(follows, listOf(listOf(b, a))).map { it.id.value })
        assertEquals(listOf("creator:mb"), creatorUnits(follows.drop(1), listOf(listOf(a, b))).map { it.id.value })
    }

    @Test fun `a linked unit is titled after the alias primary even when only a later member is followed (ADR 0251)`() {
        val primary = profile(SourceKey.PIXIV, "1")
        val alternate = profile(SourceKey.DANBOORU, "2")
        val unit = creatorUnits(listOf(follow(alternate, "mb")), listOf(listOf(primary, alternate))).single()
        assertEquals("Artist 1", unit.title)
        assertEquals(CheckUnitId("creator:mb"), unit.id)
    }

    @Test fun `syncing a changed member set restarts the alert so unlinking cannot revive an old count (ADR 0251)`() = runBlocking {
        val a = profile(SourceKey.PIXIV, "1")
        val b = profile(SourceKey.DANBOORU, "2")
        val follows = listOf(follow(a, "ma"), follow(b, "mb"))
        val alone = creatorUnits(follows).first()
        val linked = creatorUnits(follows, listOf(listOf(a, b))).single()
        var stored = mapOf(alone.id.value to UnitAlert(baselineAt = 0L, witness = alone.witness, pending = 3, since = 0L))
        val store = object : UnitAlertStore {
            override fun observeUnitAlerts() = flowOf(stored)
            override suspend fun updateUnitAlerts(transform: (Map<String, UnitAlert>) -> Map<String, UnitAlert>) { stored = transform(stored) }
        }
        val alerts = UnitAlerts(store)
        alerts.sync(listOf(linked), 1L)
        assertEquals(0, stored.getValue(linked.id.value).pending)
        alerts.sync(listOf(alone), 2L)
        assertEquals(0, stored.getValue(alone.id.value).pending)
    }

    @Test fun `syncing placeholder series and search units keeps their ignored state (ADR 0251)`() = runBlocking {
        val series = seriesUnits(listOf(SeriesCheckInput(SeriesId(SourceKey.PIXIV, "s"), "", 0, emptyList())), emptyMap()).single()
        val search = unit("search:x", unread = 0, activity = 0L)
        val ignored = UnitAlert(baselineAt = 0L, witness = "old", pending = 3, since = 0L, listed = true)
        var stored = mapOf(series.id.value to ignored, search.id.value to ignored)
        val store = object : UnitAlertStore {
            override fun observeUnitAlerts() = flowOf(stored)
            override suspend fun updateUnitAlerts(transform: (Map<String, UnitAlert>) -> Map<String, UnitAlert>) { stored = transform(stored) }
        }
        UnitAlerts(store).sync(listOf(series, search), 5L)
        assertEquals(ignored, stored.getValue(series.id.value))
        assertEquals(ignored, stored.getValue(search.id.value))
    }

    @Test fun `a sync reads its units only after an announcement pass in flight has finished (ADR 0251)`() = runBlocking {
        val a = profile(SourceKey.PIXIV, "1")
        val marks = NewPostMarks().checked(listOf("p"), 0L).checked(listOf("n", "p"), 1L)
        val units = creatorUnits(listOf(follow(a, "ma", marks)))
        var stored = emptyMap<String, UnitAlert>()
        val store = object : UnitAlertStore {
            override fun observeUnitAlerts() = flowOf(stored)
            override suspend fun updateUnitAlerts(transform: (Map<String, UnitAlert>) -> Map<String, UnitAlert>) { stored = transform(stored) }
        }
        val alerts = UnitAlerts(store)
        val consuming = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var syncRead: Boolean? = null
        var pendingSeenBySync: Int? = null
        val announce = launch(Dispatchers.Default) {
            alerts.announce(1L, live = { units }, post = { posted -> posted.mapTo(HashSet()) { it.id } }, consume = { consuming.complete(Unit); release.await() })
        }
        consuming.await()
        val sync = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            alerts.sync(2L) { syncRead = true; pendingSeenBySync = stored["creator:ma"]?.pending; units }
        }
        delay(100)
        assertEquals(null, syncRead)
        release.complete(Unit)
        announce.join()
        sync.join()
        assertEquals(1, pendingSeenBySync)
    }

    @Test fun `a comeback from either member makes the unit a comeback`() {
        val a = profile(SourceKey.PIXIV, "1")
        val b = profile(SourceKey.DANBOORU, "2")
        val back = NewPostMarks().checked(listOf("p"), 0L).checked(listOf("n", "p"), 1L).let { it.announced(it.unannouncedPostIds.toSet()) }
            .checked(listOf("m", "n", "p"), 100 * day)
        val unit = creatorUnits(listOf(follow(a, "ma"), follow(b, "mb", back)), listOf(listOf(a, b))).single()
        assertTrue(unit.comeback)
        assertEquals(100 * day, unit.unannouncedThrough)
    }

    @Test fun `series new means unread arrivals after the baseline and a backlog is never new (ADR 0250)`() {
        val id = SeriesId(SourceKey.PIXIV, "s")
        val unitId = seriesUnitId(id)
        val backlog = List(300) { SeriesArrival(10L, read = false) }
        val alerts = mapOf(unitId to UnitAlert(baselineAt = 100L, witness = "0"))
        val before = seriesUnits(listOf(SeriesCheckInput(id, "S", 0, backlog)), alerts).single()
        assertEquals(0, before.unread)
        assertFalse(before.unannounced)
        val after = seriesUnits(listOf(SeriesCheckInput(id, "S", 0, backlog + SeriesArrival(200L, false))), alerts).single()
        assertEquals(1, after.unread)
        assertTrue(after.unannounced)
        assertFalse(after.comeback)
    }

    @Test fun `a relisted backlog stamped at the follow leaves nothing unread, so the alert resets (ADR 0250)`() = runBlocking {
        val id = SeriesId(SourceKey.PIXIV, "s")
        val followedAt = 100L
        val arrivals = List(3) { SeriesArrival(followedAt, read = false) } + List(3) { SeriesArrival(500L, read = true) }
        var stored = mapOf(seriesUnitId(id).value to UnitAlert(baselineAt = followedAt, witness = "0", pending = 2, since = 500L))
        val store = object : UnitAlertStore {
            override fun observeUnitAlerts() = flowOf(stored)
            override suspend fun updateUnitAlerts(transform: (Map<String, UnitAlert>) -> Map<String, UnitAlert>) { stored = transform(stored) }
        }
        var posted = false

        UnitAlerts(store).announce(
            900L,
            live = { seriesUnits(listOf(SeriesCheckInput(id, "S", 0, arrivals)), it) },
            post = { posted = true; emptySet() },
            consume = {},
        )

        assertFalse(posted)
        assertEquals(0, stored.getValue(seriesUnitId(id).value).pending)
    }

    @Test fun `a series arrival after sixty quiet days is a comeback and the batch itself is not its own previous arrival (ADR 0250)`() {
        val id = SeriesId(SourceKey.PIXIV, "s")
        val alerts = mapOf(seriesUnitId(id) to UnitAlert(baselineAt = 50L, announcedAt = 100L))
        val arrivals = listOf(SeriesArrival(100L, true), SeriesArrival(100L + 70 * day, false), SeriesArrival(100L + 70 * day, false))
        val unit = seriesUnits(listOf(SeriesCheckInput(id, "S", 1, arrivals)), alerts).single()
        assertTrue(unit.comeback)
        assertEquals(2, unit.unread)
        val weekly = listOf(SeriesArrival(100L, true), SeriesArrival(100L + 7 * day, false))
        assertFalse(seriesUnits(listOf(SeriesCheckInput(id, "S", 1, weekly)), alerts).single().comeback)
    }

    @Test fun `a series arrival after sixty quiet days is a comeback even when an earlier pending arrival is recent (ADR 0250)`() {
        val id = SeriesId(SourceKey.PIXIV, "s")
        val alerts = mapOf(seriesUnitId(id) to UnitAlert(baselineAt = 50L, announcedAt = 100L))
        val arrivals = listOf(SeriesArrival(100L, true), SeriesArrival(100L + 3 * day, false), SeriesArrival(100L + 80 * day, false))
        assertTrue(seriesUnits(listOf(SeriesCheckInput(id, "S", 1, arrivals)), alerts).single().comeback)
    }

    @Test fun `marking one member's posts seen moves a linked creator's witness and its one unit stays one (ADR 0251)`() {
        val first = profile(SourceKey.PIXIV, "1")
        val second = profile(SourceKey.IWARA, "2")
        val marks = NewPostMarks(latestPostIds = listOf("a", "b"), checkedAtEpochMs = 1L)
        fun units(secondMarks: NewPostMarks) =
            creatorUnits(listOf(follow(first, "m1", marks), follow(second, "m2", secondMarks)), listOf(listOf(first, second)))
        val before = units(marks).single()
        val after = units(marks.seen { it == "a" }).single()
        assertNotEquals(before.witness, after.witness)
        assertEquals(before.id, after.id)
    }

    @Test fun `marking posts seen, as Swipe new does, moves a creator's witness, which a search shares, and clears the ignored count (ADR 0250)`() {
        val creator = profile(SourceKey.PIXIV, "1")
        val marks = NewPostMarks(latestPostIds = listOf("a", "b", "c"), checkedAtEpochMs = 1L)
        val ignored = UnitAlert(baselineAt = 0L, witness = null, pending = 3, since = 0L)
        fun unit(m: NewPostMarks) = creatorUnits(listOf(follow(creator, "m1", m))).single()
        val creatorBefore = unit(marks)
        val creatorAfter = unit(marks.seen { it == "a" })
        assertNotEquals(creatorBefore.witness, creatorAfter.witness)
        assertEquals(0, UnitAlertRules.effective(ignored.copy(witness = creatorBefore.witness), creatorAfter.witness).pending)
    }

    @Test fun `a series without an alert has nothing new until it is baselined`() {
        val id = SeriesId(SourceKey.PIXIV, "s")
        val unit = seriesUnits(listOf(SeriesCheckInput(id, "S", 0, listOf(SeriesArrival(5L, false)))), emptyMap()).single()
        assertEquals(0, unit.unread)
        assertNotEquals(null, unit.members.single().source)
    }

    @Test fun `inbox rows list only units with unread, newest activity first, and mark the skipped ones`() {
        val a = unit("a", unread = 2, activity = 5L)
        val b = unit("b", unread = 0, activity = 9L)
        val c = unit("c", unread = 1, activity = 7L)
        val ignored = UnitAlert(pending = 3, since = 0L)
        val rows = inboxRows(listOf(a, b, c), mapOf(a.id to ignored), now = 31 * day)
        assertEquals(listOf("c", "a"), rows.map { it.unit.id.value })
        assertEquals(listOf(false, true), rows.map { it.skipped })
    }

    private fun unit(id: String, unread: Int, activity: Long) = CheckedUnit(
        CheckUnitId(id), CheckUnitKind.SEARCH, id, unread, false, false, null, null, activity, emptyList(),
    )
}
