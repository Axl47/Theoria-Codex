package com.theoriacodex.app.comments

import com.theoriacodex.app.creator.creatorBrowsingOf
import com.theoriacodex.domain.adapter.CreatorBrowsing
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CommentAuthorsTest {
    private val browsable = creatorBrowsingOf(SourceKey.PIXIV)

    @Test
    fun `a browseable author opens the creator page, any other with a profile url opens the site`() {
        val onPage = CreatorProfile(SourceKey.PIXIV, "painter", profileId = "1", profileUrl = "https://site/u/1", uploadsQuery = "user:1")
        assertEquals(AuthorDestination.CreatorPage(onPage), commentAuthorDestination(onPage, browsable))

        assertEquals(AuthorDestination.Browser("https://site/u/1"), commentAuthorDestination(onPage, CreatorBrowsing.Empty))
        assertEquals(AuthorDestination.Browser("https://site/u/1"), commentAuthorDestination(onPage.copy(source = SourceKey.IWARA), browsable))
    }

    @Test
    fun `no author, or one with nowhere to go, opens nothing`() {
        assertNull(commentAuthorDestination(null, browsable))
        assertNull(commentAuthorDestination(CreatorProfile(SourceKey.PIXIV, "ghost", profileUrl = " "), browsable))
    }
}
