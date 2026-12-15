package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.SearchTagType
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.tags.matchIdentity
import java.time.LocalDate

data class SearchedTagTotal(
    val type: SearchTagType,
    val token: String,
    val count: Long,
    val term: SearchTerm,
    val lastSearchedOn: LocalDate?,
)

val SEARCHED_TERM_ORDER: Comparator<SearchTerm> =
    compareBy<SearchTerm> { it.value != it.value.lowercase() }
        .thenBy(SearchTerm::value)
        .thenBy(SearchTerm::facet)
        .thenBy(nullsFirst(), SearchTerm::sourceNamespace)

private val SPELLING_TO_SHOW: Comparator<Map.Entry<SearchedTagKey, Long>> =
    compareByDescending<Map.Entry<SearchedTagKey, Long>> { it.value }.thenBy(SEARCHED_TERM_ORDER) { it.key.term }

fun searchedTagTotals(
    counts: Map<SearchedTagKey, Long>,
    searchedOn: Map<SearchedTagKey, LocalDate> = emptyMap(),
): List<SearchedTagTotal> = counts.entries
    .groupBy { (key, _) -> matchIdentity(key.source, key.term) }
    .filterKeys { identity -> identity.token.isNotBlank() }
    .entries
    .groupBy { (identity, _) -> identity.type to identity.token }
    .map { (typeAndToken, sources) ->
        val spellings = sources.flatMap { (_, spellings) -> spellings }
        SearchedTagTotal(
            type = typeAndToken.first,
            token = typeAndToken.second,
            count = sources.maxOf { (_, spellings) -> spellings.fold(0L) { total, (_, count) -> total.saturatingAdd(count) } },
            term = spellings.minWith(SPELLING_TO_SHOW).key.term,
            lastSearchedOn = spellings.mapNotNull { (key, _) -> searchedOn[key] }.maxOrNull(),
        )
    }
