package com.theoriacodex.sources.nhentai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NhentaiGalleryParserTest {
    @Test
    fun `a listing with no pages, cover or page count is a gallery of unknown length (ADR 0006, 0044)`() {
        val post = requireNotNull(parseNhentaiGallery(Json.parseToJsonElement("""{"id":1,"media_id":"9"}""").jsonObject))

        assertTrue(post.media.isEmpty())
        assertTrue(post.galleryLengthUnknown)
    }

    @Test
    fun `a listing that declares its page count knows its length (ADR 0044)`() {
        val post = requireNotNull(
            parseNhentaiGallery(Json.parseToJsonElement("""{"id":1,"media_id":"9","num_pages":12}""").jsonObject),
        )

        assertEquals(12, post.mediaCount)
        assertFalse(post.galleryLengthUnknown)
    }

    @Test
    fun `a gallery whose first page has no size takes its cover's size, then its thumbnail's (ADR 0048)`() {
        val coverSized = """
            {"id":1,"media_id":"9","images":{"thumbnail":{"t":"w","w":350,"h":500},
             "cover":{"t":"w","w":700,"h":1000},"pages":[{"t":"w"}]}}
        """
        val thumbnailSized = """
            {"id":1,"media_id":"9","thumbnail":{"path":"galleries/9/thumb.webp","width":250,"height":353},
             "pages":[{"number":1,"path":"galleries/9/1.webp"}]}
        """

        assertEquals(700 to 1000, gallerySize(coverSized))
        assertEquals(250 to 353, gallerySize(thumbnailSized))
    }

    @Test
    fun `each page carries its own size, and a page without one has none (ADR 0345)`() {
        val json = """
            {"id":1,"media_id":"9","pages":[{"number":1,"path":"galleries/9/1.webp","width":800,"height":1200},
             {"number":2,"path":"galleries/9/2.webp","w":800,"h":5000},{"number":3,"path":"galleries/9/3.webp"}]}
        """
        val pages = requireNotNull(parseNhentaiGallery(Json.parseToJsonElement(json).jsonObject)).media

        assertEquals(listOf(800 to 1200, 800 to 5000, null to null), pages.map { it.width to it.height })
    }

    private fun gallerySize(json: String): Pair<Int?, Int?> {
        val post = requireNotNull(parseNhentaiGallery(Json.parseToJsonElement(json).jsonObject))
        return post.width to post.height
    }
}
