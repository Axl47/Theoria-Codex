package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.sniffedSubtitleMimeType
import com.theoriacodex.domain.model.subtitleMimeType
import java.io.File
import java.util.Collections

open class FakeSeriesTransport(
    var free: Long = Long.MAX_VALUE,
    var pageType: String = "image/png",
) : SeriesTransport {
    val bodies: MutableMap<String, ByteArray> = Collections.synchronizedMap(LinkedHashMap())
    val playlists: MutableMap<String, HlsPlaylist> = Collections.synchronizedMap(LinkedHashMap())
    val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
    var recognise: (File) -> MediaFile? = { MediaFile("video/mp4", video = true, audio = true) }
    var segment: (File, ByteArray?) -> MediaFile? = { _, _ -> MediaFile("video/mp2t", video = true, audio = true) }
    var decodable: (String?) -> Boolean = { true }
    var answer: suspend (url: String) -> Unit = {}

    open suspend fun answered(url: String) {
        requests += url
        answer(url)
    }

    override suspend fun page(url: String, into: File): String {
        answered(url)
        into.writeBytes(bodies[url] ?: PNG)
        return pageType
    }

    override suspend fun file(
        url: String,
        headers: Map<String, String>,
        into: File,
        range: LongRange?,
        onBytes: suspend (done: Long, total: Long?) -> Unit,
    ): FetchedFile {
        answered(url)
        val body = bodies[url] ?: throw HttpStatusException(404, url)
        val slice = range?.let { body.copyOfRange(it.first.toInt(), it.last.toInt() + 1) } ?: body
        onBytes(0L, slice.size.toLong())
        write(into, slice)
        onBytes(slice.size.toLong(), slice.size.toLong())
        return FetchedFile(url)
    }

    open fun write(into: File, bytes: ByteArray) = into.writeBytes(bytes)

    override suspend fun text(url: String, headers: Map<String, String>, maxBytes: Int): FetchedText {
        answered(url)
        val body = bodies[url] ?: throw HttpStatusException(404, url)
        if (body.size > maxBytes) throw BodyTooLarge(url)
        return FetchedText(url, body)
    }

    override fun playlist(text: String, baseUrl: String, parent: FetchedText?): HlsPlaylist? = playlists[text]

    override fun recognise(file: File): MediaFile? = recognise.invoke(file)

    override fun segment(file: File, preceding: ByteArray?): MediaFile? = segment.invoke(file, preceding)

    override fun subtitle(bytes: ByteArray, vararg locations: String): String? =
        if (bytes.isEmpty()) null else sniffedSubtitleMimeType(bytes) ?: locations.firstNotNullOfOrNull(::subtitleMimeType)

    override fun decodable(codecs: String?): Boolean = decodable.invoke(codecs)

    override fun freeBytes(): Long = free

    companion object {
        val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47)
        val MP4 = byteArrayOf(0, 0, 0, 0x18) + "ftypisom".encodeToByteArray() + ByteArray(16) { it.toByte() }
    }
}
