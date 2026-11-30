package com.theoriacodex.app.media.spool

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

class SpoolAnswerTest {
    @Test
    fun `a range answer is written only when its span, total, length and validator all match the request, for either validator kind (ADR 0233)`() {
        for ((header, validator) in listOf("ETag" to ETAG, "Last-Modified" to DATE)) {
            val other = if (header == "ETag") "\"v2\"" else "Tue, 01 Dec 2026 00:00:00 GMT"
            val rows = listOf(
                answer(PARTIAL, header to validator) to RangeAnswer.Partial,
                answer(PARTIAL, header to other) to RangeAnswer.Untrusted,
                answer(PARTIAL) to RangeAnswer.Untrusted,
                answer(PARTIAL, header to validator, span = "bytes $START-${END}/$LENGTH") to RangeAnswer.Untrusted,
                answer(PARTIAL, header to validator, span = "bytes $START-${END - 1}/${LENGTH + 1}") to RangeAnswer.Untrusted,
                answer(PARTIAL, header to validator, span = "bytes $START-${END - 1}/*") to RangeAnswer.Untrusted,
                answer(PARTIAL, header to validator, bodyBytes = END - START - 1) to RangeAnswer.Untrusted,
                answer(OK, header to validator) to RangeAnswer.Ignored,
                answer(OK, header to other) to RangeAnswer.Untrusted,
                answer(OK) to RangeAnswer.Untrusted,
                answer(TOO_MANY_REQUESTS) to RangeAnswer.Throttled,
                answer(UNAVAILABLE) to RangeAnswer.Unavailable,
                answer(NOT_SATISFIABLE, header to validator) to RangeAnswer.Untrusted,
                answer(FOUND, header to validator) to RangeAnswer.Untrusted,
            )
            rows.forEachIndexed { row, (response, expected) ->
                assertEquals("$header row $row", expected, response.rangeAnswer(START.toLong(), END.toLong(), LENGTH.toLong(), validator))
            }
        }
    }

    @Test
    fun `a weak ETag is no validator, so its date or nothing stands in and a range it answers is untrusted (ADR 0233)`() {
        assertEquals(DATE, answer(OK, "ETag" to "W/$ETAG", "Last-Modified" to DATE).validator())
        assertEquals(null, answer(OK, "ETag" to "W/$ETAG").validator())
        assertEquals(RangeAnswer.Untrusted, answer(PARTIAL, "ETag" to "W/$ETAG").rangeAnswer(START.toLong(), END.toLong(), LENGTH.toLong(), ETAG))
    }

    private fun answer(code: Int, vararg headers: Pair<String, String>, span: String? = null, bodyBytes: Int = END - START): Response =
        Response.Builder()
            .request(Request.Builder().url(ScriptedMediaHost.URL).build())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("")
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .apply { if (code == PARTIAL) header("Content-Range", span ?: "bytes $START-${END - 1}/$LENGTH") }
            .body(ByteArray(bodyBytes).toResponseBody())
            .build()

    private companion object {
        const val ETAG = "\"v1\""
        const val DATE = "Mon, 30 Nov 2026 00:00:00 GMT"
        const val START = 100
        const val END = 500
        const val LENGTH = 5_000
        const val OK = 200
        const val PARTIAL = 206
        const val FOUND = 302
        const val NOT_SATISFIABLE = 416
        const val TOO_MANY_REQUESTS = 429
        const val UNAVAILABLE = 503
    }
}
