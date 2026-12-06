package com.theoriacodex.app.triage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.app.codex.QuickSave
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.vision.PictureTags
import kotlinx.coroutines.CoroutineScope

class TriageDeckViewModel(
    feed: TriageFeed,
    actions: TriageActions,
    quickSave: QuickSave,
    query: Query?,
    writeScope: CoroutineScope,
    removal: TriageRemoval? = null,
    pictures: PictureTags = PictureTags.None,
    onDecision: (TriageDecisionEvent) -> Unit = {},
) : ViewModel() {
    val deck = TriageDeck(
        viewModelScope, feed, actions, quickSave, query, fromForYou = false, writeScope, removal, onDecision = onDecision, pictures = pictures,
    )

    override fun onCleared() = deck.close()
}
