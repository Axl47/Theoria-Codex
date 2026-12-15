package com.theoriacodex.app.checks

import com.theoriacodex.data.repository.FollowedCheck
import com.theoriacodex.data.repository.SeriesUpdate
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import org.junit.Assert.assertEquals
import org.junit.Test

class SeriesCheckSummaryTest {
    @Test fun `the series check line says how many were not due and how many the skipped wait held back (ADR 0250)`() {
        val found = SeriesUpdate(Series(SeriesId(SourceKey.PIXIV, "/s"), "S"), listOf(SeriesEntry("/s/1", "1")))
        val check = FollowedCheck(listOf(found), checked = 4, notDue = 7, heldBack = 2)

        assertEquals(
            "Checked 4 followed series in 12 s, 7 not due, 2 held back: 1 with new chapters or episodes, 0 failed",
            seriesCheckSummary(check, 12),
        )
    }
}
