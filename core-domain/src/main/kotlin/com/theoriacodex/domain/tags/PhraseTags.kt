package com.theoriacodex.domain.tags

class PhraseTags(phrase: String) {
    private val stems: Set<String> = WORD.findAll(normalizeMatchToken(phrase)).map { it.value }.filterNot { it in STOP_WORDS }
        .flatMap { listOf(it, it.trimEnd('s')) }.toSet()

    fun matches(tag: String): Boolean {
        val parts = normalizeMatchToken(tag).split(' ').filter(String::isNotEmpty)
        return parts.isNotEmpty() && parts.all { it in stems || it.trimEnd('s') in stems }
    }

    private companion object {
        val WORD = Regex("""[\p{L}\p{N}]+""")
        val STOP_WORDS = setOf("a", "an", "the", "in", "on", "of", "with", "at", "over", "through", "someone", "people", "person", "is", "and")
    }
}
