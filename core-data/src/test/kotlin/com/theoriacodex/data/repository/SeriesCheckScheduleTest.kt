package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesCheckScheduleTest {
    private val now = 1_000.days.inWholeMilliseconds
    private val day = 1.days.inWholeMilliseconds
    private val firstListed = now - 800 * day

    private fun entry(uploadedDaysAgo: Long?, firstSeen: Long = firstListed) =
        EntryFacts(null, null, uploadedDaysAgo?.let { now - it * day }, firstSeen, read = false, listed = true)

    private fun dated(vararg daysAgo: Long) = daysAgo.map { entry(it) }

    private fun wait(rows: List<EntryFacts>, now: Long) = rows.releaseHistory(SeriesKind.MANGA)?.let { checkWait(it, now) }

    private fun copy(number: Float, group: String?, uploadedAt: Long) = EntryFacts(number, group, uploadedAt, firstListed, read = false, listed = true)

    @Test
    fun `two groups' copies of each chapter pace a series by its chapters, each at its earliest upload (ADR 0015)`() {
        val week = 7 * day
        val hours = 3.hours.inWholeMilliseconds
        val chapters = (0 until 10).flatMap { k -> listOf(copy(k.toFloat(), "A", now - k * week - hours), copy(k.toFloat(), "B", now - k * week)) }

        assertEquals(7.days / CHECKS_PER_RELEASE_GAP, wait(chapters, now))
    }

    @Test
    fun `a number one group repeats, a copy with no group and an episode still count as separate releases (ADR 0015)`() {
        val repeated = listOf(copy(1f, "A", now - 2 * day), copy(1f, " A ", now - day))
        val unnamed = listOf(copy(2f, "A", now - 4 * day), copy(2f, null, now - 3 * day))
        val copies = listOf(copy(3f, "A", now - 6 * day), copy(-0f, "B", now - 5 * day), copy(0f, "C", now - 7 * day))

        assertEquals(4, (repeated + unnamed).releaseHistory(SeriesKind.MANGA)?.uploads?.size)
        assertEquals(listOf(now - 6 * day, now - 7 * day), copies.releaseHistory(SeriesKind.MANGA)?.uploads)
        assertEquals(3, copies.releaseHistory(SeriesKind.ANIME)?.uploads?.size)
    }

    @Test
    fun `a chapter the source stopped listing does not pace the series (ADR 0287)`() {
        val listed = dated(7, 14, 21)
        val gone = entry(0).copy(listed = false)

        assertEquals(wait(listed, now), wait(listed + gone, now))
        assertNull(listOf(gone).releaseHistory(SeriesKind.MANGA))
    }

    @Test
    fun `a skipped series inside its two-day wait is held back, a skipped series past it and a refresh by hand are checked (ADR 0250)`() {
        val runEvery = 6.hours
        val yesterday = now - day
        val threeDaysAgo = now - 3 * day
        val noHistory = { error("A held back or hand-refreshed series needs no entries") }

        assertEquals(CheckVerdict.HELD_BACK, checkVerdict(yesterday, yesterday, skipped = true, runEvery, now, noHistory))
        assertEquals(CheckVerdict.DUE, checkVerdict(threeDaysAgo, threeDaysAgo, skipped = true, runEvery, now, noHistory))
        assertEquals(CheckVerdict.DUE, checkVerdict(null, null, skipped = true, runEvery, now, noHistory))
        assertEquals(CheckVerdict.DUE, checkVerdict(yesterday, yesterday, skipped = false, runEvery = null, now, noHistory))
        assertEquals(CheckVerdict.DUE, checkVerdict(yesterday, yesterday, skipped = false, runEvery, now) { dated(0, 1, 2).releaseHistory(SeriesKind.MANGA) })
        assertEquals(CheckVerdict.NOT_DUE, checkVerdict(yesterday, yesterday, skipped = false, runEvery, now) { dated(700, 707, 714).releaseHistory(SeriesKind.MANGA) })
    }

    @Test
    fun `a skipped series whose last check failed waits two days from that attempt, and a series that is not skipped is due again on the next run (ADR 0250)`() {
        val runEvery = 6.hours
        val failedYesterday = SeriesCheckFacts(SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/s"), "S", now - 3 * day, now - day, dated(0, 1, 2))

        assertEquals(CheckVerdict.HELD_BACK, failedYesterday.verdict(skipped = true, runEvery, now))
        assertEquals(CheckVerdict.DUE, failedYesterday.copy(attemptedAtEpochMs = now - 3 * day).verdict(skipped = true, runEvery, now))
        assertEquals(CheckVerdict.DUE, failedYesterday.verdict(skipped = false, runEvery, now))
    }

    @Test
    fun `fewer than three upload dates give no pace, so the series is checked every run (ADR 0015)`() {
        assertNull(wait(dated(400, 800), now))
        assertNull(wait(List(5) { entry(null) }, now))
        assertNull(wait(dated(400, 800) + List(3) { entry(null) }, now))
        assertTrue(isCheckDue(now, 6.hours, now) { List(5) { entry(null) }.releaseHistory(SeriesKind.MANGA) })
    }

    @Test
    fun `the wait is a fraction of the median gap between the newest uploads, in whatever order the source lists them (ADR 0015)`() {
        assertEquals(7.days / CHECKS_PER_RELEASE_GAP, wait(dated(0, 7, 14, 21, 60), now))
        assertEquals(7.days / CHECKS_PER_RELEASE_GAP, wait(dated(60, 21, 14, 7, 0), now))
    }

    @Test
    fun `the median gap, not the shortest or the longest, sets the wait (ADR 0015)`() {
        assertEquals(7.hours, wait(dated(0, 1, 8, 15, 60), now))
    }

    @Test
    fun `only the ten newest uploads set the pace (ADR 0015)`() {
        assertEquals(1.hours, wait(dated(0, 1, 2, 3, 4, 5, 35, 65, 95, 125, 155, 185, 215), now))
    }

    @Test
    fun `a series quiet for longer than its usual gap waits by how long it has been quiet, up to the ceiling (ADR 0015)`() {
        assertEquals(32.days / CHECKS_PER_RELEASE_GAP, wait(dated(32, 39, 46), now))
        assertEquals(SERIES_CHECK_CEILING, wait(dated(700, 707, 714), now))
    }

    @Test
    fun `a chapter a check found counts as a release, whatever date its source gives it (ADR 0015)`() {
        val quiet = dated(700, 707, 714)
        assertEquals(7.days / CHECKS_PER_RELEASE_GAP, wait(quiet + entry(721, firstSeen = now), now))
        assertEquals(7.days / CHECKS_PER_RELEASE_GAP, wait(quiet + entry(null, firstSeen = now), now))
    }

    @Test
    fun `a series is skipped only while the next run still falls inside its wait, and is due at once when never checked or the clock went back (ADR 0015)`() {
        val weekly = dated(0, 7, 14)
        val runEvery = 6.hours
        val lastSkipped = now - (7.days / CHECKS_PER_RELEASE_GAP - runEvery).inWholeMilliseconds

        assertFalse(isCheckDue(lastSkipped, runEvery, now) { weekly.releaseHistory(SeriesKind.MANGA) })
        assertTrue(isCheckDue(lastSkipped - 1, runEvery, now) { weekly.releaseHistory(SeriesKind.MANGA) })
        assertTrue(isCheckDue(null, runEvery, now) { error("Never checked needs no entries") })
        assertTrue(isCheckDue(now + day, runEvery, now) { weekly.releaseHistory(SeriesKind.MANGA) })
    }

    @Test
    fun `a series at the ceiling is due without loading its chapters (ADR 0015)`() {
        val atCeiling = now - 2.days.inWholeMilliseconds

        assertTrue(isCheckDue(atCeiling, 6.hours, now) { error("A series at the ceiling needs no entries") })
    }

    @Test
    fun `a quiet series is checked by the last run before the ceiling, also after a check by hand between runs (ADR 0015)`() {
        val quiet = dated(700, 707, 714)
        val runEvery = 6.hours
        val lastSkipped = now - (SERIES_CHECK_CEILING - runEvery).inWholeMilliseconds
        assertFalse(isCheckDue(lastSkipped, runEvery, now) { quiet.releaseHistory(SeriesKind.MANGA) })
        assertTrue(isCheckDue(lastSkipped - 1, runEvery, now) { quiet.releaseHistory(SeriesKind.MANGA) })
    }
}
