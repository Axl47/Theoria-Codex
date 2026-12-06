package com.theoriacodex.domain.series

import kotlin.math.ceil
import kotlin.math.floor

const val MAX_MISSING_CHAPTERS = 50

fun missingChapters(previous: Float?, next: Float?, listed: Collection<Float> = emptyList()): List<IntRange> {
    if (previous == null || next == null || !previous.isFinite() || !next.isFinite() || next <= previous) return emptyList()
    val low = floor(previous.toDouble()) + 1
    val high = ceil(next.toDouble()) - 1
    if (high < low) return emptyList()
    val present = listed.filter { it.isFinite() && it >= low && it <= high && it == floor(it) }.mapTo(sortedSetOf()) { it.toInt() }
    if (high - low + 1 - present.size > MAX_MISSING_CHAPTERS) return emptyList()
    val ranges = mutableListOf<IntRange>()
    var start = low.toInt()
    for (number in present + (high.toInt() + 1)) {
        if (number > start) ranges += start until number
        start = number + 1
    }
    return ranges
}
