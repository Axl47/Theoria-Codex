package com.theoriacodex.app.checks

import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesId
import org.junit.Assert.assertEquals
import org.junit.Test

class EligibleSeriesTest {
    private val day = 24 * 60 * 60 * 1000L
    private val active = SeriesId(SourceKey.PIXIV, "active")
    private val skippedRecent = SeriesId(SourceKey.PIXIV, "recent")
    private val skippedOld = SeriesId(SourceKey.PIXIV, "old")

    @Test fun `a skipped series is checked only every two days while active series always are (ADR 0250)`() {
        val eligible = eligibleSeries(
            listOf(active, skippedRecent, skippedOld),
            mapOf(skippedRecent to 9 * day, skippedOld to 7 * day),
            now = 10 * day,
        )
        assertEquals(setOf(active, skippedOld), eligible)
    }
}
