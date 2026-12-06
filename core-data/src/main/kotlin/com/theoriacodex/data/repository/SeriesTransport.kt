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
        onBytes: suspend (done: Long, total: Long?) -> Unit = { _, _ -> },
    ): FetchedFile

    suspend fun text(url: String, headers: Map<String, String>, maxBytes: Int): FetchedText

    fun playlist(text: String, baseUrl: String): HlsPlaylist?

    fun tracks(file: File): FileTracks?

    fun freeBytes(): Long
}

data class FetchedFile(val url: String)

data class FileTracks(val video: Boolean, val audio: Boolean)

class FetchedText(val url: String, val bytes: ByteArray) {
    val text: String get() = bytes.decodeToString()
}

class HttpStatusException(val code: Int, url: String) : IOException("HTTP $code for $url") {
    val expired: Boolean get() = code in EXPIRED_STATUSES

    private companion object {
        val EXPIRED_STATUSES = setOf(401, 403, 404, 410)
    }
}

class NoSpaceLeft : IOException("There is not enough free space")

class BodyTooLarge(url: String) : IOException("The response from $url is too large")

sealed interface HlsPlaylist

data class HlsMultivariant(val variants: List<HlsVariant>, val audio: List<HlsRendition>) : HlsPlaylist

data class HlsVariant(val url: String, val bandwidth: Int, val audioGroup: String?, val codecs: String?, val resolution: String?) {
    val height: Int? get() = resolution?.substringAfter('x', "")?.toIntOrNull()
}

data class HlsRendition(val url: String?, val group: String, val name: String?, val default: Boolean)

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
