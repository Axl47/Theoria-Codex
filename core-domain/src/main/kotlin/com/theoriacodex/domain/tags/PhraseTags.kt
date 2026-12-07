package com.theoriacodex.domain.tags

class PhraseTags(phrase: String) {
    private val stems: Set<String> = stemsOf(phrase)

    fun matches(tag: String): Boolean {
        val tagStems = stemsOf(tag)
        return tagStems.isNotEmpty() && stems.containsAll(tagStems)
    }

    private companion object {
        val WORD = Regex("""[\p{L}\p{N}]+""")
        val STOP_WORDS = setOf("a", "an", "the", "in", "on", "of", "with", "at", "over", "through", "someone", "people", "person", "is", "and")
        val ES_ENDINGS = listOf("sses", "xes", "zes", "ches", "shes")

        fun stemsOf(text: String): Set<String> =
            WORD.findAll(normalizeMatchToken(text)).map { it.value }.filterNot { it in STOP_WORDS }.map(::singular).toSet()

        fun singular(word: String): String = when {
            word.length > 3 && ES_ENDINGS.any(word::endsWith) -> word.dropLast(2)
            word.length > 2 && word.endsWith('s') && !word.endsWith("ss") -> word.dropLast(1)
            else -> word
        }
    }
}
