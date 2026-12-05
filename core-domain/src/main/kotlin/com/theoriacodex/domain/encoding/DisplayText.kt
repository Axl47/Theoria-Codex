package com.theoriacodex.domain.encoding

fun cleanDisplayText(value: String, maxLength: Int): String {
    val cleaned = value.map { if (isUnsafeDisplayCharacter(it)) ' ' else it }.joinToString("").trim().take(maxLength)
    val whole = if (cleaned.lastOrNull()?.isHighSurrogate() == true) cleaned.dropLast(1) else cleaned
    return whole.trim()
}

private fun isUnsafeDisplayCharacter(character: Char): Boolean = character.isISOControl() || character in INVISIBLE_LAYOUT

private val INVISIBLE_LAYOUT = setOf('؜', '‎', '‏', ' ', ' ') + ('‪'..'‮') + ('⁦'..'⁩')
