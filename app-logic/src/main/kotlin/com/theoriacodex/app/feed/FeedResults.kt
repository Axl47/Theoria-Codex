package com.theoriacodex.app.feed

import com.theoriacodex.domain.orchestration.SourceRunStatus

fun mergeFeedStatuses(previous: List<SourceRunStatus>, incoming: List<SourceRunStatus>): List<SourceRunStatus> =
    (previous.associateBy(SourceRunStatus::source) + incoming.associateBy(SourceRunStatus::source))
        .values.sortedBy { it.source.id }
