package com.theoriacodex.app.recommend

import java.time.LocalDate
import kotlin.math.pow

const val HALF_LIFE_DAYS = 60

private const val DAY_MS = 86_400_000L
private const val HALF_LIFE_MS = HALF_LIFE_DAYS * DAY_MS

fun recencyWeight(ageMs: Long): Double = 0.5.pow(ageMs.coerceAtLeast(0L).toDouble() / HALF_LIFE_MS)

internal val MIN_EXPLICIT_SEARCH_WEIGHT = recencyWeight(2 * HALF_LIFE_MS)

internal val FADED_MEAN_WEIGHT = MIN_EXPLICIT_SEARCH_WEIGHT

internal fun LocalDate.startEpochMs(): Long = toEpochDay() * DAY_MS
