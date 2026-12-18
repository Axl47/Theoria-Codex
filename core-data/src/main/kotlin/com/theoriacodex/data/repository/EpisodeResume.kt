package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.sha256
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer

internal fun String.withoutQuery(): String = substringBefore('#').substringBefore('?')

internal fun directIdentity(url: String): String = "direct ${url.withoutQuery()}"

internal fun AudioTrack.identity(): String = playlist?.let { hlsIdentity("", null, listOf(it), firstFile = 1) } ?: directIdentity(url)

internal fun hlsIdentity(label: String, choice: HlsChoice?, playlists: List<HlsMedia>, firstFile: Int): String {
    val stripped = playlists.all { it.pathsTellSegmentsApart() }
    fun address(url: String) = if (stripped) url.withoutQuery() else url
    fun key(key: HlsKey?, sequence: Long?) = key?.let { listOf(address(it.url), it.iv ?: sequence) }
    val variant = choice?.variant?.let { listOf(it.bandwidth, it.resolution, it.codecs) }
    val segments = playlists.map { playlist ->
        val inits = HashMap<HlsInit, Int>()
        playlist.segments.map { segment ->
            val init = segment.init?.let { listOf(inits.getOrPut(it) { inits.size }, address(it.url), it.range, key(it.key, null)) }
            listOf(address(segment.url), segment.range, segment.durationUs, segment.discontinuity, init, key(segment.key, segment.sequence))
        }
    }
    return "hls ${listOf(label, variant, firstFile, segments).toString().toByteArray().sha256()}"
}

private fun HlsMedia.pathsTellSegmentsApart(): Boolean =
    segments.distinctBy { it.url to it.range }.size == segments.distinctBy { it.url.withoutQuery() to it.range }.size

internal fun keepsPartial(failure: Throwable): Boolean = when (failure) {
    is CancellationException, is TransitFailed, is TrackHeld, is TrackDropped -> true
    is HttpStatusException -> failure.expired || !failure.permanent
    else -> false
}

@Serializable
internal class ResumeNote(
    @SerialName("validator") val validator: String,
    @SerialName("total") val total: Long,
    @SerialName("origin") val origin: String,
) {
    fun write(media: File) = noteOf(media).writeText(DurableJson.encodeToString(serializer<ResumeNote>(), this))

    companion object {
        fun resume(media: File): Resume? {
            val note = runCatching { DurableJson.decodeFromString(serializer<ResumeNote>(), noteOf(media).readText()) }.getOrNull() ?: return null
            val offset = media.length().takeIf { it <= note.total }?.coerceAtMost(note.total - 1) ?: return null
            return Resume(offset, note.validator, note.total, note.origin).takeIf { offset > 0L }
        }

        fun of(opened: Opened): ResumeNote? {
            val validator = opened.validator ?: return null
            return opened.total?.let { ResumeNote(validator, it, addressOrigin(opened.url)) }
        }

        fun delete(media: File) = noteOf(media).delete()

        private fun noteOf(media: File) = File(media.parentFile, "${media.name}.resume")
    }
}
