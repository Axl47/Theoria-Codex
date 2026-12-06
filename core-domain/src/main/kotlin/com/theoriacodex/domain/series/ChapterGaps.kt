package com.theoriacodex.domain.series

import kotlin.math.ceil
import kotlin.math.floor

fun missingChapters(previous: Float?, next: Float?): IntRange? {
    if (previous == null || next == null || !previous.isFinite() || !next.isFinite() || next <= previous) return null
    val from = floor(previous).toInt() + 1
    val to = ceil(next).toInt() - 1
    return (from..to).takeUnless { it.isEmpty() }
}

fun missingChapters(previous: Float?, next: Float?, listed: Set<Float>): IntRange? {
    val range = missingChapters(previous, next) ?: return null
    val absent = range.filter { it.toFloat() !in listed }
    if (absent.isEmpty() || absent.size != absent.last() - absent.first() + 1) return null
    return absent.first()..absent.last()
}
