package com.theoriacodex.domain.series

import kotlin.math.ceil
import kotlin.math.floor

const val MAX_MISSING_CHAPTERS = 50

private val VOLUME = Regex("""\b(?:vol(?:umen?)?|tom[eo])[.\s]*(\d+)""", RegexOption.IGNORE_CASE)
private val NAMED_NUMBER = Regex("""\d+(?:\.\d+)?""")

val SeriesEntry.numberedByVolume: Boolean
    get() {
        val number = number ?: return false
        val volume = VOLUME.find(name) ?: return false
        return volume.groupValues[1].toFloat() == floor(number) &&
            NAMED_NUMBER.findAll(name.removeRange(volume.range)).none { it.value.toFloat() == number }
    }

fun missingChapters(previous: Float?, next: Float?, listed: Collection<Float> = emptyList()): List<IntRange> {
    if (previous == null || next == null || !previous.isFinite() || !next.isFinite() || previous < 0f || next <= previous) return emptyList()
    val low = floor(previous.toDouble()) + 1
    val high = ceil(next.toDouble()) - 1
    if (high < low || high >= Int.MAX_VALUE - 1 || high - low > MAX_MISSING_CHAPTERS + listed.size) return emptyList()
    val present = listed.filter { it == floor(it) && it >= low && it <= high }.map { it.toInt() }.distinct().sorted()
    if (high - low + 1 - present.size > MAX_MISSING_CHAPTERS) return emptyList()
    var start = low.toInt()
    return buildList {
        for (number in present + (high.toInt() + 1)) {
            if (number > start) add(start until number)
            start = number + 1
        }
    }
}
