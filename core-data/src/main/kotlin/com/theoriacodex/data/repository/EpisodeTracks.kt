package com.theoriacodex.data.repository

import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.playable
import com.theoriacodex.domain.model.uniqueLabels
import java.io.IOException
import kotlin.time.Duration
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

internal class SubtitleFile(val label: String, val mime: String, val bytes: ByteArray)

internal class HlsSubtitles(val rendition: HlsRendition, val playlist: HlsMedia, val segments: List<ByteArray>)

internal class AudioTrack(val label: String, val url: String, val playlist: HlsMedia?)

internal fun MediaStream.offeredAudio() = audioTracks.playable()

internal class EpisodeTracks(private val transport: SeriesTransport, private val retryDelay: Duration, private val reresolved: Boolean) {
    suspend fun subtitles(stream: MediaStream): List<SubtitleFile> {
        var total = 0L
        return stream.subtitles.filter { it.url.isNotBlank() }.mapNotNull { track ->
            kept("A subtitle") {
                val fetched = text(stream, track.url, EpisodeDownloads.SUBTITLE_MAX_BYTES)
                val mime = transport.subtitle(fetched.bytes, track.url, fetched.url) ?: throw NotDownloadable()
                total = within(total, fetched)
                SubtitleFile(track.label, mime, fetched.bytes)
            }
        }
    }

    suspend fun renditions(stream: MediaStream, offered: List<HlsRendition>, parent: FetchedText, beside: List<SubtitleFile>): List<HlsSubtitles> {
        var total = beside.sumOf { it.bytes.size.toLong() }
        return offered.filter { it.url != null }.take(MAX_RENDITIONS).mapNotNull { rendition ->
            kept("A subtitle") {
                val playlist = media(stream, checkNotNull(rendition.url), parent)
                if (!playlist.downloadable() || !playlist.plain()) throw NotDownloadable()
                var size = total
                val segments = playlist.segments.chunked(PARALLEL_SEGMENTS).flatMap { some ->
                    coroutineScope { some.map { async { text(stream, it.url, EpisodeDownloads.SUBTITLE_MAX_BYTES) } }.awaitAll() }.onEach { size = within(size, it) }
                }
                val readable = segments.all { transport.webvttSegment(it.bytes) } && segments.any { transport.subtitle(it.bytes) != null }
                if (!readable) throw NotDownloadable()
                total = size
                HlsSubtitles(rendition, playlist, segments.map { it.bytes })
            }
        }
    }

    suspend fun audio(stream: MediaStream): List<AudioTrack> {
        val offered = stream.offeredAudio()
        return offered.zip(uniqueLabels(offered.map { it.label }) { "Audio $it" }).mapNotNull { (track, label) ->
            kept(AUDIO_TRACK) { AudioTrack(label, track.url, audioPlaylist(stream, track.url)) }
        }
    }

    private suspend fun audioPlaylist(stream: MediaStream, url: String): HlsMedia? {
        val fetched = declaredPlaylist(stream, url) ?: return null
        val playlist = when (val parsed = transport.playlist(fetched.text, fetched.url)) {
            is HlsMedia -> parsed
            is HlsMultivariant -> media(stream, (parsed.variants.minByOrNull { it.bandwidth } ?: throw NotDownloadable()).url, fetched)
            null -> return null
        }
        return playlist.takeIf { it.downloadable() } ?: throw NotDownloadable()
    }

    suspend fun saving(track: AudioTrack, save: suspend () -> String): String = kept(AUDIO_TRACK, save) ?: throw TrackDropped(track)

    suspend fun declaredPlaylist(stream: MediaStream, url: String): FetchedText? = try {
        text(stream, url, EpisodeDownloads.PLAYLIST_MAX_BYTES).takeIf { transport.playlist(it.text, it.url) != null }
    } catch (_: BodyTooLarge) {
        null
    }

    suspend fun media(stream: MediaStream, url: String, parent: FetchedText): HlsMedia {
        val fetched = text(stream, url, EpisodeDownloads.PLAYLIST_MAX_BYTES)
        return transport.playlist(fetched.text, fetched.url, parent) as? HlsMedia ?: throw NotDownloadable()
    }

    suspend fun <T> retried(block: suspend () -> T): T = downloadAttempts(retryDelay, ::retryableDownloadFailure) { spaceChecked(transport, block) }

    private suspend fun text(stream: MediaStream, url: String, maxBytes: Int): FetchedText = retried { transport.text(url, stream.headers, maxBytes) }

    private suspend fun <T : Any> kept(track: String, fetch: suspend () -> T): T? = try {
        fetch()
    } catch (error: HttpStatusException) {
        when {
            error.expired && !reresolved -> throw error
            error.gone || error.permanent && !error.expired -> null
            else -> throw TrackHeld(error)
        }
    } catch (failure: TransitFailed) {
        throw TrackHeld(failure)
    } catch (_: NotDownloadable) {
        null
    } catch (_: BodyTooLarge) {
        Diagnostics.report("series", "$track was too large to save")
        null
    } catch (_: UnsupportedAddress) {
        Diagnostics.report("series", "$track has an address that can't be fetched")
        null
    }

    private fun within(total: Long, fetched: FetchedText): Long =
        (total + fetched.bytes.size).also { if (it > EpisodeDownloads.SUBTITLES_MAX_BYTES) throw BodyTooLarge(fetched.url) }

    private fun HlsMedia.plain(): Boolean = segments.none { it.range != null || it.key != null || it.init != null }

    private companion object {
        const val AUDIO_TRACK = "An audio track"
        const val MAX_RENDITIONS = 16
        const val PARALLEL_SEGMENTS = 3
    }
}

internal class TrackHeld(cause: IOException) : IOException("A track could not be fetched", cause)

internal class TrackDropped(val track: AudioTrack) : IOException("An audio track can't be saved")
