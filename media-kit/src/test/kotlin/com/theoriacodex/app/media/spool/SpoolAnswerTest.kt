package com.theoriacodex.app.media.spool

import okhttp3.Headers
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
                assertEquals("$header row $row", expected, response.rangeAnswer(START.toLong(), END.toLong(), head(validator)))
            }
        }
    }

    @Test
    fun `a whole GET and a range classify a 429 as throttled and a 5xx as unavailable through one refusal, and no other status (ADR 0233)`() {
        val rows = listOf(
            OK to null,
            PARTIAL to null,
            FOUND to null,
            NOT_FOUND to null,
            NOT_SATISFIABLE to null,
            TOO_MANY_REQUESTS to RangeAnswer.Throttled,
            SERVER_ERROR to RangeAnswer.Unavailable,
            UNAVAILABLE to RangeAnswer.Unavailable,
        )
        rows.forEach { (code, expected) -> assertEquals("$code", expected, answer(code).refusal()) }
    }

    @Test
    fun `a range answered from another redirect target than the head's, a changed query included, is not used and refuses ranges, whatever it carries (ADR 0233)`() {
        val rows = listOf(
            answer(PARTIAL, "ETag" to ETAG, url = "https://media.test/b.gif") to RangeAnswer.Ignored,
            answer(PARTIAL, "ETag" to ETAG, url = "https://mirror.test/animation.gif") to RangeAnswer.Ignored,
            answer(PARTIAL, "ETag" to ETAG, url = "http://media.test/animation.gif") to RangeAnswer.Ignored,
            answer(PARTIAL, "ETag" to ETAG, url = "https://media.test:8443/animation.gif") to RangeAnswer.Ignored,
            answer(PARTIAL, "ETag" to "\"v2\"", url = "https://media.test/b.gif") to RangeAnswer.Ignored,
            answer(OK, "ETag" to ETAG, url = "https://media.test/b.gif") to RangeAnswer.Ignored,
            answer(PARTIAL, "ETag" to ETAG, url = "${ScriptedMediaHost.URL}?sig=2") to RangeAnswer.Ignored,
            answer(PARTIAL, "ETag" to ETAG, url = "${ScriptedMediaHost.URL}#frame") to RangeAnswer.Partial,
            answer(TOO_MANY_REQUESTS, url = "https://media.test/b.gif") to RangeAnswer.Throttled,
        )
        rows.forEachIndexed { row, (response, expected) ->
            assertEquals("row $row", expected, response.rangeAnswer(START.toLong(), END.toLong(), head(ETAG)))
        }
    }

    @Test
    fun `a date validates a head only when it is a minute or more older than the answer's own Date, and a weak ETag is no validator (ADR 0233)`() {
        val rows = listOf(
            answer(OK, "ETag" to ETAG) to ETAG,
            answer(OK, "ETag" to ETAG, "Last-Modified" to DATE) to ETAG,
            answer(OK, "Last-Modified" to DATE, "Date" to MINUTE_LATER) to DATE,
            answer(OK, "Last-Modified" to DATE, "Date" to SECONDS_LATER) to null,
            answer(OK, "Last-Modified" to DATE) to null,
            answer(OK, "Last-Modified" to "yesterday", "Date" to MINUTE_LATER) to null,
            answer(OK, "ETag" to "W/$ETAG", "Last-Modified" to DATE, "Date" to MINUTE_LATER) to DATE,
            answer(OK, "ETag" to "W/$ETAG", "Last-Modified" to DATE) to null,
            answer(OK, "ETag" to "W/$ETAG") to null,
            answer(OK, "ETag" to "\"caf\u00e9\"", "Last-Modified" to DATE, "Date" to MINUTE_LATER) to DATE,
            answer(OK, "ETag" to "\"caf\u00e9\"") to null,
        )
        rows.forEachIndexed { row, (response, expected) -> assertEquals("row $row", expected, response.headValidator()) }
        assertEquals(DATE, answer(OK, "ETag" to "W/$ETAG", "Last-Modified" to DATE).validator())
        assertEquals(RangeAnswer.Untrusted, answer(PARTIAL, "ETag" to "W/$ETAG").rangeAnswer(START.toLong(), END.toLong(), head(ETAG)))
    }

    @Test
    fun `a resumed GET continues the transfer only from the head's redirect target, and from any other starts a new transfer (ADR 0232, 0233)`() {
        val origin = answer(OK).origin()
        val known = SpoolHead(LENGTH.toLong(), ETAG, acceptsRanges = false, origin = origin)
        var state = SpoolState.start()
        val first = checkNotNull(state.claimNext(1).also { state = it.first }.second)
        state = state.head(first.id, known).release(first.id)
        val rows = listOf(
            known to state.transferId,
            known.copy(origin = answer(OK, url = "${ScriptedMediaHost.URL}#frame").origin()) to state.transferId,
            known.copy(origin = answer(OK, url = "${ScriptedMediaHost.URL}?sig=2").origin()) to state.transferId + 1,
            known.copy(origin = answer(OK, url = "https://media.test/b.gif").origin()) to state.transferId + 1,
            known.copy(origin = null) to state.transferId + 1,
        )
        rows.forEachIndexed { row, (resumed, transfer) ->
            val (claimed, claim) = state.claimNext(1)
            assertEquals("row $row", transfer, claimed.head(checkNotNull(claim).id, resumed).transferId)
        }
    }

    private fun head(validator: String) = SpoolHead(LENGTH.toLong(), validator, acceptsRanges = true, origin = answer(OK).origin())

    private fun answer(
        code: Int,
        vararg headers: Pair<String, String>,
        span: String? = null,
        bodyBytes: Int = END - START,
        url: String = ScriptedMediaHost.URL,
    ): Response =
        Response.Builder()
            .request(Request.Builder().url(url).build())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("")
            .headers(Headers.Builder().apply { headers.forEach { (name, value) -> addUnsafeNonAscii(name, value) } }.build())
            .apply { if (code == PARTIAL) header("Content-Range", span ?: "bytes $START-${END - 1}/$LENGTH") }
            .body(ByteArray(bodyBytes).toResponseBody())
            .build()

    private companion object {
        const val ETAG = "\"v1\""
        const val DATE = "Mon, 30 Nov 2026 00:00:00 GMT"
        const val MINUTE_LATER = "Mon, 30 Nov 2026 00:01:00 GMT"
        const val SECONDS_LATER = "Mon, 30 Nov 2026 00:00:59 GMT"
        const val START = 100
        const val END = 500
        const val LENGTH = 5_000
        const val OK = 200
        const val PARTIAL = 206
        const val FOUND = 302
        const val NOT_FOUND = 404
        const val NOT_SATISFIABLE = 416
        const val TOO_MANY_REQUESTS = 429
        const val SERVER_ERROR = 500
        const val UNAVAILABLE = 503
    }
}
