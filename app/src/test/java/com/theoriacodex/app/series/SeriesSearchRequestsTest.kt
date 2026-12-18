package com.theoriacodex.app.series

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeriesSearchRequestsTest {
    @Test fun `a title request is held until consumed, once`() {
        val requests = SeriesSearchRequests()
        requests.request("chainsaw man")
        assertEquals("chainsaw man", requests.pending.value)
        requests.consume("chainsaw man")
        assertNull(requests.pending.value)
    }

    @Test fun `a newer request replaces an older one and the older one cannot consume it`() {
        val requests = SeriesSearchRequests()
        requests.request("berserk")
        requests.request("chainsaw man")
        requests.consume("berserk")
        assertEquals("chainsaw man", requests.pending.value)
    }
}
