package com.theoriacodex.domain.vision

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface PhraseRank {
    data class Ranked(val scores: Map<PostId, Float>, val shown: Int, val notSearched: Int) : PhraseRank

    data object Failed : PhraseRank

    data object Unavailable : PhraseRank
}

interface DescriptionSearch {
    val ready: StateFlow<Boolean>

    suspend fun rank(phrase: String, scope: LibraryScope): PhraseRank

    suspend fun fit(phrase: String, post: Post): Float? = null

    object None : DescriptionSearch {
        override val ready: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()

        override suspend fun rank(phrase: String, scope: LibraryScope): PhraseRank = PhraseRank.Unavailable
    }
}
