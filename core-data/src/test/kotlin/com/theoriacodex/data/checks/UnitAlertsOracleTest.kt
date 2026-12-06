package com.theoriacodex.data.checks

import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.InMemoryUiRestoreRepository
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import kotlin.random.Random
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnitAlertsOracleTest {
    private val hour = 60 * 60 * 1000L
    private val day = 24 * hour
    private val profile = CreatorProfile(SourceKey.PIXIV, "Artist", "1", uploadsQuery = "user:1")
    private val alternate = CreatorProfile(SourceKey.IWARA, "Alt", "2", uploadsQuery = "user:2")

    private class Oracle {
        val arrived = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        val unannounced = mutableSetOf<String>()
        var comeback = false
        var lastArrival: Long? = null
        val credits = mutableListOf<Long>()
        val unread get() = arrived.count { it !in seen }
    }

    @Test fun `every history follows the owner's wording whatever path stored the data`() = runTest {
        repeat(1_500) { seed ->
            val random = Random(seed)
            val store = InMemoryUiRestoreRepository()
            val alerts = UnitAlerts(store)
            val oracle = Oracle()
            var follow = FollowedCreator(profile, "m").let { it.copy(seenPostIds = listOf("seed"), latestPostIds = listOf("seed")) }
            var now = 1_000L
            var counter = 0
            var extraFollowed = false
            var linked = false
            suspend fun units() = creatorUnits(
                listOfNotNull(follow, FollowedCreator(alternate, "n").takeIf { extraFollowed }),
                if (linked) listOf(listOf(profile, alternate)) else emptyList(),
            )
            alerts.sync(units(), now)
            repeat(40) { step ->
                now += when (random.nextInt(4)) {
                    0 -> random.nextLong(1, 48) * hour
                    1 -> random.nextLong(1, 40) * day
                    2 -> random.nextLong(61, 200) * day
                    else -> hour
                }
                val label = "seed $seed step $step"
                when (random.nextInt(6)) {
                    0, 1 -> {
                        val fresh = List(random.nextInt(1, 4)) { "p${counter++}" }
                        val before = store.observeUnitAlerts().first()
                        follow = follow.withMarks(follow.marks.checked(fresh.reversed() + follow.latestPostIds, now))
                        assertEquals(label, before, store.observeUnitAlerts().first())
                        if (oracle.unannounced.none { it !in oracle.seen }) oracle.comeback = false
                        oracle.lastArrival?.let { if (now - it >= 60 * day) oracle.comeback = true }
                        oracle.lastArrival = now
                        oracle.arrived += fresh.reversed()
                        oracle.unannounced += fresh
                    }
                    2 -> {
                        val unread = oracle.arrived.filter { it !in oracle.seen }
                        val read = unread.filter { random.nextBoolean() }.toSet()
                        val before = store.observeUnitAlerts().first()
                        follow = follow.withMarks(follow.marks.seen { it in read })
                        assertEquals(label, before, store.observeUnitAlerts().first())
                        if (read.isNotEmpty()) { oracle.seen += read; oracle.credits.clear() }
                    }
                    5 -> {
                        val grouped = extraFollowed && linked
                        if (random.nextBoolean()) extraFollowed = !extraFollowed else linked = !linked
                        alerts.sync(units(), now)
                        if (grouped != (extraFollowed && linked)) oracle.credits.clear()
                    }
                    3 -> if (random.nextInt(4) == 0) { alerts.engage(CheckUnitId("creator:m")); oracle.credits.clear() }
                    else -> {
                        val mode = random.nextInt(3)
                        val posted = mutableListOf<CheckedUnit>()
                        var consumedThrough: Long? = null
                        alerts.announce(
                            now,
                            live = { units() },
                            post = { units -> posted += units; if (mode == 0) emptySet() else units.mapTo(HashSet()) { it.id } },
                            consume = { units ->
                                consumedThrough = units.single().unannouncedThrough
                                follow = follow.withMarks(follow.marks.announced(follow.unannouncedPostIds.toSet()))
                            },
                        )
                        val hasEvidence = oracle.unannounced.any { it !in oracle.seen }
                        val ignored = oracle.credits.size >= 3 && now - oracle.credits.first() >= 30 * day
                        val expectPost = hasEvidence && oracle.unread > 0 && (oracle.comeback || !ignored)
                        assertEquals("$label post", expectPost, posted.isNotEmpty())
                        if (hasEvidence && oracle.unread > 0 && oracle.comeback) assertTrue("$label comeback", posted.isNotEmpty())
                        if (posted.isNotEmpty()) assertEquals("$label comeback flag", oracle.comeback, posted.single().comeback)
                        when {
                            oracle.unread == 0 -> { oracle.credits.clear(); oracle.unannounced.clear(); oracle.comeback = false }
                            !hasEvidence -> Unit
                            !expectPost -> { oracle.unannounced.clear() }
                            mode == 0 -> Unit
                            else -> {
                                if (oracle.comeback) oracle.credits.clear()
                                oracle.credits += now
                                oracle.unannounced.clear()
                                oracle.comeback = false
                            }
                        }
                        val alert = store.observeUnitAlerts().first().getValue("creator:m")
                        assertEquals("$label pending", oracle.credits.size, alert.pending)
                        assertEquals("$label evidence", oracle.unannounced.any { it !in oracle.seen }, follow.unannounced)
                    }
                }
            }
        }
    }

    @Test fun `alerts follow the unit set whatever the groups, and a vanished id never comes back`() = runTest {
        val profiles = List(4) { CreatorProfile(SourceKey.PIXIV, "Artist $it", "$it", uploadsQuery = "user:$it") }
        repeat(500) { seed ->
            val random = Random(seed)
            val store = InMemoryUiRestoreRepository()
            val alerts = UnitAlerts(store)
            val present = mutableMapOf<String, FollowedCreator>()
            var now = 0L
            repeat(30) {
                now += day
                val index = random.nextInt(4)
                if (present.remove("m$index") == null) present["m$index"] = FollowedCreator(profiles[index], "m$index")
                val groups = if (random.nextBoolean()) listOf(profiles.shuffled(random).take(random.nextInt(2, 5))) else emptyList()
                val units = creatorUnits(present.values.toList(), groups)
                val before = store.observeUnitAlerts().first()
                alerts.sync(units, now)
                val after = store.observeUnitAlerts().first()
                assertEquals(units.map { it.id.value }.toSet(), after.keys)
                after.forEach { (key, alert) -> if (key !in before) assertEquals(UnitAlert(baselineAt = now, witness = units.first { it.id.value == key }.witness), alert) }
            }
        }
    }
}
