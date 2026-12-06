package com.theoriacodex.data.repository

import com.theoriacodex.data.checks.UnitAlert
import com.theoriacodex.data.checks.UnitAlertRules
import com.theoriacodex.data.checks.creatorUnits
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AbsorbedMarksTest {
    private val day = 24 * 60 * 60 * 1000L
    private val pixiv = CreatorProfile(SourceKey.PIXIV, "Artist", "1", uploadsQuery = "user:1")
    private val iwara = CreatorProfile(SourceKey.IWARA, "Artist", "2", uploadsQuery = "user:2")

    private fun post(creator: CreatorProfile, id: String) = Post(
        id = PostId(creator.source, id),
        preview = ImageRef(url = null, localPath = null, mime = null),
        full = null,
        pageUrl = null,
        width = null,
        height = null,
        canonicalTags = emptyList(),
        rawTags = emptyList(),
        authorName = null,
        createdAtEpochMs = null,
        creatorProfiles = listOf(creator),
    )

    private val card = post(pixiv, "p1")
    private val copy = post(iwara, "w1")
    private val absorbed = mapOf(copy.id to card)

    private fun follows(
        pixivSeen: List<String> = emptyList(),
        pixivLatest: List<String> = emptyList(),
        iwaraLatest: List<String> = listOf("w1"),
        unannounced: List<String> = emptyList(),
    ) = listOf(
        FollowedCreator(pixiv, "a", seenPostIds = pixivSeen, latestPostIds = pixivLatest, checkedAtEpochMs = 1, unannouncedPostIds = emptyList()),
        FollowedCreator(iwara, "b", latestPostIds = iwaraLatest, checkedAtEpochMs = 1, unannouncedPostIds = unannounced),
    )

    private fun List<FollowedCreator>.unread() = flatMap { it.newPostIds }.toSet()

    @Test
    fun `a copy of a card you already saw is not new and the card stays seen (ADR 0248)`() {
        val after = follows(pixivSeen = listOf("p1"), pixivLatest = listOf("p1")).absorbing(absorbed)

        assertEquals(emptySet<PostId>(), after.unread())
        assertEquals(listOf("p1"), after[0].seenPostIds)
    }

    @Test
    fun `a copy of a card that is still new leaves one mark on the card (ADR 0248)`() {
        val after = follows(pixivLatest = listOf("p1")).absorbing(absorbed)

        assertEquals(setOf(card.id), after.unread())
    }

    @Test
    fun `a card nobody marked takes the mark of the copy that was dropped, announcement included (ADR 0248)`() {
        val after = follows(unannounced = listOf("w1")).absorbing(absorbed)

        assertEquals(setOf(card.id), after.unread())
        assertEquals(listOf("p1"), after[0].unannouncedPostIds)
        assertEquals(emptyList<String>(), after[1].unannouncedPostIds)
        assertFalse(after[1].comeback)
        assertEquals(listOf(true, false), creatorUnits(after).map { it.unannounced })
    }

    @Test
    fun `dropping a copy writes no seen mark, so the witness and a skipped unit stay as they were (ADR 0248, 0250)`() {
        val before = follows(pixivLatest = listOf("p1", "p0"), iwaraLatest = listOf("w1", "w0"))
        val units = creatorUnits(before)
        val alert = units.associate { it.id.value to UnitAlert(pending = 3, since = 0, witness = it.witness) }
        val after = before.absorbing(absorbed)
        val unitsAfter = creatorUnits(after)

        assertEquals(units.map { it.witness }, unitsAfter.map { it.witness })
        assertEquals(before.map { it.seenPostIds }, after.map { it.seenPostIds })
        assertTrue(unitsAfter.all { UnitAlertRules.skipped(it, alert[it.id.value], 40 * day) })
    }

    @Test
    fun `the same drop on saved searches keeps the card and takes the copy's announcement (ADR 0248)`() {
        val marks = mapOf(
            "s1" to NewPostMarks(latestPostIds = listOf(copy.id.markKey(), "x:1"), unannouncedPostIds = listOf(copy.id.markKey())),
            "s2" to NewPostMarks(seenPostIds = listOf(card.id.markKey()), latestPostIds = listOf(card.id.markKey(), copy.id.markKey())),
        )

        val after = marks.absorbing(absorbed)

        assertEquals(listOf(card.id.markKey(), "x:1"), after.getValue("s1").newPostIds)
        assertEquals(listOf(card.id.markKey()), after.getValue("s1").unannouncedPostIds)
        assertEquals(emptyList<String>(), after.getValue("s2").newPostIds)
        assertEquals(marks.getValue("s2").seenPostIds, after.getValue("s2").seenPostIds)
    }

    @Test
    fun `dropping twice changes nothing more (ADR 0248)`() {
        val once = follows(unannounced = listOf("w1")).absorbing(absorbed)

        assertEquals(once, once.absorbing(absorbed))
    }
}
