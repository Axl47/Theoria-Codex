package com.theoriacodex.app.series

import com.theoriacodex.data.repository.FollowedCheck
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class CheckFailureGroupingTest {
    @Test
    fun failuresGroupBySourceThenReasonAndDropSeriesNoLongerFollowed_adr_0220() {
        val unreachable = failure("/a")
        val parse = failure("/b", reason = SourceFailureReason.PARSE)
        val slow = failure("/c", reason = SourceFailureReason.TIMED_OUT)
        val elsewhere = failure("/d", source = "custom_mihon_2", reason = SourceFailureReason.BLOCKED)
        val check = FollowedCheck(emptyList(), checked = 5, failures = listOf(parse, unreachable, slow, elsewhere))
        val followed = setOf(unreachable, parse, slow).mapTo(HashSet()) { it.series.id }

        assertEquals(
            listOf(
                SourceFailures(
                    SourceKey.parseOrThrow("custom_mihon_1"),
                    "Ink Harbor",
                    listOf(
                        ProblemGroup(CheckProblem.UNREACHABLE, listOf(unreachable.series)),
                        ProblemGroup(CheckProblem.TIMED_OUT, listOf(slow.series)),
                        ProblemGroup(CheckProblem.SOURCE_ERROR, listOf(parse.series)),
                    ),
                ),
            ),
            check.stillFollowed(followed).bySource { if (it.id == "custom_mihon_1") "Ink Harbor" else null },
        )
        assertEquals(listOf("custom_mihon_1", "custom_mihon_2"), check.bySource { null }.map(SourceFailures::name))
    }
}
