@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.diagnostics

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

enum class MediaResponseType { VIDEO, OCTET_STREAM, HTML, JSON, TEXT, IMAGE, ARCHIVE, OTHER }

enum class MediaBodyKind { HTML, XML, JSON, TEXT, GIF, JPEG, PNG, WEBP, ZIP, VIDEO, EMPTY, UNKNOWN }

data class MediaResponse(val status: Int? = null, val mediaType: String? = null, val body: MediaBodyKind? = null) {
    val type: MediaResponseType? get() = mediaType?.let(::responseTypeOf)

    fun describe(): String = listOfNotNull(
        status?.let { "status=$it" },
        mediaType?.let { "contentType=$it" },
        body?.let { "body=$it" },
    ).joinToString(" ")
}

class SniffingDataSource(
    private val upstream: DataSource,
    private val onBody: (MediaBodyKind) -> Unit,
) : DataSource {
    private var prefix: ByteArray? = null
    private var seen = 0

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        prefix = if (dataSpec.position == 0L) ByteArray(SNIFF_BYTES) else null
        seen = 0
        return upstream.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = upstream.read(buffer, offset, length)
        val head = prefix ?: return read
        if (read == C.RESULT_END_OF_INPUT) {
            finishPrefix(head)
        } else if (read > 0) {
            val take = minOf(read, SNIFF_BYTES - seen)
            System.arraycopy(buffer, offset, head, seen, take)
            seen += take
            if (seen == SNIFF_BYTES) finishPrefix(head)
        }
        return read
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        prefix = null
        upstream.close()
    }

    private fun finishPrefix(head: ByteArray) {
        prefix = null
        onBody(bodyKindOf(head, seen))
    }
}

internal fun bodyKindOf(bytes: ByteArray, count: Int): MediaBodyKind {
    if (count == 0) return MediaBodyKind.EMPTY
    fun startsWith(at: Int, text: String) =
        at + text.length <= count && text.indices.all { bytes[at + it] == text[it].code.toByte() }
    fun byte(at: Int) = if (at < count) bytes[at].toInt() and BYTE_MASK else -1
    when {
        startsWith(0, "GIF8") -> return MediaBodyKind.GIF
        byte(0) == JPEG_MARKER && byte(1) == JPEG_SECOND && byte(2) == JPEG_MARKER -> return MediaBodyKind.JPEG
        byte(0) == PNG_MARKER && startsWith(1, "PNG") -> return MediaBodyKind.PNG
        startsWith(0, "RIFF") && startsWith(8, "WEBP") -> return MediaBodyKind.WEBP
        startsWith(0, "PK") && byte(2) == ZIP_THIRD && byte(3) == ZIP_FOURTH -> return MediaBodyKind.ZIP
        startsWith(4, "ftyp") -> return MediaBodyKind.VIDEO
        byte(0) == EBML_MARKER[0] && byte(1) == EBML_MARKER[1] && byte(2) == EBML_MARKER[2] && byte(3) == EBML_MARKER[3] -> return MediaBodyKind.VIDEO
    }
    var start = if (startsWith(0, UTF8_BOM)) UTF8_BOM.length else 0
    while (start < count && byte(start).toChar().isWhitespace()) start++
    if (start == count) return MediaBodyKind.TEXT
    val first = byte(start).toChar()
    return when {
        first == '{' || first == '[' -> MediaBodyKind.JSON
        first == '<' -> {
            val tag = String(bytes, start + 1, count - start - 1, Charsets.ISO_8859_1).lowercase()
            if (HTML_TAGS.any(tag::startsWith)) MediaBodyKind.HTML else MediaBodyKind.XML
        }
        (start until count).all { byte(it).let { value -> value == TAB || value == LINE_FEED || value == CARRIAGE_RETURN || value in PRINTABLE } } ->
            MediaBodyKind.TEXT
        else -> MediaBodyKind.UNKNOWN
    }
}

internal fun mediaTypeOf(contentType: String?): String? =
    contentType?.substringBefore(';')?.trim()?.lowercase()?.takeIf(MEDIA_TYPE::matches)

internal fun responseTypeOf(mediaType: String): MediaResponseType {
    val subtype = mediaType.substringAfter('/')
    return when {
        mediaType.startsWith("video/") || mediaType in STREAM_PLAYLISTS -> MediaResponseType.VIDEO
        subtype == "octet-stream" -> MediaResponseType.OCTET_STREAM
        mediaType == "text/html" || mediaType == "application/xhtml+xml" -> MediaResponseType.HTML
        mediaType == "application/json" || subtype.endsWith("+json") -> MediaResponseType.JSON
        mediaType.startsWith("text/") -> MediaResponseType.TEXT
        mediaType.startsWith("image/") -> MediaResponseType.IMAGE
        mediaType == "application/zip" -> MediaResponseType.ARCHIVE
        else -> MediaResponseType.OTHER
    }
}

private const val SNIFF_BYTES = 32
private const val BYTE_MASK = 0xFF
private const val JPEG_MARKER = 0xFF
private const val JPEG_SECOND = 0xD8
private const val PNG_MARKER = 0x89
private const val ZIP_THIRD = 0x03
private const val ZIP_FOURTH = 0x04
private const val TAB = 0x09
private const val LINE_FEED = 0x0A
private const val CARRIAGE_RETURN = 0x0D
private const val UTF8_BOM = "ï»¿"
private val PRINTABLE = 0x20..0x7E
private val EBML_MARKER = intArrayOf(0x1A, 0x45, 0xDF, 0xA3)
private val HTML_TAGS = listOf("!doctype html", "html", "head", "body", "!--", "script", "meta", "title", "style", "div", "center", "h1")
private val STREAM_PLAYLISTS = setOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "application/dash+xml")
private val MEDIA_TYPE = Regex("[a-z0-9.+-]{1,40}/[a-z0-9.+-]{1,40}")
