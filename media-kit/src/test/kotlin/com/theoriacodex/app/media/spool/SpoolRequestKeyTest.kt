package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.normalizeMediaUrl
import com.theoriacodex.app.source.requestHeaders
import com.theoriacodex.app.viewer.gifRequest
import com.theoriacodex.domain.model.SourceKey
import java.util.Locale
import okhttp3.Headers.Companion.toHeaders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SpoolRequestKeyTest {
    @Test fun `header order does not change the key`() {
        assertEquals(
            SpoolRequest(URL, linkedMapOf("Referer" to REFERER, "User-Agent" to AGENT)).key,
            SpoolRequest(URL, linkedMapOf("User-Agent" to AGENT, "Referer" to REFERER)).key,
        )
    }

    @Test fun `header name case does not change the key (ADR 0233)`() {
        assertEquals(
            SpoolRequest(URL, mapOf("Referer" to REFERER, "User-Agent" to AGENT)).key,
            SpoolRequest(URL, mapOf("referer" to REFERER, "user-agent" to AGENT)).key,
        )
    }

    @Test fun `an unkeyed header is left out whatever its case`() {
        val bare = SpoolRequest(URL, mapOf("Referer" to REFERER)).key
        val lower = mapOf("Referer" to REFERER, "authorization" to "Bearer a")
        val upper = mapOf("Referer" to REFERER, "AUTHORIZATION" to "Bearer b")
        assertEquals(bare, SpoolRequest(URL, lower, unkeyedHeaders = setOf("Authorization")).key)
        assertEquals(bare, SpoolRequest(URL, upper, unkeyedHeaders = setOf("authorization")).key)
    }

    @Test fun `a different query is a different key`() {
        val headers = mapOf("Referer" to REFERER)
        assertNotEquals(SpoolRequest("$URL?page=1", headers).key, SpoolRequest("$URL?page=2", headers).key)
    }

    @Test fun `the feed and the Viewer build one key for every source (ADR 0233, 0235)`() {
        val custom = requireNotNull(SourceKey.parse("custom_safebooru_org"))
        val gelbooruCdn = "https://video-cdn3.gelbooru.com/images/aa/bb/c.gif"
        assertNotEquals(gelbooruCdn, normalizeMediaUrl(SourceKey.GELBOORU, gelbooruCdn))
        val cases = (SourceKey.builtIns + custom).map { source -> source to URL } + (SourceKey.GELBOORU to gelbooruCdn)

        cases.forEach { (source, location) ->
            val viewer = gifRequest(source, location).key
            val url = normalizeMediaUrl(source, location) ?: location
            val headers = source.requestHeaders()
            val lowercased = headers.mapKeys { (name, _) -> name.lowercase(Locale.ROOT) }
            assertEquals("$source $location", viewer, feedGifRequest(url, headers.toHeaders()).key)
            assertEquals("$source $location lowercased", viewer, feedGifRequest(url, lowercased.toHeaders()).key)
        }
    }

    private companion object {
        const val URL = "https://example.test/images/a.gif"
        const val REFERER = "https://example.test/"
        const val AGENT = "Mozilla/5.0"
    }
}
