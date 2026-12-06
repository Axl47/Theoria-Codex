package com.theoriacodex.data.checks

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface UnitAlertStore {
    fun observeUnitAlerts(): Flow<Map<String, UnitAlert>>
    suspend fun updateUnitAlerts(transform: (Map<String, UnitAlert>) -> Map<String, UnitAlert>)
}

class UnitAlerts(private val store: UnitAlertStore) {
    private val mutex = Mutex()

    fun observe(): Flow<Map<CheckUnitId, UnitAlert>> =
        store.observeUnitAlerts().map { alerts -> alerts.mapKeys { CheckUnitId(it.key) } }

    suspend fun announce(
        now: Long,
        live: suspend (Map<CheckUnitId, UnitAlert>) -> List<CheckedUnit>,
        post: suspend (List<CheckedUnit>) -> Set<CheckUnitId>,
        consume: suspend (List<CheckedUnit>) -> Unit,
    ) = mutex.withLock {
        val stored = currentAlerts()
        val units = live(stored)
        val effective = units.associate { it.id to UnitAlertRules.effective(stored[it.id], it.witness) }
        val unannounced = units.filter { it.unannounced }
        val due = unannounced
        val notify = due.filter { it.comeback || !UnitAlertRules.ignored(effective.getValue(it.id), now) }
        val silent = due - notify.toSet()
        val credited = if (notify.isEmpty()) emptySet() else post(notify.sortedByDescending { it.comeback }).intersect(notify.mapTo(HashSet()) { it.id })
        val consumed = silent + notify.filter { it.id in credited }
        val comebacks = notify.filter { it.comeback && it.id in credited }.mapTo(HashSet()) { it.id }
        if (comebacks.isNotEmpty()) writeCounters(units, now, comebacks, emptySet())
        if (consumed.isNotEmpty()) consume(consumed)
        writeCounters(units, now, credited, consumed.mapTo(HashSet()) { it.id })
    }

    private suspend fun writeCounters(units: List<CheckedUnit>, now: Long, counting: Set<CheckUnitId>, consumedIds: Set<CheckUnitId>) {
        store.updateUnitAlerts { current ->
            units.associate { unit ->
                var alert = UnitAlertRules.effective(current[unit.id.value], unit.witness)
                if (alert.baselineAt == null) alert = alert.copy(baselineAt = now)
                if (unit.unread == 0) alert = alert.reset()
                else if (unit.id in counting) alert = alert.counted(unit.comeback, now)
                if (unit.id in consumedIds) alert = alert.copy(announcedAt = maxOf(alert.announcedAt ?: 0L, unit.unannouncedThrough ?: 0L))
                unit.id.value to alert
            }
        }
    }

    suspend fun sync(units: List<CheckedUnit>, now: Long) = sync(now) { units }

    suspend fun sync(now: Long, live: suspend () -> List<CheckedUnit>) = mutex.withLock {
        val units = live()
        store.updateUnitAlerts { current ->
            units.associate { unit ->
                unit.id.value to (current[unit.id.value]?.let { (if (unit.kind == CheckUnitKind.CREATOR) UnitAlertRules.effective(it, unit.witness) else it).let { alert -> if (alert.baselineAt == null) alert.copy(baselineAt = now) else alert } }
                    ?: UnitAlert(baselineAt = now, witness = unit.witness))
            }
        }
    }

    suspend fun engage(id: CheckUnitId) = reset(listOf(id))

    suspend fun reset(ids: Collection<CheckUnitId>) = mutex.withLock {
        val targets = ids.mapTo(HashSet()) { it.value }
        store.updateUnitAlerts { current -> current.mapValues { (key, alert) -> if (key in targets) alert.reset() else alert } }
    }

    suspend fun setListed(listed: Set<CheckUnitId>) = mutex.withLock {
        val ids = listed.mapTo(HashSet()) { it.value }
        store.updateUnitAlerts { current -> current.mapValues { (key, alert) -> alert.copy(listed = key in ids) } }
    }

    private suspend fun currentAlerts(): Map<CheckUnitId, UnitAlert> =
        store.observeUnitAlerts().first().mapKeys { CheckUnitId(it.key) }
}
