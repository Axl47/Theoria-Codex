package com.theoriacodex.domain.vision

import com.theoriacodex.domain.model.PostId

sealed interface PhraseRank {
    data class Ranked(val scores: Map<PostId, Float>, val shown: Int, val notSearched: Int) : PhraseRank

    data object Failed : PhraseRank

    data object Unavailable : PhraseRank
}

fun interface DescriptionSearch {
    suspend fun rank(phrase: String, scope: LibraryScope): PhraseRank

    companion object {
        val None = DescriptionSearch { _, _ -> PhraseRank.Unavailable }
    }
}
