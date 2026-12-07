package com.theoriacodex.app.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.vision.DescriptionSearch
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.PhraseRank
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

internal data class PhraseState(val ready: Boolean, val phrase: String?, val result: PhraseRank?)

internal class DescriptionSearchViewModel(
    private val saved: SavedStateHandle,
    private val search: DescriptionSearch,
    private val scope: suspend () -> LibraryScope,
) : ViewModel() {
    private val applied = MutableStateFlow(0)
    private val state = MutableStateFlow(PhraseState(search.ready.value, saved[PHRASE], null))
    val phrase: StateFlow<PhraseState> = state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(saved.getStateFlow<String?>(PHRASE, null), search.ready, applied) { phrase, ready, _ -> phrase to ready }
                .collectLatest { (phrase, ready) ->
                    state.value = PhraseState(ready, phrase, if (phrase != null && !ready) PhraseRank.Unavailable else null)
                    if (phrase != null && ready) state.value = state.value.copy(result = rank(phrase))
                }
        }
    }

    fun apply(phrase: String) {
        saved[PHRASE] = phrase
        applied.value++
    }

    fun clear() {
        saved[PHRASE] = null
    }

    private suspend fun rank(phrase: String): PhraseRank = runCatchingPreservingCancellation { search.rank(phrase, scope()) }
        .getOrElse { error ->
            Diagnostics.report("vision", "Description search failed", error)
            PhraseRank.Failed
        }

    private companion object {
        const val PHRASE = "phrase"
    }
}
