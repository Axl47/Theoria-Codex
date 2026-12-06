package com.theoriacodex.app.series

import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeriesSearchRequestsTest {
    private val genre = SeriesSearchRequest.Genre(SourceKey.NHENTAI, "action")
    private val title = SeriesSearchRequest.Title("chainsaw man")

    @Test fun `a title request is held until consumed, once`() {
        val requests = SeriesSearchRequests()
        requests.request(title)
        assertEquals(title, requests.pending.value)
        requests.consume(title)
        assertNull(requests.pending.value)
    }

    @Test fun `a newer request replaces an older one and the older one cannot consume it`() {
        val requests = SeriesSearchRequests()
        requests.request(genre)
        requests.request(title)
        requests.consume(genre)
        assertEquals(title, requests.pending.value)
        requests.request(genre)
        assertEquals(genre, requests.pending.value)
    }
}
