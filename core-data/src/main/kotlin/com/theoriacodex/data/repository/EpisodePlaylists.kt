package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.mediaFileExtension
import com.theoriacodex.domain.model.VideoQuality
import com.theoriacodex.domain.model.chooseVideoQuality
import com.theoriacodex.domain.model.uniqueLabels
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.ceil
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

const val HLS_MIME = "application/vnd.apple.mpegurl"
internal const val HLS_SUBTITLE_MIME = "application/x-hls-webvtt"
private const val INIT_MIME = "video/mp4"
private const val FMP4_SEGMENT_MIME = "video/iso.segment"
private const val TS_MIME = "video/mp2t"
private const val AAC_MIME = "audio/aac"
private const val AES_BLOCK = 16
private const val MICROS_PER_SECOND = 1_000_000.0

internal data class HlsChoice(val variant: HlsVariant?, val video: String, val audio: HlsRendition?, val subtitles: List<HlsRendition> = emptyList())

internal fun variantsToTry(playlist: HlsMultivariant, quality: VideoQuality, metered: Boolean, decodable: (String?) -> Boolean): List<HlsChoice> {
    val left = playlist.variants.filter { !it.audioOnly() && decodable(it.codecs) }.sortedBy { it.bandwidth }.toMutableList()
    val best = compareBy<HlsVariant>({ it.height ?: 0 }, { it.bandwidth })
    return generateSequence { chooseVideoQuality(left, quality, metered, HlsVariant::height, best)?.also(left::remove) }
        .map { variant ->
            val group = playlist.audio.filter { variant.audioGroup != null && it.group == variant.audioGroup }
            val subtitles = playlist.subtitles.filter { variant.subtitleGroup != null && it.group == variant.subtitleGroup }
            HlsChoice(variant, variant.url, (group.firstOrNull { it.default } ?: group.firstOrNull())?.takeIf { it.url != null }, subtitles)
        }
        .toList()
}

private fun HlsVariant.audioOnly(): Boolean =
    codecs?.split(',')?.map { it.trim().substringBefore('.').lowercase(Locale.ROOT) }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }?.all { it in AUDIO_CODECS } == true

private val AUDIO_CODECS = setOf("mp4a", "ac-3", "ec-3", "ac-4", "opus", "flac", "alac", "mp3", "vorbis", "dtsc", "dtse", "dtsh", "dtsl")

internal fun HlsMedia.downloadable(): Boolean = ended && !protected && !gaps && segments.isNotEmpty()

internal sealed interface HlsFile {
    val mime: String
    val url: String
    val range: LongRange?
    val key: HlsKey?
    val sequence: Long

    data class Init(val init: HlsInit) : HlsFile {
        override val mime: String get() = INIT_MIME
        override val url: String get() = init.url
        override val range: LongRange? get() = init.range
        override val key: HlsKey? get() = init.key
        override val sequence: Long get() = 0L
    }

    data class Segment(val segment: HlsSegment, val opening: HlsSegment?) : HlsFile {
        override val mime: String get() = segmentMime(segment)
        override val url: String get() = segment.url
        override val range: LongRange? get() = segment.range
        override val key: HlsKey? get() = segment.key
        override val sequence: Long get() = segment.sequence
    }
}

internal class HlsLayout(val playlists: List<String>, val files: List<HlsFile>, val audioStart: Int? = null, val subtitles: List<ByteArray> = emptyList()) {
    fun firstSegment(from: Int): Int = (from until files.size).first { files[it] is HlsFile.Segment }
}

internal fun hlsLayout(choice: HlsChoice?, video: HlsMedia, audio: HlsMedia?, subtitles: List<HlsSubtitles> = emptyList()): HlsLayout {
    if (audio == null && subtitles.isEmpty()) return mediaLayout(video, first = 0)
    val first = 1 + listOfNotNull(video, audio).size + subtitles.size
    val files = mutableListOf<HlsFile>()
    val videoText = localMediaPlaylist(video, mediaFiles(video, first, files))
    val audioStart = files.size.takeIf { audio != null }
    val audioText = audio?.let { localMediaPlaylist(it, mediaFiles(it, first, files)) }
    var next = first + files.size
    val subtitleTexts = subtitles.map { rendition ->
        localMediaPlaylist(rendition.playlist, MediaNames(rendition.segments.map { fileName(next++, HLS_SUBTITLE_MIME) }, emptyMap()))
    }
    val multivariant = localMultivariant(checkNotNull(choice), separateAudio = audio != null, subtitles)
    return HlsLayout(listOfNotNull(multivariant, videoText, audioText) + subtitleTexts, files, audioStart, subtitles.flatMap { it.segments })
}

internal fun mediaLayout(media: HlsMedia, first: Int): HlsLayout {
    val files = mutableListOf<HlsFile>()
    val names = mediaFiles(media, first + 1, files)
    return HlsLayout(listOf(localMediaPlaylist(media, names)), files)
}

private class MediaNames(val segments: List<String>, val inits: Map<HlsInit, String>)

