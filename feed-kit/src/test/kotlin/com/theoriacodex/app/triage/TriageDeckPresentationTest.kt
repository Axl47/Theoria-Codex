package com.theoriacodex.app.triage

import com.theoriacodex.app.codex.ChosenCodex
import com.theoriacodex.app.codex.SaveSuggestion
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.search.filterSearchResults
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.navigation.TriageSeed
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.DateRange
import com.theoriacodex.domain.model.Post
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TriageDeckPresentationTest {
    private val skies = SaveSuggestion("codex-1", "Skies", emptyList())
    private val post = testPost()
    private val cat = HideTarget.Tag(post.id.source, "cat")

    @Test fun `each direction asks for its action`() {
        assertEquals(TriageChoice.Like, choiceFor(SwipeDirection.Right, skies, cat))
        assertEquals(TriageChoice.Skip, choiceFor(SwipeDirection.Left, skies, cat))
        assertEquals(TriageChoice.Save(ChosenCodex.Existing("codex-1", "Skies")), choiceFor(SwipeDirection.Up, skies, cat))
        assertEquals(TriageChoice.Hide(cat), choiceFor(SwipeDirection.Down, skies, cat))
    }

    @Test fun `up with no Codex to save to asks for nothing so the picker opens`() {
        assertNull(choiceFor(SwipeDirection.Up, null, cat))
    }

    @Test fun `down with nothing to hide is a skip`() {
        assertEquals(TriageChoice.Skip, choiceFor(SwipeDirection.Down, skies, null))
    }

    @Test fun `a seed settled to a wider date range keeps the posts the old range dropped`() {
        val old = testPost(sourcePostId = "old", createdAtEpochMs = 10L)
        val recent = testPost(sourcePostId = "recent", createdAtEpochMs = 100L)
        val lastWeek = DateRange.Between(fromEpochMs = 50L, toEpochMs = null)
        val seed = TriageSeed(listOf(recent), SearchVisibilityFilters(dateRange = lastWeek), lengthFilterActive = false) { posts, range, _ ->
            filterSearchResults(posts, SearchVisibilityFilters(dateRange = range), emptySet(), emptySet())
        }
        assertEquals(listOf(recent), seed.filter(listOf(old, recent), emptyMap()))

        val cleared = seed.settled(sameQuery = false, dateRange = null)
        assertEquals(listOf(old, recent), cleared.filter(listOf(old, recent), emptyMap()))
        assertNull(cleared.filters.dateRange)
        assertEquals(emptyList<Post>(), cleared.posts)
        assertEquals(listOf(recent), seed.settled(sameQuery = true, dateRange = lastWeek).posts)
    }

    @Test fun `progress counts the card on screen over the posts so far and marks a feed with more`() {
        val posts = List(60) { testPost(sourcePostId = "p$it") }
        assertEquals("14 / 60", progressLabel(TriageDeckState(posts = posts, index = 13)))
        assertEquals("60 / 60+", progressLabel(TriageDeckState(posts = posts, index = 60, canLoadMore = true)))
    }

    @Test fun `likes, saves, hides and keeps are confirmed in place with display tags and a skip is not`() {
        assertNotNull(noticeLabel(TriageNotice(TriageDecision.Liked(post), failed = false)))
        assertTrue(noticeLabel(TriageNotice(TriageDecision.Saved(post, "Skies"), failed = false)).orEmpty().contains("Skies"))
        val hid = noticeLabel(TriageNotice(TriageDecision.Hid(post, HideTarget.Tag(post.id.source, "wolf_girl")), failed = false)).orEmpty()
        assertTrue(hid, "wolf girl" in hid && "wolf_girl" !in hid)
        val creator = CreatorProfile(post.id.source, "blue_ink")
        assertEquals("Hid blue_ink", noticeLabel(TriageNotice(TriageDecision.Hid(post, HideTarget.Creator(creator)), failed = false)))
        assertNull(noticeLabel(TriageNotice(TriageDecision.Skipped(post), failed = false)))
        assertNotNull(noticeLabel(TriageNotice(TriageDecision.Kept(post), failed = false)))
    }

    @Test fun `a failed decision says so in the same place`() {
        for (decision in listOf(TriageDecision.Liked(post), TriageDecision.Saved(post, "Skies"), TriageDecision.Hid(post, cat))) {
            val failed = noticeLabel(TriageNotice(decision, failed = true))
            assertNotNull(failed)
            assertNotEquals(noticeLabel(TriageNotice(decision, failed = false)), failed)
        }
    }
}
