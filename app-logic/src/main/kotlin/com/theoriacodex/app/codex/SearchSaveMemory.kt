package com.theoriacodex.app.codex

import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.query.QueryHash
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

class SearchSaveMemory {
    private val savesByQuery = MutableStateFlow(emptyMap<String, Map<String, Int>>())

    fun record(query: Query?, codexId: String) {
        val key = query?.let(QueryHash::from) ?: return
        savesByQuery.update { saves ->
            val counts = saves[key].orEmpty()
            saves + (key to counts + (codexId to (counts[codexId] ?: 0) + 1))
        }
    }

    fun observeSaves(query: Query?): Flow<Map<String, Int>> {
        val key = query?.let(QueryHash::from) ?: return flowOf(emptyMap())
        return savesByQuery.map { it[key].orEmpty() }.distinctUntilChanged()
    }

    fun boost(query: Query?, relevance: Map<String, Double>): Map<String, Double> {
        val counts = query?.let { savesByQuery.value[QueryHash.from(it)] } ?: return relevance
        return relevance + counts.mapValues { (codexId, saves) ->
            SEARCH_SAVE_TIER + saves.coerceAtMost(MAX_COUNTED_SAVES) * PER_SAVE_BOOST + (relevance[codexId] ?: 0.0) * PER_SAVE_BOOST
        }
    }
}

const val SEARCH_SAVE_TIER = 1.0
private const val PER_SAVE_BOOST = 0.01
private const val MAX_COUNTED_SAVES = 50
