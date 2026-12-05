package com.theoriacodex.domain.encoding

fun cleanDisplayText(value: String, maxLength: Int): String {
    val cleaned = value.map { if (isUnsafeDisplayCharacter(it)) ' ' else it }.joinToString("").trim().take(maxLength)
    val whole = if (cleaned.lastOrNull()?.isHighSurrogate() == true) cleaned.dropLast(1) else cleaned
    return whole.trim()
}

private fun isUnsafeDisplayCharacter(character: Char): Boolean =
    character < ' ' || character == '\u007F' || character in BIDI_CONTROLS

private val BIDI_CONTROLS = setOf('؜', '‎', '‏') + ('‪'..'‮') + ('⁦'..'⁩')
