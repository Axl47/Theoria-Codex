package com.theoriacodex.data.repository

import com.theoriacodex.domain.adapter.isRateLimitedSourceFailure
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.MediaTrack
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SUBTITLE_MIMES
import com.theoriacodex.domain.model.VideoQuality
import com.theoriacodex.domain.model.playable
import com.theoriacodex.domain.series.EntryMedia
import java.io.File
import java.io.IOException
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class EpisodeDownloads(
    private val store: OfflineMediaStore,
    private val transport: SeriesTransport,
    private val retryDelay: Duration,
) {
    class Request(
        val owner: String,
        val post: (List<ImageRef>) -> Post,
        val quality: VideoQuality,
        val metered: Boolean,
        val resolve: suspend () -> List<MediaStream>,
        val onProgress: suspend (Float?) -> Unit,
    )

    suspend fun save(request: Request, first: List<MediaStream>) {
        var streams = first
        var reresolved = false
        while (true) {
            try {
                return Attempt(request, reresolved).first(streams)
            } catch (error: HttpStatusException) {
                if (!error.expired || reresolved) throw error
            }
            reresolved = true
            streams = request.resolve()
        }
    }

    private inner class Attempt(private val request: Request, private val reresolved: Boolean) {
        private val tracks = EpisodeTracks(transport, retryDelay, reresolved)
        private var progress = Progress(request.onProgress)

        suspend fun first(streams: List<MediaStream>) {
            var held: Throwable? = null
            for (stream in streams.playable().filterNot { it.isDash() }) {
                val failure = runCatchingExceptionsPreservingCancellation { saveStream(stream) }.exceptionOrNull() ?: return
                when {
                    failure.endsAttempt() -> throw failure
                    failure.skipsStream() -> Unit
                    else -> held = held ?: failure
                }
                progress = Progress(request.onProgress)
            }
            throw held ?: ChapterUnavailable("This episode can't be downloaded")
        }

        private fun Throwable.endsAttempt(): Boolean =
            this is NoSpaceLeft || this is TrackHeld || this is HttpStatusException && expired && !reresolved

        private fun Throwable.skipsStream(): Boolean = when (this) {
            is NotDownloadable, is BodyTooLarge, is UnsupportedAddress -> true
            is HttpStatusException -> permanent && (!expired || gone)
            else -> false
        }

        private suspend fun saveStream(stream: MediaStream) {
            if (stream.isHls()) {
                val playlist = tracks.declaredPlaylist(stream, stream.url) ?: return saveProgressive(stream)
                return saveHls(stream, playlist)
            }
            try {
                saveProgressive(stream)
            } catch (playlist: TurnedOutPlaylist) {
                saveHls(stream, playlist.body)
            }
        }

        private suspend fun saveProgressive(stream: MediaStream) {
            val subtitles = tracks.subtitles(stream)
            withAudio(stream) { audio ->
                val pieces = Pieces()
                pieces.fetched(mime = null, label = stream.label) { file -> progressive(stream, file, Tracks(video = true, audio = stream.needsAudio(audio))) }
                save(pieces, directIdentity(stream.url), Parts(stream), audio, subtitles, parallel = 1)
            }
        }

        private suspend fun progressive(stream: MediaStream, file: File, wanted: Tracks): String {
            val fetched = direct(stream, stream.url, file) { done, total -> progress.report(total?.takeIf { it > 0L }?.let { done.toFloat() / it }) }
            val found = transport.recognise(file)
            if (found == null && file.length() <= PLAYLIST_MAX_BYTES) {
                val body = FetchedText(fetched.url, file.readBytes())
                if (transport.playlist(body.text, body.url) != null) throw TurnedOutPlaylist(body)
            }
            return found.meets(wanted).mime
        }

        private suspend fun direct(stream: MediaStream, url: String, file: File, onBytes: suspend (Long, Long?) -> Unit = { _, _ -> }): FetchedFile = tracks.retried {
            val resume = ResumeNote.resume(file)
            if (resume == null) startOver(file)
            transport.file(url, stream.headers, file, resume = resume, onOpen = { opened(it, file) }, onBytes = onBytes)
        }

        private fun opened(opened: Opened, file: File) {
            if (opened.resumedFrom == 0L) startOver(file)
            if (opened.total != null && opened.total - opened.resumedFrom + SPACE_MARGIN_BYTES > transport.freeBytes()) throw NoSpaceLeft()
            if (opened.resumedFrom == 0L) ResumeNote.of(opened)?.write(file)
        }

        private fun startOver(file: File) {
            file.delete()
            ResumeNote.delete(file)
        }

        private suspend fun saveHls(stream: MediaStream, first: FetchedText) {
            when (val parsed = transport.playlist(first.text, first.url) ?: throw NotDownloadable()) {
                is HlsMedia -> saveVariant(stream, null, parsed, null, first)
                is HlsMultivariant -> {
                    for (choice in variantsToTry(parsed, request.quality, request.metered, transport::decodable)) {
                        try {
                            val video = tracks.media(stream, choice.video, first)
                            return saveVariant(stream, choice, video, choice.audio?.url?.let { tracks.media(stream, it, first) }, first)
                        } catch (_: NotDownloadable) {
                            progress = Progress(request.onProgress)
                        }
                    }
                    throw NotDownloadable()
                }
            }
        }

        private suspend fun saveVariant(stream: MediaStream, choice: HlsChoice?, video: HlsMedia, audio: HlsMedia?, parent: FetchedText) {
            if (!video.downloadable() || audio?.downloadable() == false) throw NotDownloadable()
            val subtitles = tracks.subtitles(stream)
            val layout = hlsLayout(choice, video, audio, tracks.renditions(stream, choice?.subtitles.orEmpty(), parent, beside = subtitles))
            val identity = hlsIdentity(stream.label, choice, listOfNotNull(video, audio), firstFile = layout.playlists.size)
            withAudio(stream) { extra ->
                val pieces = Pieces()
                val parts = Parts(stream)
                layout.playlists.forEachIndexed { index, text -> pieces.written(HLS_MIME, text.encodeToByteArray(), stream.label.takeIf { index == 0 }) }
                val needsAudio = audio == null && stream.needsAudio(extra)
                val checks = buildMap {
                    put(layout.firstSegment(0), Tracks(video = true, audio = needsAudio))
                    layout.audioStart?.let { put(layout.firstSegment(it), AUDIO) }
                }
                layout.files.forEachIndexed { index, part ->
                    val wanted = checks[index] ?: ANY
                    pieces.fetched(part.mime, reused = !(needsAudio && wanted.video)) { file -> parts.write(part, wanted, file) }
                }
                layout.subtitles.forEach { pieces.written(HLS_SUBTITLE_MIME, it) }
                save(pieces, identity, parts, extra, subtitles, PARALLEL_SEGMENTS) { done, of -> progress.report(done.toFloat() / of) }
            }
        }

        private suspend fun withAudio(stream: MediaStream, save: suspend (List<AudioTrack>) -> Unit) {
            var audio = tracks.audio(stream)
            while (true) {
                try {
                    return save(audio)
                } catch (dropped: TrackDropped) {
                    audio = audio - dropped.track
                    progress = Progress(request.onProgress)
                }
            }
        }

        private fun MediaStream.needsAudio(saved: List<AudioTrack>): Boolean = saved.isEmpty() && offeredAudio().isNotEmpty()

        private fun Pieces.add(track: AudioTrack, parts: Parts) {
            if (track.playlist == null) {
                fetched(mime = null, label = track.label) { file ->
                    tracks.saving(track) {
                        direct(parts.stream, track.url, file)
                        transport.recognise(file).meets(AUDIO).mime
                    }
                }
                return
            }
            val layout = mediaLayout(track.playlist, first = refs.size)
            written(HLS_MIME, layout.playlists.single().encodeToByteArray(), track.label)
            val opening = layout.firstSegment(0)
            layout.files.forEachIndexed { index, part ->
                fetched(part.mime) { file -> tracks.saving(track) { parts.write(part, if (index == opening) AUDIO else ANY, file) } }
            }
        }

        private suspend fun save(
            pieces: Pieces,
            identity: String,
            parts: Parts,
            audio: List<AudioTrack>,
            subtitles: List<SubtitleFile>,
            parallel: Int,
            onFetched: suspend (done: Int, of: Int) -> Unit = { _, _ -> },
        ) {
            val tail = PartialTail(from = pieces.refs.size, identity = audio.joinToString("\n") { it.identity() })
            audio.forEach { pieces.add(it, parts) }
            subtitles.forEach { pieces.written(it.mime, it.bytes, it.label) }
            val post = request.post(pieces.refs)
            if (!store.manifestFits(post, pieces.refs, request.owner)) throw NotDownloadable()
            val done = AtomicInteger()
            val partial = PartialSave(identity, ::keepsPartial, pieces::reuses, tail) { reused ->
                done.set(reused)
                onFetched(reused, pieces.fetches)
            }
            spaceChecked(transport) {
                store.save(post, pieces.refs, request.owner, parallel = parallel, partial = partial) { ref, file ->
                    pieces.save(ref, file).also { if (pieces.fetches(ref)) onFetched(done.incrementAndGet(), pieces.fetches) }
                }
            }
        }

        private inner class Parts(val stream: MediaStream) {
            private val keys = Keys(stream)
            private val lock = Mutex()
            private val preceding = HashMap<HlsFile, ByteArray>()

            suspend fun write(part: HlsFile, wanted: Tracks, file: File): String {
                when (part) {
                    is HlsFile.Init -> file.writeBytes(init(part.init, file))
                    is HlsFile.Segment -> {
                        fetch(part, file)
                        judged(part, file).meets(wanted)
                    }
                }
                return part.mime
            }

            private suspend fun judged(part: HlsFile.Segment, file: File): MediaFile? {
                val init = part.segment.init?.let { init(it, file) }
                return transport.segment(file, init)
                    ?: part.opening?.let { transport.segment(file, (init ?: ByteArray(0)) + opening(it, file)) }
            }

            private suspend fun fetch(part: HlsFile, file: File) {
                val secret = part.key?.let { key -> keys.bytes(key.url) to hlsIv(key.iv, part.sequence) }
                tracks.retried {
                    file.delete()
                    if (secret == null) {
                        transport.file(part.url, stream.headers, file, part.range)
                    } else {
                        val raw = File(file.parentFile, "${file.name}.encrypted")
                        try {
                            transport.file(part.url, stream.headers, raw, part.range)
                            decryptAes128(raw, file, secret.first, secret.second)
                        } finally {
                            raw.delete()
                        }
                    }
                }
            }

            private suspend fun init(init: HlsInit, beside: File): ByteArray = bytes(HlsFile.Init(init), beside) { fetched ->
                if (fetched.length() > INIT_MAX_BYTES) throw NotDownloadable()
                fetched.readBytes()
            }

            private suspend fun opening(segment: HlsSegment, beside: File): ByteArray = bytes(HlsFile.Segment(segment, null), beside) { fetched ->
                fetched.inputStream().use { it.readNBytes(OPENING_BYTES) }
            }

            private suspend fun bytes(part: HlsFile, beside: File, kept: (File) -> ByteArray): ByteArray = lock.withLock {
                preceding.getOrPut(part) {
                    val scratch = File(beside.parentFile, "${beside.name}.preceding")
                    try {
                        fetch(part, scratch)
                        kept(scratch)
                    } finally {
                        scratch.delete()
                    }
                }
            }
        }
    }

    private class Pieces {
        private class Piece(val fetched: Boolean, val reused: Boolean, val save: suspend (File) -> String)

        private val pieces = IdentityHashMap<ImageRef, Piece>()
        val refs = mutableListOf<ImageRef>()
        val fetches: Int get() = pieces.values.count { it.fetched }

        fun fetched(mime: String?, label: String? = null, reused: Boolean = true, save: suspend (File) -> String) = add(mime, label, Piece(fetched = true, reused, save))

        fun written(mime: String, bytes: ByteArray, label: String? = null) = add(mime, label, Piece(fetched = false, reused = false) { file -> file.writeBytes(bytes); mime })

        fun fetches(ref: ImageRef): Boolean = pieces.getValue(ref).fetched

        fun reuses(ref: ImageRef): Boolean = pieces.getValue(ref).reused

        suspend fun save(ref: ImageRef, file: File): String = pieces.getValue(ref).save(file)

        private fun add(mime: String?, label: String?, piece: Piece) {
            val ref = ImageRef(url = null, localPath = null, mime = mime, label = label)
            refs += ref
            pieces[ref] = piece
        }
    }

    private inner class Keys(private val stream: MediaStream) {
        private val lock = Mutex()
        private val keys = HashMap<String, ByteArray>()

        suspend fun bytes(url: String): ByteArray = lock.withLock {
            keys[url] ?: downloadAttempts(retryDelay, ::retryableDownloadFailure) { transport.text(url, stream.headers, KEY_MAX_BYTES) }.bytes
                .also { if (it.size != AES_KEY_BYTES) throw NotDownloadable() }
                .also { keys[url] = it }
        }
    }

    private class Progress(private val onProgress: suspend (Float?) -> Unit) {
        private val lock = Mutex()
        private var started = false
        private var reported: Float? = null

        suspend fun report(fraction: Float?) = lock.withLock {
            val last = reported
            if (started && fraction == null && last == null) return@withLock
            if (started && fraction != null && last != null && fraction - last < PROGRESS_STEP && fraction < 1f) return@withLock
            started = true
            reported = fraction
            onProgress(fraction)
        }
    }

    private class Tracks(val video: Boolean, val audio: Boolean)

    private fun MediaFile?.meets(wanted: Tracks): MediaFile = this?.takeIf { (!wanted.video || it.video) && (!wanted.audio || it.audio) } ?: throw NotDownloadable()

    private class TurnedOutPlaylist(val body: FetchedText) : IOException("The stream is a playlist")

    companion object {
        const val SPACE_MARGIN_BYTES = 64L * 1024 * 1024
        const val SUBTITLE_MAX_BYTES = 2 * 1024 * 1024
        const val SUBTITLES_MAX_BYTES = 8L * 1024 * 1024
        const val PLAYLIST_MAX_BYTES = 4 * 1024 * 1024
        private const val KEY_MAX_BYTES = 64
        private const val AES_KEY_BYTES = 16
        private const val INIT_MAX_BYTES = 1024 * 1024
        private const val TS_PACKET_BYTES = 188
        private const val OPENING_BYTES = 5_000 * TS_PACKET_BYTES
        private const val PARALLEL_SEGMENTS = 3
        private const val PROGRESS_STEP = 0.01f
        private val AUDIO = Tracks(video = false, audio = true)
        private val ANY = Tracks(video = false, audio = false)
    }
}

