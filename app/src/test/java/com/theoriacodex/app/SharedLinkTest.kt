package com.theoriacodex.app

import com.theoriacodex.app.settings.openLinksSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SharedLinkTest {
    @Test fun `a shared link is found among a title and trailing punctuation`() {
        assertEquals("https://www.pixiv.net/artworks/1", firstLinkUrl("Nice piece https://www.pixiv.net/artworks/1"))
        assertEquals("https://gelbooru.com/index.php?page=post&s=view&id=2", firstLinkUrl("(see https://gelbooru.com/index.php?page=post&s=view&id=2)."))
        assertEquals("HTTP://hitomi.la/x", firstLinkUrl("HTTP://hitomi.la/x"))
        assertNull(firstLinkUrl("no link in this text"))
    }

    @Test fun `a shared Theoria app link is found like a web link (ADR 0240)`() {
        assertEquals("theoriacodex://open#v=1&t=repo&url=https%3A%2F%2Frepo.test", firstLinkUrl("Repo: theoriacodex://open#v=1&t=repo&url=https%3A%2F%2Frepo.test."))
        assertEquals("https://theoria.axor.dev/open#v=1&t=series", firstLinkUrl("Read this https://theoria.axor.dev/open#v=1&t=series"))
        assertNull(firstLinkUrl("ftp://files.test/x"))
    }

    @Test fun `a link on its own line keeps its trailing dot and one in prose loses it (ADR 0240)`() {
        val link = "https://theoria.axor.dev/open/#v=1&t=series&title=Vol."
        assertEquals(link, firstLinkUrl(" $link\n"))
        assertEquals("https://theoria.axor.dev/open/#v=1&t=series", firstLinkUrl("Read https://theoria.axor.dev/open/#v=1&t=series."))
        assertEquals(link, firstLinkUrl("Frieren · Episode 5\n$link"))
        assertEquals(link, firstLinkUrl("Frieren https://example.test/frieren · Episode 5\n$link"))
        assertEquals("https://example.test/a", firstLinkUrl("https://example.test/a)."))
    }

    @Test fun `the links summary says which sites are on`() {
        assertEquals("Off. Provider links open in your browser", openLinksSummary(0, 17))
        assertEquals("On for 3 of 17 sites", openLinksSummary(3, 17))
        assertEquals("On for all supported sites", openLinksSummary(17, 17))
    }
}
