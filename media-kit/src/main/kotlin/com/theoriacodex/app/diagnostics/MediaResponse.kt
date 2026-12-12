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
    private val capturing: () -> Boolean,
    private val onTransfer: ((DataSource, DataSpec, Boolean) -> () -> Unit)? = null,
    private val onResponse: (MediaResponse) -> Unit,
) : DataSource {
    private var prefix: ByteArray? = null
    private var seen = 0
    private var head = MediaResponse()
    private var delivery: (() -> Unit)? = null
    private var buffered = false
    private val heads = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            val transport = source as? MediaTransport
            delivery = onTransfer?.invoke(source, dataSpec, isNetwork)
            buffered = false
            if (prefix != null && dataSpec.position == 0L && transport != null && (isNetwork || transport.joinedInFlight)) {
                head = MediaResponse(transport.responseStatus, mediaTypeOf(transport.responseContentType))
            }
        }

        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (bytesTransferred > 0) buffered = true
        }

        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            if (!buffered) delivery = null
        }
    }

    init {
        upstream.addTransferListener(heads)
    }

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        prefix = if (dataSpec.position == 0L && capturing()) ByteArray(SNIFF_BYTES) else null
        seen = 0
        delivery = null
        head = MediaResponse()
        return upstream.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = upstream.read(buffer, offset, length)
        if (read > 0) {
            delivery?.invoke()
            delivery = null
        }
        val bytes = prefix ?: return read
        if (read == C.RESULT_END_OF_INPUT) {
            finishPrefix(bytes)
        } else if (read > 0) {
            val take = minOf(read, SNIFF_BYTES - seen)
            System.arraycopy(buffer, offset, bytes, seen, take)
            seen += take
            if (seen == SNIFF_BYTES) finishPrefix(bytes)
        }
        return read
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        prefix?.takeIf { seen > 0 }?.let(::finishPrefix)
        prefix = null
        upstream.close()
    }

    private fun finishPrefix(bytes: ByteArray) {
        prefix = null
        onResponse(head.copy(body = bodyKindOf(bytes, seen)))
    }
}

internal fun bodyKindOf(bytes: ByteArray, count: Int): MediaBodyKind =
    if (count == 0) MediaBodyKind.EMPTY else magicKindOf(bytes, count) ?: textKindOf(bytes, count)

private fun magicKindOf(bytes: ByteArray, count: Int): MediaBodyKind? = MAGICS.firstOrNull { magic ->
    magic.parts.all { (offset, signature) ->
        signature.indices.all { offset + it < count && (bytes[offset + it].toInt() and BYTE_MASK) == signature[it] }
    }
}?.kind

private fun textKindOf(bytes: ByteArray, count: Int): MediaBodyKind {
    val text = String(bytes, 0, count, Charsets.ISO_8859_1).removePrefix(UTF8_BOM).trimStart()
    return when {
        text.isEmpty() -> MediaBodyKind.TEXT
        text.startsWith('{') || text.startsWith('[') -> MediaBodyKind.JSON
        text.startsWith('<') -> text.drop(1).lowercase().let { tag ->
            if (HTML_TAGS.any(tag::startsWith)) MediaBodyKind.HTML else MediaBodyKind.XML
        }
        text.all { it.code in PRINTABLE || it in WHITESPACE } -> MediaBodyKind.TEXT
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

private class Magic(val kind: MediaBodyKind, vararg val parts: Pair<Int, IntArray>)

private fun signature(text: String) = text.map(Char::code).toIntArray()

private const val SNIFF_BYTES = 32
private const val BYTE_MASK = 0xFF
private const val UTF8_BOM = "ï»¿"
private val PRINTABLE = 0x20..0x7E
private val WHITESPACE = setOf('\t', '\n', '\r')
private val MAGICS = listOf(
    Magic(MediaBodyKind.GIF, 0 to signature("GIF8")),
    Magic(MediaBodyKind.JPEG, 0 to intArrayOf(0xFF, 0xD8, 0xFF)),
    Magic(MediaBodyKind.PNG, 0 to intArrayOf(0x89) + signature("PNG")),
    Magic(MediaBodyKind.WEBP, 0 to signature("RIFF"), 8 to signature("WEBP")),
    Magic(MediaBodyKind.ZIP, 0 to signature("PK") + intArrayOf(0x03, 0x04)),
    Magic(MediaBodyKind.VIDEO, 4 to signature("ftyp")),
    Magic(MediaBodyKind.VIDEO, 0 to intArrayOf(0x1A, 0x45, 0xDF, 0xA3)),
)
private val HTML_TAGS = listOf("!doctype html", "html", "head", "body", "!--", "script", "meta", "title", "style", "div", "center", "h1")
private val STREAM_PLAYLISTS = setOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "application/dash+xml")
private val MEDIA_TYPE = Regex("[a-z0-9.+-]{1,40}/[a-z0-9.+-]{1,40}")
