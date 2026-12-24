package com.theoriacodex.data.checks

import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.InMemoryUiRestoreRepository
import com.theoriacodex.data.repository.NewPostMarks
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

    private class Member {
        val arrived = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        val unannounced = mutableSetOf<String>()
        var comeback = false
        var lastArrival: Long? = null
        var baselineAt: Long? = null
        val unread get() = arrived.count { it !in seen }
        val hasEvidence get() = unannounced.any { it !in seen }
    }

    @Test fun `every history follows the owner's wording whatever path stored the data`() = runTest {
        repeat(1_500) { seed ->
            val random = Random(seed)
            val store = InMemoryUiRestoreRepository()
            val alerts = UnitAlerts(store)
            val head = Member()
            var other = Member()
            val credits = mutableListOf<Long>()
            fun blank(profile: CreatorProfile, membership: String) =
                FollowedCreator(profile, membership, NewPostMarks(listOf("seed"), listOf("seed")))
            var headFollow = blank(profile, "m")
            var otherFollow = blank(alternate, "n")
            var now = 1_000L
            var counter = 0
            var extraFollowed = false
            var linked = false
            fun grouped() = extraFollowed && linked
            fun members() = if (grouped()) listOf(head, other) else listOf(head)
            suspend fun units() = creatorUnits(
                listOfNotNull(headFollow, otherFollow.takeIf { extraFollowed }),
                if (linked) listOf(listOf(profile, alternate)) else emptyList(),
            )
            suspend fun alertsUnchanged(label: String, change: () -> Unit) {
                val before = store.observeUnitAlerts().first()
                change()
                assertEquals(label, before, store.observeUnitAlerts().first())
            }
            alerts.sync(units(), now)
            repeat(40) { step ->
                now += when (random.nextInt(4)) {
                    0 -> random.nextLong(1, 48) * hour
                    1 -> random.nextLong(1, 40) * day
                    2 -> random.nextLong(61, 200) * day
                    else -> hour
                }
                val label = "seed $seed step $step"
                val pickOther = grouped() && random.nextBoolean()
                val target = if (pickOther) other else head
                when (random.nextInt(7)) {
                    0, 1 -> {
                        val fresh = List(random.nextInt(1, 4)) { "p${counter++}" }
                        alertsUnchanged(label) {
                            if (pickOther) otherFollow = otherFollow.copy(marks = otherFollow.marks.checked(fresh.reversed() + otherFollow.marks.latestPostIds, now))
                            else headFollow = headFollow.copy(marks = headFollow.marks.checked(fresh.reversed() + headFollow.marks.latestPostIds, now))
                        }
                        if (!target.hasEvidence) target.comeback = false
                        (target.lastArrival ?: target.baselineAt)?.let { if (now - it >= 60 * day) target.comeback = true }
                        target.lastArrival = now
                        target.baselineAt = target.baselineAt ?: now
                        target.arrived += fresh.reversed()
                        target.unannounced += fresh
                    }
                    2 -> {
                        val read = target.arrived.filter { it !in target.seen }.filter { random.nextBoolean() }.toSet()
                        alertsUnchanged(label) {
                            if (pickOther) otherFollow = otherFollow.copy(marks = otherFollow.marks.seen { it in read })
                            else headFollow = headFollow.copy(marks = headFollow.marks.seen { it in read })
                        }
                        if (read.isNotEmpty()) { target.seen += read; credits.clear() }
                    }
                    6 -> {
                        alertsUnchanged(label) {
                            if (pickOther) otherFollow = otherFollow.copy(marks = otherFollow.marks.checked(otherFollow.marks.latestPostIds, now))
                            else headFollow = headFollow.copy(marks = headFollow.marks.checked(headFollow.marks.latestPostIds, now))
                        }
                        target.baselineAt = target.baselineAt ?: now
                    }
                    5 -> {
                        val before = grouped()
                        if (random.nextBoolean()) extraFollowed = !extraFollowed else linked = !linked
                        if (!grouped()) { otherFollow = blank(alternate, "n"); other = Member() }
                        alerts.sync(units(), now)
                        if (before != grouped()) credits.clear()
                    }
                    3 -> if (random.nextInt(4) == 0) { alerts.engage(CheckUnitId("creator:m")); credits.clear() }
                    else -> {
                        val mode = random.nextInt(3)
                        val posted = mutableListOf<CheckedUnit>()
                        alerts.announce(
                            now,
                            live = { units() },
                            post = { units -> posted += units; if (mode == 0) emptySet() else units.mapTo(HashSet()) { it.id } },
                            consume = { units ->
                                units.single()
                                headFollow = headFollow.copy(marks = headFollow.marks.announced(headFollow.marks.unannouncedPostIds.toSet()))
                                otherFollow = otherFollow.copy(marks = otherFollow.marks.announced(otherFollow.marks.unannouncedPostIds.toSet()))
                            },
                        )
                        val hasEvidence = members().any { it.hasEvidence }
                        val unread = members().sumOf { it.unread }
                        val comeback = members().any { it.hasEvidence && it.comeback }
                        val ignored = credits.size >= 3 && now - credits.first() >= 30 * day
                        val expectPost = hasEvidence && unread > 0 && (comeback || !ignored)
                        assertEquals("$label post", expectPost, posted.isNotEmpty())
                        if (hasEvidence && unread > 0 && comeback) assertTrue("$label comeback", posted.isNotEmpty())
                        if (posted.isNotEmpty()) assertEquals("$label comeback flag", comeback, posted.single().comeback)
                        when {
                            unread == 0 -> { credits.clear(); members().forEach { it.unannounced.clear(); it.comeback = false } }
                            !hasEvidence -> Unit
                            !expectPost -> members().forEach { it.unannounced.clear() }
                            mode == 0 -> Unit
                            else -> {
                                if (comeback) credits.clear()
                                credits += now
                                members().forEach { it.unannounced.clear(); it.comeback = false }
                            }
                        }
                        val alert = store.observeUnitAlerts().first().getValue("creator:m")
                        assertEquals("$label pending", credits.size, alert.pending)
                        assertEquals("$label evidence", head.hasEvidence, headFollow.marks.unannounced)
                        if (grouped()) assertEquals("$label linked evidence", other.hasEvidence, otherFollow.marks.unannounced)
                    }
                }
                assertEquals("$label unread", members().sumOf { it.unread }, units().single { it.id.value == "creator:m" }.unread)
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
