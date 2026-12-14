package com.theoriacodex.app.search

import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.domain.orchestration.SourceRunState
import com.theoriacodex.domain.orchestration.SourceRunStatus

internal data class SearchSourceOutcome(val succeeded: Int, val failures: List<SourceRunStatus>) {
    val attempted: Int get() = succeeded + failures.size
}

internal val SearchUiState.partialSourceOutcome: SearchSourceOutcome?
    get() {
        val applied = query.appliedSourceScope
        if (applied is SearchSourceScope.Single || applied != query.draftSourceScope || loading) return null
        val succeeded = content.statuses.count { it.state == SourceRunState.SUCCESS }
        val failures = content.statuses.filter { it.state == SourceRunState.FAILED }
        return SearchSourceOutcome(succeeded, failures).takeIf { succeeded > 0 && failures.isNotEmpty() }
    }
