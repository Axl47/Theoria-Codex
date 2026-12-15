package com.theoriacodex.data.storage

import com.theoriacodex.domain.model.SSA_MIME
import com.theoriacodex.domain.model.SUBRIP_MIME
import com.theoriacodex.domain.model.TTML_MIME
import com.theoriacodex.domain.model.VTT_MIME

private val EXTENSIONS = mapOf(
    "image/ugoira" to "zip",
    "image/jpeg" to "jpg",
    "image/png" to "png",
    "image/webp" to "webp",
    "image/gif" to "gif",
    "image/avif" to "avif",
    "image/heic" to "heic",
    "image/heif" to "heif",
    "image/bmp" to "bmp",
    "video/mp4" to "mp4",
    "video/webm" to "webm",
    "video/x-matroska" to "mkv",
    "video/mp2t" to "ts",
    "video/iso.segment" to "m4s",
    "audio/aac" to "aac",
    "audio/mp4" to "m4a",
    "audio/mpeg" to "mp3",
    "audio/webm" to "webm",
    "audio/ogg" to "ogg",
    "application/x-hls-webvtt" to "vtt",
    "application/vnd.apple.mpegurl" to "m3u8",
    "application/x-mpegurl" to "m3u8",
    VTT_MIME to "vtt",
    SUBRIP_MIME to "srt",
    SSA_MIME to "ass",
    TTML_MIME to "ttml",
)

private val ADDRESS_EXTENSION = Regex("[A-Za-z0-9]{1,8}")

fun mediaFileExtension(mime: String?, url: String?): String =
    EXTENSIONS[mime?.substringBefore(';')?.trim()?.lowercase()]
        ?: url?.substringBefore('#')?.substringBefore('?')?.substringAfterLast('/')?.substringAfterLast('.', "")
            ?.takeIf { it.matches(ADDRESS_EXTENSION) }
        ?: "bin"
