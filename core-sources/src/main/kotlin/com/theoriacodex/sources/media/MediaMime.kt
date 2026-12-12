package com.theoriacodex.sources.media

private val IMAGE_MIME_BY_EXT = mapOf(
    "gif" to "image/gif",
    "png" to "image/png",
    "webp" to "image/webp",
    "jpg" to "image/jpeg",
    "jpeg" to "image/jpeg",
    "bmp" to "image/bmp",
    "heic" to "image/heic",
    "heif" to "image/heif",
    "avif" to "image/avif",
)

private val VIDEO_MIME_BY_EXT = mapOf(
    "mp4" to "video/mp4",
    "webm" to "video/webm",
    "mov" to "video/quicktime",
    "m4v" to "video/x-m4v",
    "m3u8" to "application/x-mpegURL",
    "mpd" to "application/dash+xml",
)

fun mimeFromFileExt(ext: String?): String? {
    val normalized = ext?.trim()?.lowercase()?.removePrefix(".") ?: return null
    return IMAGE_MIME_BY_EXT[normalized] ?: VIDEO_MIME_BY_EXT[normalized]
}

fun inferMimeFromUrl(url: String?): String? {
    val withoutQuery = url
        ?.substringBefore('?')
        ?.substringBefore('#')
        ?.trim()
        ?.takeIf(String::isNotEmpty)
        ?: return null
    val schemeEnd = withoutQuery.indexOf("://")
    val path = if (schemeEnd >= 0) {
        val pathStart = withoutQuery.indexOf('/', schemeEnd + 3)
        if (pathStart < 0) return null else withoutQuery.substring(pathStart)
    } else {
        withoutQuery
    }.trimEnd('/')
    if (path.isEmpty()) return null
    val segment = decodeUriSegment(path.substringAfterLast('/'))
    val ext = segment.substringAfterLast('.', "")
    if (ext.isBlank()) return null
    return mimeFromFileExt(ext)
}

private fun decodeUriSegment(segment: String): String {
    if ('%' !in segment) return segment
    val out = java.io.ByteArrayOutputStream(segment.length)
    var index = 0
    while (index < segment.length) {
        val ch = segment[index]
        if (ch == '%' && index + 2 < segment.length) {
            val hi = segment[index + 1].digitToIntOrNull(16)
            val lo = segment[index + 2].digitToIntOrNull(16)
            if (hi != null && lo != null) {
                out.write((hi shl 4) or lo)
                index += 3
                continue
            }
        }
        out.write(ch.toString().toByteArray(Charsets.UTF_8))
        index += 1
    }
    return out.toString(Charsets.UTF_8)
}
