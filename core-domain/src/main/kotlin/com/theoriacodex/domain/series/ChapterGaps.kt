package com.theoriacodex.domain.series

import java.util.SortedSet
import kotlin.math.ceil
import kotlin.math.floor

const val MAX_MISSING_CHAPTERS = 50

fun missingChapters(previous: Float?, next: Float?, listed: SortedSet<Int> = sortedSetOf()): List<IntRange> {
    if (previous == null || next == null || !previous.isFinite() || !next.isFinite() || previous < 0f || next <= previous) return emptyList()
    val low = floor(previous.toDouble()) + 1
    val high = ceil(next.toDouble()) - 1
    if (high > Int.MAX_VALUE - 1 || high < low) return emptyList()
    val present = listed.subSet(low.toInt(), high.toInt() + 1)
    if (high - low + 1 - present.size > MAX_MISSING_CHAPTERS) return emptyList()
    val ranges = mutableListOf<IntRange>()
    var start = low.toInt()
    for (number in present + (high.toInt() + 1)) {
        if (number > start) ranges += start until number
        start = number + 1
    }
    return ranges
}
