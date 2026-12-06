package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.mediaFileExtension
import java.io.File
import java.math.BigInteger
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.ceil

const val HLS_MIME = "application/vnd.apple.mpegurl"
private const val INIT_MIME = "video/mp4"
private const val FMP4_SEGMENT_MIME = "video/iso.segment"
private const val TS_MIME = "video/mp2t"
private const val AAC_MIME = "audio/aac"
private const val AES_BLOCK = 16
private const val MICROS_PER_SECOND = 1_000_000.0

internal data class HlsChoice(val variant: HlsVariant?, val video: String, val audio: HlsRendition?)

internal fun chooseVariant(playlist: HlsMultivariant, dataSaver: Boolean): HlsChoice? {
    val variant = (if (dataSaver) playlist.variants.minByOrNull { it.bandwidth } else playlist.variants.maxByOrNull { it.bandwidth }) ?: return null
    val group = playlist.audio.filter { it.group == variant.audioGroup && variant.audioGroup != null }
    val separate = group.filter { it.url != null }
    val audio = separate.firstOrNull { it.default } ?: separate.firstOrNull()
    return HlsChoice(variant, variant.url, audio)
}

internal fun HlsMedia.downloadable(): Boolean = ended && !protected && segments.isNotEmpty()

internal sealed interface HlsFile {
    val mime: String

    data class Init(val init: HlsInit) : HlsFile {
        override val mime: String get() = INIT_MIME
    }

    data class Segment(val segment: HlsSegment) : HlsFile {
        override val mime: String get() = segmentMime(segment)
    }
}

internal class HlsLayout(val playlists: List<String>, val files: List<HlsFile>)

internal fun hlsLayout(choice: HlsChoice?, video: HlsMedia, audio: HlsMedia?): HlsLayout {
    val separate = audio != null && choice?.audio != null
    val first = if (separate) 3 else 1
    val files = mutableListOf<HlsFile>()
    val videoNames = mediaFiles(video, first, files)
    val audioNames = if (separate) mediaFiles(checkNotNull(audio), first, files) else null
    val videoText = localMediaPlaylist(video, videoNames)
    val playlists = if (separate) {
        listOf(localMultivariant(checkNotNull(choice), video = playlistName(1), audio = playlistName(2)), videoText, localMediaPlaylist(checkNotNull(audio), checkNotNull(audioNames)))
    } else {
        listOf(videoText)
    }
    return HlsLayout(playlists, files)
}

private class MediaNames(val segments: List<String>, val inits: Map<HlsInit, String>)

private fun mediaFiles(media: HlsMedia, base: Int, files: MutableList<HlsFile>): MediaNames {
    val inits = LinkedHashMap<HlsInit, String>()
    fun add(file: HlsFile): String {
        files += file
        return "${base + files.lastIndex}.${mediaFileExtension(file.mime, null)}"
    }
    val segments = media.segments.map { segment ->
        segment.init?.let { init -> inits.getOrPut(init) { add(HlsFile.Init(init)) } }
        add(HlsFile.Segment(segment))
    }
    return MediaNames(segments, inits)
}

private fun playlistName(index: Int) = "$index.${mediaFileExtension(HLS_MIME, null)}"

private fun segmentMime(segment: HlsSegment): String {
    if (segment.init != null) return FMP4_SEGMENT_MIME
    val path = segment.url.substringBefore('#').substringBefore('?').lowercase(Locale.ROOT)
    return if (path.endsWith(".aac")) AAC_MIME else TS_MIME
}

private fun localMediaPlaylist(media: HlsMedia, names: MediaNames): String = buildString {
    val target = ceil(media.segments.maxOf { it.durationUs } / MICROS_PER_SECOND).toLong().coerceAtLeast(1L)
    append("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:$target\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n")
    var previous: HlsSegment? = null
    media.segments.forEachIndexed { index, segment ->
        if (previous != null && segment.discontinuity != previous?.discontinuity) append("#EXT-X-DISCONTINUITY\n")
        val init = segment.init
        if (init != null && (previous == null || previous?.init != init)) append("#EXT-X-MAP:URI=\"${names.inits.getValue(init)}\"\n")
        append(String.format(Locale.ROOT, "#EXTINF:%.6f,\n", segment.durationUs / MICROS_PER_SECOND))
        append(names.segments[index]).append('\n')
        previous = segment
    }
    append("#EXT-X-ENDLIST\n")
}

private fun localMultivariant(choice: HlsChoice, video: String, audio: String): String = buildString {
    val variant = checkNotNull(choice.variant)
    val name = choice.audio?.name?.replace("\"", "")?.takeIf { it.isNotBlank() } ?: "Audio"
    append("#EXTM3U\n#EXT-X-VERSION:7\n")
    append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",NAME=\"$name\",DEFAULT=YES,AUTOSELECT=YES,URI=\"$audio\"\n")
    append("#EXT-X-STREAM-INF:BANDWIDTH=${variant.bandwidth.coerceAtLeast(1)}")
    variant.codecs?.replace("\"", "")?.takeIf { it.isNotBlank() }?.let { append(",CODECS=\"$it\"") }
    variant.resolution?.let { append(",RESOLUTION=$it") }
    append(",AUDIO=\"audio\"\n$video\n")
}

internal fun hlsIv(iv: String?, sequence: Long): ByteArray {
    val digits = iv?.trim()?.let { if (it.startsWith("0x", ignoreCase = true)) it.drop(2) else it }?.takeIf { it.isNotEmpty() }
    val value = digits?.let { BigInteger(it, 16) } ?: BigInteger.valueOf(sequence)
    val bytes = value.toByteArray().takeLast(AES_BLOCK)
    return ByteArray(AES_BLOCK - bytes.size) + bytes.toByteArray()
}

internal fun decryptAes128(input: File, output: File, key: ByteArray, iv: ByteArray) {
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }
    CipherInputStream(input.inputStream().buffered(), cipher).use { decrypted -> output.outputStream().use(decrypted::copyTo) }
}
