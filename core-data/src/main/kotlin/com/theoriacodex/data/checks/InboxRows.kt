package com.theoriacodex.data.checks

data class InboxRow(val unit: CheckedUnit, val skipped: Boolean)

fun inboxRows(units: List<CheckedUnit>, alerts: Map<CheckUnitId, UnitAlert>, now: Long): List<InboxRow> =
    units.filter { it.unread > 0 }
        .map { InboxRow(it, UnitAlertRules.skipped(it, alerts[it.id], now)) }
        .sortedWith(compareByDescending<InboxRow> { it.unit.lastActivityAtEpochMs ?: Long.MIN_VALUE }.thenBy { it.unit.id.value })
