package com.theoriacodex.data.checks

import com.theoriacodex.domain.series.SeriesId

data class SeriesArrival(val firstSeenAtEpochMs: Long, val read: Boolean)

data class SeriesCheckInput(
    val id: SeriesId,
    val title: String,
    val readCount: Int,
    val arrivals: List<SeriesArrival>,
)

fun seriesUnitId(id: SeriesId): CheckUnitId = CheckUnitId("series:${id.source.id}:${id.address}")

fun seriesUnits(inputs: List<SeriesCheckInput>, alerts: Map<CheckUnitId, UnitAlert>): List<CheckedUnit> =
    inputs.map { input ->
        val unitId = seriesUnitId(input.id)
        val alert = alerts[unitId]
        val baseline = alert?.baselineAt
        val fresh = if (baseline == null) emptyList() else input.arrivals.filter { !it.read && it.firstSeenAtEpochMs > baseline }
        val announcedAfter = maxOf(baseline ?: 0L, alert?.announcedAt ?: 0L)
        val unannounced = fresh.filter { it.firstSeenAtEpochMs > announcedAfter }
        val stamps = input.arrivals.map { it.firstSeenAtEpochMs }.distinct().sorted()
        val comeback = unannounced.map { it.firstSeenAtEpochMs }.distinct().any { at ->
            stamps.lastOrNull { it < at }?.let { previous -> at - previous >= UnitAlertRules.HIATUS_MS } == true
        }
        CheckedUnit(
            id = unitId,
            kind = CheckUnitKind.SERIES,
            title = input.title,
            unread = fresh.size,
            unannounced = unannounced.isNotEmpty(),
            comeback = comeback,
            unannouncedThrough = unannounced.maxOfOrNull { it.firstSeenAtEpochMs },
            witness = input.readCount.toString(),
            lastActivityAtEpochMs = input.arrivals.maxOfOrNull { it.firstSeenAtEpochMs },
            members = listOf(CheckMember(input.id.toString(), input.id.source)),
        )
    }
