package com.theoriacodex.data.repository

import java.io.File
import java.io.IOException

interface SeriesTransport {
    suspend fun page(url: String, into: File): String

    suspend fun file(
        url: String,
        headers: Map<String, String>,
        into: File,
        range: LongRange? = null,
        resume: Resume? = null,
        onOpen: suspend (Opened) -> Unit = {},
        onBytes: suspend (done: Long, total: Long?) -> Unit = { _, _ -> },
    ): FetchedFile

    suspend fun text(url: String, headers: Map<String, String>, maxBytes: Int): FetchedText

    fun playlist(text: String, baseUrl: String, parent: FetchedText? = null): HlsPlaylist?

    fun recognise(file: File): MediaFile?

    fun segment(file: File, preceding: ByteArray?): MediaFile?

    fun subtitle(bytes: ByteArray, vararg locations: String): String?

    fun webvttSegment(bytes: ByteArray): Boolean

    fun decodable(codecs: String?): Boolean

    fun freeBytes(): Long
}

data class FetchedFile(val url: String)

data class Opened(val url: String, val validator: String?, val total: Long?, val resumedFrom: Long = 0L)

data class Resume(val offset: Long, val validator: String, val total: Long, val origin: String)

fun addressOrigin(url: String): String = ORIGIN.find(url)?.value ?: url

private val ORIGIN = Regex("""^[^:/?#]+://[^/?#]*""")

data class MediaFile(val mime: String, val video: Boolean, val audio: Boolean)

class FetchedText(val url: String, val bytes: ByteArray) {
    val text: String get() = bytes.decodeToString()
}

class HttpStatusException(val code: Int, url: String) : IOException("HTTP $code for $url") {
    val expired: Boolean get() = code in EXPIRED_STATUSES

    val gone: Boolean get() = code == NOT_FOUND || code == GONE

    val permanent: Boolean get() = code in CLIENT_ERRORS && code !in TRANSIENT_CLIENT_ERRORS

    val rateLimited: Boolean get() = code == TOO_MANY_REQUESTS

    private companion object {
        const val NOT_FOUND = 404
        const val GONE = 410
        const val TOO_MANY_REQUESTS = 429
        val EXPIRED_STATUSES = setOf(401, 403, NOT_FOUND, GONE)
        val CLIENT_ERRORS = 400..499
        val TRANSIENT_CLIENT_ERRORS = setOf(408, TOO_MANY_REQUESTS)
    }
}

class TransitFailed(cause: IOException) : IOException(cause.message, cause)

class UnsupportedAddress(url: String) : IOException("$url can't be fetched")

class NoSpaceLeft : IOException("There is not enough free space")

class BodyTooLarge(url: String) : IOException("The response from $url is too large")

sealed interface HlsPlaylist

data class HlsMultivariant(
    val variants: List<HlsVariant>,
    val audio: List<HlsRendition>,
    val subtitles: List<HlsRendition> = emptyList(),
) : HlsPlaylist

data class HlsVariant(
    val url: String,
    val bandwidth: Int,
    val audioGroup: String?,
    val codecs: String?,
    val resolution: String?,
    val subtitleGroup: String? = null,
) {
    val height: Int? get() = resolution?.substringAfter('x', "")?.toIntOrNull()
}

data class HlsRendition(val url: String?, val group: String, val name: String?, val default: Boolean, val language: String? = null)

data class HlsMedia(val segments: List<HlsSegment>, val ended: Boolean, val protected: Boolean, val gaps: Boolean = false) : HlsPlaylist

data class HlsSegment(
    val url: String,
    val range: LongRange?,
    val durationUs: Long,
    val discontinuity: Int,
    val sequence: Long,
    val init: HlsInit?,
    val key: HlsKey?,
)

data class HlsInit(val url: String, val range: LongRange?, val key: HlsKey?)

data class HlsKey(val url: String, val iv: String?)