internal class NotDownloadable : IOException("This stream can't be downloaded")

internal fun requireSpace(transport: SeriesTransport) {
    if (transport.freeBytes() < EpisodeDownloads.SPACE_MARGIN_BYTES) throw NoSpaceLeft()
}

internal suspend fun <T> spaceChecked(transport: SeriesTransport, block: suspend () -> T): T {
    requireSpace(transport)
    return try {
        block()
    } catch (error: IOException) {
        if (error.mayBeFullDisk() && transport.freeBytes() < EpisodeDownloads.SPACE_MARGIN_BYTES) throw NoSpaceLeft() else throw error
    }
}

private fun IOException.mayBeFullDisk(): Boolean = when (this) {
    is NoSpaceLeft, is TransitFailed, is HttpStatusException, is ChapterUnavailable, is NotDownloadable, is BodyTooLarge, is UnsupportedAddress, is TrackHeld, is TrackDropped -> false
    else -> true
}

internal suspend fun <T> downloadAttempts(retryDelay: Duration, retryable: (Throwable) -> Boolean, block: suspend () -> T): T {
    repeat(DOWNLOAD_ATTEMPTS - 1) { attempt ->
        runCatchingExceptionsPreservingCancellation { return block() }.onFailure { error -> if (!retryable(error)) throw error }
        delay(retryDelay * (attempt + 1))
    }
    return block()
}

