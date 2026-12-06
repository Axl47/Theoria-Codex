package com.theoriacodex.data.checks

import com.theoriacodex.data.repository.InMemoryUiRestoreRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class UnitAlertsTest {
    private val day = 24 * 60 * 60 * 1000L
    private val id = CheckUnitId("creator:m")

    private fun unit(
        unread: Int = 1,
        unannounced: Boolean = true,
        comeback: Boolean = false,
        witness: String? = "w",
        through: Long? = 1L,
    ) = CheckedUnit(id, CheckUnitKind.CREATOR, "Artist", unread, unannounced, comeback, through, witness, null, emptyList())

    private class Run(val posted: MutableList<List<CheckUnitId>> = mutableListOf(), val consumed: MutableList<CheckUnitId> = mutableListOf())

    private suspend fun UnitAlerts.pass(now: Long, unit: CheckedUnit?, credit: Boolean = true, run: Run = Run()): Run {
        announce(
            now,
            live = { listOfNotNull(unit) },
            post = { units -> run.posted += units.map { it.id }; if (credit) units.mapTo(HashSet()) { it.id } else emptySet() },
            consume = { units -> run.consumed += units.map { it.id } },
        )
        return run
    }

    private suspend fun InMemoryUiRestoreRepository.alert() = observeUnitAlerts().first().getValue(id.value)

    @Test fun `the third counted notification is the last one before thirty days then the unit goes silent (ADR 0250)`() = runTest {
        val store = InMemoryUiRestoreRepository()
        val alerts = UnitAlerts(store)
        alerts.sync(listOf(unit()), now = 0L)
        repeat(3) { alerts.pass(it * day, unit()) }
        assertEquals(3, store.alert().pending)
        assertTrue(alerts.pass(10 * day, unit()).posted.isNotEmpty())
        assertEquals(4, store.alert().pending)
        val silent = alerts.pass(31 * day, unit())
        assertTrue(silent.posted.isEmpty())
        assertEquals(listOf(id), silent.consumed)
        assertEquals(4, store.alert().pending)
    }

    @Test fun `thirty days without three notifications is not ignored`() = runTest {
        val store = InMemoryUiRestoreRepository()
        val alerts = UnitAlerts(store)
        alerts.sync(listOf(unit()), 0L)
        alerts.pass(0L, unit()); alerts.pass(day, unit())
        assertTrue(alerts.pass(40 * day, unit()).posted.isNotEmpty())
    }

    @Test fun `a comeback notifies even when ignored and restarts the count at one (ADR 0250)`() = runTest {
        val store = InMemoryUiRestoreRepository()
        val alerts = UnitAlerts(store)
        alerts.sync(listOf(unit()), 0L)
        repeat(3) { alerts.pass(it * day, unit()) }
        assertTrue(alerts.pass(40 * day, unit()).posted.isEmpty())
        val back = alerts.pass(200 * day, unit(comeback = true))
        assertEquals(listOf(listOf(id)), back.posted)
        assertEquals(1, store.alert().pending)
        assertEquals(200 * day, store.alert().since)
    }

    @Test fun `a counter write that fails after a comeback is consumed has already restarted the count (ADR 0250)`() = runTest {
        val store = InMemoryUiRestoreRepository()
        val alerts = UnitAlerts(store)
        alerts.sync(listOf(unit()), 0L)
        repeat(3) { alerts.pass(it * day, unit()) }
        val failing = object : UnitAlertStore by store {
            var failWrites = false
            override suspend fun updateUnitAlerts(transform: (Map<String, UnitAlert>) -> Map<String, UnitAlert>) {
                if (failWrites) throw IllegalStateException("crash") else store.updateUnitAlerts(transform)
            }
        }
        try {
            UnitAlerts(failing).announce(200 * day, { listOf(unit(comeback = true)) }, { it.mapTo(HashSet()) { u -> u.id } }, { failing.failWrites = true })
            fail()
        } catch (_: IllegalStateException) { }
        assertEquals(1, store.alert().pending)
        assertEquals(200 * day, store.alert().since)
    }

    @Test fun `a unit first met by a pass gets a baseline so a later series arrival can count (ADR 0250)`() = runTest {
        val store = InMemoryUiRestoreRepository()
        UnitAlerts(store).pass(5L, unit(unread = 0, unannounced = false))
        assertEquals(5L, store.alert().baselineAt)
    }

    @Test fun `a witness change, engage or nothing left unread re-enables the unit (ADR 0250)`() = runTest {
        val store = InMemoryUiRestoreRepository()
        val alerts = UnitAlerts(store)
        alerts.sync(listOf(unit()), 0L)
        repeat(3) { alerts.pass(it * day, unit()) }
        assertTrue(alerts.pass(40 * day, unit(witness = "changed")).posted.isNotEmpty())
        assertEquals(1, store.alert().pending)
        repeat(2) { alerts.pass((41 + it) * day, unit(witness = "changed")) }
        assertTrue(alerts.pass(80 * day, unit(witness = "changed")).posted.isEmpty())
        alerts.engage(id)
        assertTrue(alerts.pass(81 * day, unit(witness = "changed")).posted.isNotEmpty())
        repeat(2) { alerts.pass((82 + it) * day, unit(witness = "changed")) }
        alerts.pass(120 * day, unit(unread = 0, unannounced = false, witness = "changed"))
        assertEquals(0, store.alert().pending)
    }

    @Test fun `a post that credits nothing leaves the evidence and the counters alone (ADR 0250)`() = runTest {
        val store = InMemoryUiRestoreRepository()
        val alerts = UnitAlerts(store)
        alerts.sync(listOf(unit()), 0L)
        val run = alerts.pass(day, unit(), credit = false)
        assertTrue(run.consumed.isEmpty())
        assertEquals(0, store.alert().pending)
        assertEquals(null, store.alert().announcedAt)
    }

    @Test fun `a crash after the post re-announces and a crash between consume and counters lags the counter (ADR 0250)`() = runTest {
        val store = InMemoryUiRestoreRepository()
        val alerts = UnitAlerts(store)
        alerts.sync(listOf(unit()), 0L)
        try {
            alerts.announce(day, { listOf(unit()) }, { throw IllegalStateException("crash") }, { })
            fail()
        } catch (_: IllegalStateException) { }
        assertEquals(0, store.alert().pending)
        val again = alerts.pass(2 * day, unit())
        assertEquals(1, again.posted.size)

        val failing = object : com.theoriacodex.data.checks.UnitAlertStore by store {
            var failWrites = false
            override suspend fun updateUnitAlerts(transform: (Map<String, UnitAlert>) -> Map<String, UnitAlert>) {
                if (failWrites) throw IllegalStateException("crash") else store.updateUnitAlerts(transform)
            }
        }
        val crashing = UnitAlerts(failing)
        var consumed = false
        failing.failWrites = false
        try {
            crashing.announce(3 * day, { listOf(unit()) }, { it.mapTo(HashSet()) { u -> u.id } }, { consumed = true; failing.failWrites = true })
            fail()
        } catch (_: IllegalStateException) { }
        assertTrue(consumed)
        assertEquals(1, store.alert().pending)
    }

    @Test fun `sync drops alerts of vanished units and gives new units a fresh baseline`() = runTest {
        val store = InMemoryUiRestoreRepository()
        val alerts = UnitAlerts(store)
        alerts.sync(listOf(unit()), 5L)
        repeat(3) { alerts.pass(it * day, unit()) }
        alerts.sync(emptyList(), 50L)
        assertTrue(store.observeUnitAlerts().first().isEmpty())
        alerts.sync(listOf(unit()), 60L)
        assertEquals(UnitAlert(baselineAt = 60L, witness = "w"), store.alert())
    }

    @Test fun `concurrent announces, engages and syncs lose no counter`() = runTest {
        val store = InMemoryUiRestoreRepository()
        val alerts = UnitAlerts(store)
        alerts.sync(listOf(unit()), 0L)
        List(20) { n ->
            async {
                alerts.pass(n * 1000L, unit())
                alerts.sync(listOf(unit()), n * 1000L)
            }
        }.awaitAll()
        assertEquals(20, store.alert().pending)
        assertFalse(UnitAlertRules.ignored(store.alert(), 20_000L))
    }
}
