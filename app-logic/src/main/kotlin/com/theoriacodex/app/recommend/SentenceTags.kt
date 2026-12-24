package com.theoriacodex.app.recommend

import java.util.Locale

class SentenceRun internal constructor(internal val words: IntRange, val spellings: List<String>)

fun sentenceRuns(sentence: String): List<SentenceRun> {
    val words = WORD.findAll(sentence.lowercase(Locale.ROOT)).map(MatchResult::value).toList()
    return (1..LONGEST_RUN).flatMap { length ->
        words.windowed(length).mapIndexedNotNull { start, run ->
            if (run.first() in FILLER || run.last() in FILLER || length == 1 && run.single() in VAGUE) return@mapIndexedNotNull null
            SentenceRun(start until start + length, spellings(run.last()).map { (run.dropLast(1) + it).joinToString("_") })
        }
    }.take(MAX_RUNS)
}

fun sentenceTags(runs: List<SentenceRun>, counts: Map<String, Int>): List<String> {
    val known = runs.mapNotNull { run ->
        run.spellings.filter { (counts[it] ?: 0) >= MIN_POSTS }.maxByOrNull(counts::getValue)?.let { run.words to it }
    }
    return known.filterNot { (words, _) -> known.any { (other, _) -> other != words && words.first in other && words.last in other } }
        .map { it.second }.distinct().sortedBy(counts::getValue)
}

fun sentenceSearches(tags: List<String>, counts: Map<String, Int>): List<List<String>> {
    val strong = tags.filter { counts.getValue(it) >= STRONG_POSTS }
    val used = (if (strong.size >= 2) strong else tags).take(MAX_TAGS)
    val pairs = used.flatMapIndexed { index, tag -> used.drop(index + 1).map { listOf(tag, it) } }
    return pairs + used.take(1).map(::listOf)
}

private fun spellings(word: String): List<String> = listOfNotNull(
    word,
    when {
        word.length > 3 && PLURAL_ES.any(word::endsWith) -> word.dropLast(2)
        word.length > 2 && word.endsWith('s') && !word.endsWith("ss") -> word.dropLast(1)
        else -> null
    },
    word.dropLast(1).takeIf { word.length > 4 && word.endsWith('y') },
)

private val WORD = Regex("[\\p{L}\\p{N}']+")
private val PLURAL_ES = listOf("sses", "xes", "zes", "ches", "shes")
private val FILLER = (
    "a an the in on of with at over through someone people person is and something but while into from to by"
    ).split(' ').toSet()
private val VAGUE = setOf("late", "full", "home", "small", "very")
private const val LONGEST_RUN = 3
private const val MAX_RUNS = 30
private const val MAX_TAGS = 3
private const val MIN_POSTS = 20
private const val STRONG_POSTS = 1_000
