package com.theoriacodex.extensionhost

import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesId
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Test

class ExtensionImageAddressTest {
    private val images = ExtensionImages(lazyOf(ByteArray(ExtensionImages.KEY_BYTES) { 7 }))
    private val source = FragmentSource()
    private val key = MihonKind.sourceKey(source.id).also { images.publish(listOf(MihonKind.hosted(source, HostServices(images)))) }

    @Test
    fun `a stored address loses a tag only at the start of its fragment, so an own fragment holding the tag text further on reaches the source (ADR 0059)`() {
        val cover = checkNotNull(images.address(Series(SeriesId(key, "/s"), "Series", coverUrl = "https://img.test/c.webp#tile#mihon=1")))

        assertEquals("fragment tile#mihon=1", fetch(cover))
        assertEquals("https://img.test/c.webp#tile#mihon=1", "https://img.test/c.webp#tile#mihon=1".withoutLegacyTag())
        assertEquals("https://img.test/c.webp", "https://img.test/c.webp#mihon=7.00000000000000000000000000000000".withoutLegacyTag())
        assertEquals("https://img.test/c.webp", "https://img.test/c.webp".withoutLegacyTag())
    }

    @Test
    fun `an address tagged as the source built it keeps a literal trailing space in its own fragment, and tags like its text otherwise (ADR 0059)`() {
        val spaced = "https://img.test/p.webp".toHttpUrl().newBuilder().fragment("tile ").build()

        assertEquals("fragment tile ", fetch(images.tag(key, spaced)))
        listOf("https://img.test/p.webp", "https://img.test/p.webp#tile%20").forEach { address ->
            assertEquals(images.tag(key, address), images.tag(key, address.toHttpUrl()))
            assertEquals(images.tag(key, address, "2"), images.tag(key, address.toHttpUrl(), "2"))
        }
    }

    private fun fetch(address: String): String =
        OkHttpClient.Builder().addInterceptor(images).build().newCall(Request.Builder().url(address).build()).execute().body.string()

    private class FragmentSource : HttpSource() {
        override val id = 11L
        override val name = "Tiles"
        override val lang = "en"
        override val baseUrl = "https://tiles.test"
        override val supportsLatest = false

        override val client: OkHttpClient = OkHttpClient.Builder()
            .addInterceptor(answering { request -> cannedResponse(request, body = "fragment ${request.url.encodedFragment}") })
            .build()

        override fun headersBuilder() = Headers.Builder()
    }
}
