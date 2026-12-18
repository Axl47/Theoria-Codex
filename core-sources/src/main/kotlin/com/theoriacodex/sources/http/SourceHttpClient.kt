package com.theoriacodex.sources.http

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

data class SourceHttpResponse(
    val statusCode: Int,
    val body: String,
    val headers: Map<String, List<String>> = emptyMap(),
)

fun Map<String, List<String>>.header(name: String): String? =
    entries.firstOrNull { (key, _) -> key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

fun Map<String, List<String>>.retryAfterMs(nowEpochMs: Long): Long? {
    val value = header("Retry-After")?.trim() ?: return null
    val seconds = value.removePrefix("+")
    if (seconds.isNotEmpty() && seconds.all { it in '0'..'9' }) {
        return seconds.toLongOrNull()?.takeIf { it <= Long.MAX_VALUE / MILLIS_PER_SECOND }?.times(MILLIS_PER_SECOND) ?: Long.MAX_VALUE
    }
    return try {
        (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - nowEpochMs).coerceAtLeast(0L)
    } catch (_: DateTimeParseException) {
        null
    }
}

private const val MILLIS_PER_SECOND = 1_000L

data class SourceByteRange(
    val startInclusive: Long,
    val endInclusive: Long,
) {
    init {
        require(startInclusive >= 0L) { "Byte range start must be non-negative" }
        require(endInclusive >= startInclusive) { "Byte range end must not precede its start" }
    }

    val headerValue: String
        get() = "bytes=$startInclusive-$endInclusive"
}

data class SourceByteResponse(
    val statusCode: Int,
    val body: ByteArray,
    val headers: Map<String, List<String>> = emptyMap(),
)

class SourceHttpBodyTooLargeException(
    val maxBodyBytes: Int,
) : IllegalStateException("Source HTTP response exceeded the $maxBodyBytes byte limit")

const val THEORIA_SOURCE_USER_AGENT: String = "TheoriaCodex/1.0 (Android source adapter)"

const val BROWSER_USER_AGENT: String = "Mozilla/5.0"

const val DEFAULT_MAX_SOURCE_TEXT_BODY_BYTES: Int = 8 * 1024 * 1024
const val DEFAULT_MAX_SOURCE_BINARY_BODY_BYTES: Int = 8 * 1024 * 1024

interface SourceHttpClient {
    suspend fun get(
        url: String,
        query: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
    ): SourceHttpResponse

    suspend fun getBytes(
        url: String,
        query: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        range: SourceByteRange? = null,
        maxBodyBytes: Int = DEFAULT_MAX_SOURCE_BINARY_BODY_BYTES,
    ): SourceByteResponse {
        throw UnsupportedOperationException("Binary GET is not supported by this HTTP client")
    }

    suspend fun postForm(
        url: String,
        form: Map<String, String>,
        headers: Map<String, String> = emptyMap(),
    ): SourceHttpResponse

    suspend fun postJson(
        url: String,
        body: String,
        headers: Map<String, String> = emptyMap(),
    ): SourceHttpResponse {
        throw UnsupportedOperationException("JSON POST is not supported by this HTTP client")
    }
}

internal fun Map<String, String>.withByteRange(range: SourceByteRange?): Map<String, String> {
    if (range == null) return this
    require(keys.none { it.equals("Range", ignoreCase = true) }) {
        "Pass either SourceByteRange or a Range header, not both"
    }
    return this + mapOf(
        "Range" to range.headerValue,
        "Accept-Encoding" to "identity",
    )
}