private fun mediaFiles(media: HlsMedia, base: Int, files: MutableList<HlsFile>): MediaNames {
    val inits = LinkedHashMap<HlsInit, String>()
    fun add(file: HlsFile): String {
        files += file
        return fileName(base + files.lastIndex, file.mime)
    }
    var opening: HlsSegment? = null
    val segments = media.segments.map { segment ->
        segment.init?.let { init -> inits.getOrPut(init) { add(HlsFile.Init(init)) } }
        val earlier = opening?.takeIf { it.init == segment.init && it.discontinuity == segment.discontinuity }
        if (earlier == null) opening = segment
        add(HlsFile.Segment(segment, earlier))
    }
    return MediaNames(segments, inits)
}

private fun fileName(index: Int, mime: String) = "$index.${mediaFileExtension(mime, null)}"

private fun segmentMime(segment: HlsSegment): String {
    if (segment.init != null) return FMP4_SEGMENT_MIME
    val path = segment.url.substringBefore('#').substringBefore('?').lowercase(Locale.ROOT)
    return if (path.endsWith(".aac")) AAC_MIME else TS_MIME
}

private fun localMediaPlaylist(media: HlsMedia, names: MediaNames): String = buildString {
    val target = ceil(media.segments.maxOf { it.durationUs } / MICROS_PER_SECOND).toLong().coerceAtLeast(1L)
    append("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:$target\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n")
    media.segments.forEachIndexed { index, segment ->
        val previous = media.segments.getOrNull(index - 1)
        if (previous != null && segment.discontinuity != previous.discontinuity) append("#EXT-X-DISCONTINUITY\n")
        val init = segment.init
        if (init != null && previous?.init != init) append("#EXT-X-MAP:URI=\"${names.inits.getValue(init)}\"\n")
        append(String.format(Locale.ROOT, "#EXTINF:%.6f,\n", segment.durationUs / MICROS_PER_SECOND))
        append(names.segments[index]).append('\n')
    }
    append("#EXT-X-ENDLIST\n")
}

private fun localMultivariant(choice: HlsChoice, separateAudio: Boolean, subtitles: List<HlsSubtitles>): String = buildString {
    val variant = checkNotNull(choice.variant)
    var next = 1
    val video = fileName(next++, HLS_MIME)
    append("#EXTM3U\n#EXT-X-VERSION:7\n")
    if (separateAudio) {
        val name = choice.audio?.name.attribute().ifEmpty { "Audio" }
        append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",NAME=\"$name\",DEFAULT=YES,AUTOSELECT=YES,URI=\"${fileName(next++, HLS_MIME)}\"\n")
    }
    val renditions = subtitles.map { it.rendition }
    val names = uniqueLabels(renditions.map { it.name.attribute().ifEmpty { it.language.attribute() } }) { "Subtitles $it" }
    renditions.zip(names) { rendition, name ->
        val language = rendition.language.attribute().takeIf { it.isNotEmpty() }?.let { ",LANGUAGE=\"$it\"" }.orEmpty()
        append("#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"$name\"$language,DEFAULT=NO,AUTOSELECT=YES,URI=\"${fileName(next++, HLS_MIME)}\"\n")
    }
    append("#EXT-X-STREAM-INF:BANDWIDTH=${variant.bandwidth.coerceAtLeast(1)}")
    variant.codecs.attribute().takeIf { it.isNotEmpty() }?.let { append(",CODECS=\"$it\"") }
    variant.resolution?.let { append(",RESOLUTION=$it") }
    if (separateAudio) append(",AUDIO=\"audio\"")
    if (subtitles.isNotEmpty()) append(",SUBTITLES=\"subs\"")
    append("\n$video\n")
}

private fun String?.attribute(): String = orEmpty().filterNot { it == '"' || it.isISOControl() }.trim()

private val HEX_IV = Regex("[0-9A-Fa-f]{1,32}")

internal fun hlsIv(iv: String?, sequence: Long): ByteArray {
    val digits = iv?.trim()?.takeIf { it.isNotEmpty() }?.let { if (it.startsWith("0x", ignoreCase = true)) it.drop(2) else it }
    if (digits != null && !HEX_IV.matches(digits)) throw NotDownloadable()
    val value = digits?.let { BigInteger(it, 16) } ?: BigInteger.valueOf(sequence)
    val bytes = value.toByteArray().takeLast(AES_BLOCK)
    return ByteArray(AES_BLOCK - bytes.size) + bytes.toByteArray()
}

internal suspend fun decryptAes128(input: File, output: File, key: ByteArray, iv: ByteArray) {
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }
    try {
        CipherInputStream(input.inputStream().buffered(), cipher).use { decrypted ->
            output.outputStream().use { out ->
                val buffer = ByteArray(DECRYPT_BUFFER_BYTES)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = decrypted.read(buffer)
                    if (count < 0) break
                    out.write(buffer, 0, count)
                }
            }
        }
    } catch (failure: IOException) {
        if (failure.cause is GeneralSecurityException) throw NotDownloadable()
        throw failure
    }
}

private const val DECRYPT_BUFFER_BYTES = 64 * 1024