internal const val DOWNLOAD_ATTEMPTS = 3

internal fun retryableDownloadFailure(error: Throwable): Boolean = when (error) {
    is HttpStatusException -> !error.expired && !error.permanent && !error.waitsOutRateLimit()
    is NoSpaceLeft, is NotDownloadable, is BodyTooLarge, is ChapterUnavailable, is UnsupportedAddress -> false
    else -> !error.waitsOutRateLimit()
}

private fun MediaStream.isHls(): Boolean = baseMime() in HLS_MIMES || url.addressPath().endsWith(".m3u8")

private fun MediaStream.isDash(): Boolean = baseMime() == "application/dash+xml" || url.addressPath().endsWith(".mpd")

private fun MediaStream.baseMime(): String? = mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)

private val HLS_MIMES = setOf(HLS_MIME, "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl")

private fun String.addressPath(): String = withoutQuery().lowercase(Locale.ROOT)

fun offlineEntryMedia(media: List<ImageRef>): EntryMedia {
    val playable = media.firstOrNull()?.takeIf { it.isPlayableFile() } ?: return EntryMedia.Pages(media)
    val (subtitles, others) = media.drop(1).partition { it.mime in SUBTITLE_MIMES }
    val stream = MediaStream(
        url = checkNotNull(playable.localPath),
        label = playable.label.orEmpty(),
        mime = playable.mime,
        subtitles = subtitles.mapNotNull { it.localTrack() },
        audioTracks = others.filter { !it.label.isNullOrBlank() }.mapNotNull { it.localTrack() },
    )
    return EntryMedia.Streams(listOf(stream))
}

private fun ImageRef.localTrack(): MediaTrack? = localPath?.let { MediaTrack(it, label.orEmpty()) }

private fun ImageRef.isPlayableFile(): Boolean = !localPath.isNullOrBlank() && mime?.let { it.startsWith("video/") || it == HLS_MIME } == true

internal fun Throwable.waitsOutRateLimit(): Boolean =
    generateSequence(this) { it.cause }.any { it is HttpStatusException && it.rateLimited || it.isRateLimitedSourceFailure }
