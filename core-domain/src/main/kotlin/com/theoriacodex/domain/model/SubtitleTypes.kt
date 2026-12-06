package com.theoriacodex.domain.model

import java.util.Locale

const val VTT_MIME = "text/vtt"
const val SUBRIP_MIME = "application/x-subrip"
const val SSA_MIME = "text/x-ssa"
const val TTML_MIME = "application/ttml+xml"

val SUBTITLE_MIMES = setOf(VTT_MIME, SUBRIP_MIME, SSA_MIME, TTML_MIME)

private const val SUBTITLE_SNIFF_BYTES = 4096
private val TTML_ROOT = Regex("""^(?:<\?.*?\?>|<!--.*?-->|\s)*<(\w+:)?tt[\s>/]""", RegexOption.DOT_MATCHES_ALL)
private val JSON_ARRAY = Regex("""^\[\s*[\[{"\]]""")
private val SRT_FIRST_CUE = Regex("""^\d+[ \t]*\R\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}[ \t]*-->""")

fun subtitleMimeType(location: String): String? =
    when (location.substringBefore('#').substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "vtt", "webvtt" -> VTT_MIME
        "srt" -> SUBRIP_MIME
        "ass", "ssa" -> SSA_MIME
        "ttml", "dfxp", "xml" -> TTML_MIME
        else -> null
    }

fun sniffedSubtitleMimeType(data: ByteArray, length: Int = data.size): String? = sniffedFromHead(subtitleHead(data, length))

private fun sniffedFromHead(head: String): String? =
    when {
        head.startsWith("WEBVTT") -> VTT_MIME
        head.startsWith("[Script Info]", ignoreCase = true) -> SSA_MIME
        TTML_ROOT.containsMatchIn(head) -> TTML_MIME
        SRT_FIRST_CUE.containsMatchIn(head) -> SUBRIP_MIME
        else -> null
    }

fun downloadedSubtitleMimeType(data: ByteArray, vararg locations: String): String? {
    val head = subtitleHead(data, data.size)
    if (head.isEmpty() || head.startsWith("{") || JSON_ARRAY.containsMatchIn(head)) return null
    return sniffedFromHead(head) ?: locations.takeUnless { head.startsWith("<") }?.firstNotNullOfOrNull(::subtitleMimeType)
}

private fun subtitleHead(data: ByteArray, length: Int): String {
    val size = minOf(length, data.size, SUBTITLE_SNIFF_BYTES)
    val charset = when {
        size >= 2 && data[0] == 0xFE.toByte() && data[1] == 0xFF.toByte() -> Charsets.UTF_16BE
        size >= 2 && data[0] == 0xFF.toByte() && data[1] == 0xFE.toByte() -> Charsets.UTF_16LE
        else -> Charsets.UTF_8
    }
    return String(data, 0, size, charset).removePrefix("\uFEFF").trimStart()
}
