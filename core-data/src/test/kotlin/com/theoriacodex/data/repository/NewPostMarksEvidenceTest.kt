package com.theoriacodex.data.repository

import com.theoriacodex.data.checks.UnitAlertRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NewPostMarksEvidenceTest {
    private val day = 24 * 60 * 60 * 1000L
    private fun source(id: String) = id.substringBefore(':')
    private fun NewPostMarks.announcedNow() = announced(unannouncedPostIds.toSet())

    @Test fun `follow with no posts, scrolling, then the first check counts nothing as new`() {
        val scrolled = NewPostMarks().including(listOf("a", "b"))
        val first = scrolled.checked(listOf("a", "b", "c"), 10L)
        assertEquals(0, first.newPostCount)
        assertFalse(first.unannounced)
        assertEquals(listOf("a", "b", "c").toSet(), first.knownPostIds.toSet())
    }

    @Test fun `a seeded follow keeps its snapshot as the anchor so a post added before the first check is new`() {
        val seeded = NewPostMarks(listOf("b", "a"), listOf("b", "a"), null)
        val checked = seeded.checked(listOf("c", "b", "a"), 10L)
        assertEquals(listOf("c"), checked.newPostIds)
        assertTrue(checked.unannounced)
        assertFalse(checked.comeback)
    }

    @Test fun `older posts sliding onto the page after a deletion are neither new nor stored`() {
        val before = NewPostMarks().checked(listOf("d", "c", "b"), 1L)
        val after = before.checked(listOf("c", "b", "a"), 2L)
        assertEquals(0, after.newPostCount)
        assertFalse(after.unannounced)
        assertEquals(listOf("c", "b"), after.latestPostIds)
    }

    @Test fun `each source keeps its own anchor so a new post behind another source's known first id is found (ADR 0250)`() {
        val before = NewPostMarks().checked(listOf("x:1", "y:1"), 1L, sourceOf = ::source)
        val after = before.checked(listOf("x:1", "y:2", "y:1", "x:0"), 2L, sourceOf = ::source)
        assertEquals(listOf("y:2"), after.newPostIds)
    }

    @Test fun `a source missing from a page keeps its old latest and its posts are not re-announced when it returns`() {
        val before = NewPostMarks().checked(listOf("x:1", "y:1"), 1L, sourceOf = ::source)
        val without = before.checked(listOf("x:2", "x:1"), 2L, sourceOf = ::source).announcedNow()
        assertEquals(listOf("x:2"), without.newPostIds)
        assertTrue("y:1" in without.latestPostIds)
        val back = without.seen().checked(listOf("x:2", "x:1", "y:1"), 3L, sourceOf = ::source)
        assertEquals(0, back.newPostCount)
        assertFalse(back.unannounced)
    }

    @Test fun `an empty successful page keeps the old latest and does not reset the arrival time (ADR 0250)`() {
        val first = NewPostMarks().checked(listOf("a"), 1L).checked(listOf("b", "a"), 5L)
        val empty = first.announcedNow().checked(emptyList(), 6L)
        assertEquals(first.latestPostIds, empty.latestPostIds)
        assertEquals(5L, empty.addedAtEpochMs)
        assertEquals(6L, empty.checkedAtEpochMs)
    }

    @Test fun `an addition after sixty quiet days is a comeback and the flag survives until announced (ADR 0250)`() {
        val base = NewPostMarks().checked(listOf("a"), 0L).checked(listOf("b", "a"), 1L).announcedNow()
        val quiet = base.checked(listOf("b", "a"), 100 * day)
        assertFalse(quiet.unannounced)
        val back = quiet.checked(listOf("c", "b", "a"), 100 * day + 1)
        assertTrue(back.unannounced && back.comeback)
        val again = back.checked(listOf("d", "c", "b", "a"), 100 * day + 2)
        assertTrue(again.comeback)
        assertTrue(back.announced(emptySet()).unannounced)
        assertTrue(back.announcedNow().let { !it.unannounced && !it.comeback })
    }

    @Test fun `an addition inside the hiatus is not a comeback and the first addition never is`() {
        val first = NewPostMarks().checked(listOf("a"), 0L).checked(listOf("b", "a"), 10 * day)
        assertFalse(first.comeback)
        val next = first.announcedNow().checked(listOf("c", "b", "a"), 10 * day + UnitAlertRules.HIATUS_MS - 1)
        assertFalse(next.comeback)
    }

    @Test fun `announcing by id keeps a post recorded after the snapshot, and a pending post that left the page is no longer unannounced (ADR 0250)`() {
        val first = NewPostMarks().checked(listOf("a"), 0L).checked(listOf("b", "a"), 5L)
        val snapshot = first.unannouncedPostIds.toSet()
        val later = first.checked(listOf("c", "b", "a"), 5L)
        val after = later.announced(snapshot)
        assertEquals(listOf("c"), after.unannouncedPostIds)
        assertTrue(after.unannounced)
        val gone = first.checked(listOf("a"), 6L)
        assertFalse(gone.unannounced)
    }

    @Test fun `scrolling past an already seen post leaves the seen order alone (ADR 0250)`() {
        val marks = NewPostMarks().checked(listOf("a", "b"), 0L).including(listOf("a", "b")).including(listOf("c"))
        assertEquals(listOf("c", "a", "b"), marks.knownPostIds)
        assertEquals(marks.knownPostIds, marks.including(listOf("b")).knownPostIds)
    }

    @Test fun `announcing clears only evidence that was read (ADR 0250)`() {
        val marks = NewPostMarks().checked(listOf("a"), 0L).checked(listOf("b", "a"), 5L)
        val newer = marks.checked(listOf("c", "b", "a"), 9L)
        assertTrue(newer.announced(setOf("b")).unannounced)
        assertFalse(newer.announced(setOf("b", "c")).unannounced)
    }
}
