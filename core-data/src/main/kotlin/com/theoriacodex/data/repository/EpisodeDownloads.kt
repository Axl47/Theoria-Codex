package com.theoriacodex.data.repository

import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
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
            this is NoSpaceLeft || this is SubtitleHeld || this is HttpStatusException && expired && !reresolved

        private fun Throwable.skipsStream(): Boolean = when (this) {
            is NotDownloadable, is BodyTooLarge, is UnsupportedAddress -> true
            is HttpStatusException -> permanent && (!expired || gone)
            else -> false
        }

        private suspend fun saveStream(stream: MediaStream) {
            if (stream.isHls()) {
                val playlist = declaredPlaylist(stream) ?: return saveProgressive(stream)
                return saveHls(stream, playlist)
            }
            try {
                saveProgressive(stream)
            } catch (playlist: TurnedOutPlaylist) {
                saveHls(stream, playlist.body)
            }
        }

        private suspend fun declaredPlaylist(stream: MediaStream): FetchedText? = try {
            retried { transport.text(stream.url, stream.headers, PLAYLIST_MAX_BYTES) }.takeIf { transport.playlist(it.text, it.url) != null }
        } catch (_: BodyTooLarge) {
            null
        }

        private suspend fun saveProgressive(stream: MediaStream) {
            val subtitles = subtitles(stream)
            val video = ImageRef(url = null, localPath = null, mime = null, label = stream.label)
            val tasks = IdentityHashMap<ImageRef, suspend (File) -> String>()
            tasks[video] = { file -> progressive(stream, file) }
            save(PartialSave(directIdentity(stream.url), ::keepsPartial, reuses = { false }), listOf(video), subtitles, tasks, parallel = 1)
        }

        private suspend fun progressive(stream: MediaStream, file: File): String {
            val fetched = retried {
                val resume = ResumeNote.resume(file)
                if (resume == null) startOver(file)
                transport.file(stream.url, stream.headers, file, resume = resume, onOpen = { opened(it, file) }) { done, total ->
                    progress.report(total?.takeIf { it > 0L }?.let { done.toFloat() / it })
                }
            }
            val found = transport.recognise(file)
            if (found == null && file.length() <= PLAYLIST_MAX_BYTES) {
                val body = FetchedText(fetched.url, file.readBytes())
                if (transport.playlist(body.text, body.url) != null) throw TurnedOutPlaylist(body)
            }
            return found.meets(Tracks(video = true, audio = stream.separateAudio())).mime.also { ResumeNote.delete(file) }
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
                is HlsMedia -> saveVariant(stream, null, parsed, null)
                is HlsMultivariant -> {
                    for (choice in variantsToTry(parsed, request.quality, request.metered, transport::decodable)) {
                        try {
                            return saveVariant(stream, choice, media(stream, choice.video, first), choice.audio?.url?.let { media(stream, it, first) })
                        } catch (_: NotDownloadable) {
                            progress = Progress(request.onProgress)
                        }
                    }
                    throw NotDownloadable()
                }
            }
        }

        private suspend fun saveVariant(stream: MediaStream, choice: HlsChoice?, video: HlsMedia, audio: HlsMedia?) {
            if (!video.downloadable() || audio?.downloadable() == false) throw NotDownloadable()
            val subtitles = subtitles(stream)
            val layout = hlsLayout(choice, video, audio)
            val playlists = layout.playlists.mapIndexed { index, _ ->
                ImageRef(url = null, localPath = null, mime = HLS_MIME, label = stream.label.takeIf { index == 0 })
            }
            val files = layout.files.map { ImageRef(url = null, localPath = null, mime = it.mime) }
            val tasks = IdentityHashMap<ImageRef, suspend (File) -> String>()
            playlists.forEachIndexed { index, ref -> tasks[ref] = { file -> file.writeText(layout.playlists[index]); HLS_MIME } }
            val checks = buildMap {
                put(layout.firstSegment(0), Tracks(video = true, audio = audio == null && stream.separateAudio()))
                layout.audioStart?.let { put(layout.firstSegment(it), Tracks(video = false, audio = true)) }
            }
            val keys = Keys(stream)
            val preceding = Preceding(stream, keys)
            val done = AtomicInteger()
            files.forEachIndexed { index, ref ->
                val part = layout.files[index]
                tasks[ref] = { file ->
                    when (part) {
                        is HlsFile.Init -> file.writeBytes(preceding.init(part.init, file))
                        is HlsFile.Segment -> {
                            fetch(stream, part, file, keys)
                            judged(part, file, preceding).meets(checks[index] ?: Tracks(video = false, audio = false))
                        }
                    }
                    progress.report(done.incrementAndGet().toFloat() / files.size)
                    part.mime
                }
            }
            val partial = PartialSave(hlsIdentity(stream.label, choice, listOfNotNull(video, audio)), ::keepsPartial, reuses = files.toSet()::contains) { reused ->
                done.set(reused)
                progress.report(reused.toFloat() / files.size)
            }
            save(partial, playlists + files, subtitles, tasks, parallel = PARALLEL_SEGMENTS)
        }

        private suspend fun judged(part: HlsFile.Segment, file: File, preceding: Preceding): MediaFile? {
            val init = part.segment.init?.let { preceding.init(it, file) }
            return transport.segment(file, init)
                ?: part.opening?.let { transport.segment(file, (init ?: ByteArray(0)) + preceding.opening(it, file)) }
        }

        private suspend fun media(stream: MediaStream, url: String, parent: FetchedText): HlsMedia {
            val text = retried { transport.text(url, stream.headers, PLAYLIST_MAX_BYTES) }
            return transport.playlist(text.text, text.url, parent) as? HlsMedia ?: throw NotDownloadable()
        }

        private suspend fun fetch(stream: MediaStream, part: HlsFile, file: File, keys: Keys) {
            val secret = part.key?.let { key -> keys.bytes(key.url) to hlsIv(key.iv, part.sequence) }
            retried {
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

        private suspend fun subtitles(stream: MediaStream): List<Subtitle> {
            var total = 0L
            val kept = mutableListOf<Subtitle>()
            for (track in stream.subtitles.filter { it.url.isNotBlank() }) {
                val fetched = subtitle(stream, track) ?: continue
                val mime = transport.subtitle(fetched.bytes, track.url, fetched.url) ?: continue
                if (total + fetched.bytes.size > SUBTITLES_MAX_BYTES) {
                    Diagnostics.report("series", "An episode's subtitles were too large to save in full")
                    break
                }
                total += fetched.bytes.size
                kept += Subtitle(track, mime, fetched.bytes)
            }
            return kept
        }

        private suspend fun subtitle(stream: MediaStream, track: MediaTrack): FetchedText? = try {
            retried { transport.text(track.url, stream.headers, SUBTITLE_MAX_BYTES) }
        } catch (error: HttpStatusException) {
            when {
                error.expired && !reresolved -> throw error
                error.gone || error.permanent && !error.expired -> null
                else -> throw SubtitleHeld(error)
            }
        } catch (_: BodyTooLarge) {
            Diagnostics.report("series", "A subtitle was too large to save")
            null
        } catch (_: UnsupportedAddress) {
            null
        } catch (failure: TransitFailed) {
            throw SubtitleHeld(failure)
        }

        private suspend fun save(
            partial: PartialSave,
            media: List<ImageRef>,
            subtitles: List<Subtitle>,
            tasks: IdentityHashMap<ImageRef, suspend (File) -> String>,
            parallel: Int,
        ) {
            val subtitleRefs = subtitles.map { subtitle ->
                ImageRef(url = null, localPath = null, mime = subtitle.mime, label = subtitle.track.label).also { ref ->
                    tasks[ref] = { file -> file.writeBytes(subtitle.bytes); subtitle.mime }
                }
            }
            val refs = media + subtitleRefs
            val post = request.post(refs)
            if (!store.manifestFits(post, refs, request.owner)) throw NotDownloadable()
            spaceChecked(transport) {
                store.save(post, refs, request.owner, parallel = parallel, partial = partial) { ref, file -> checkNotNull(tasks[ref]).invoke(file) }
            }
        }

        private suspend fun <T> retried(block: suspend () -> T): T = downloadAttempts(retryDelay, ::retryableDownloadFailure) { spaceChecked(transport, block) }

        private inner class Preceding(private val stream: MediaStream, private val keys: Keys) {
            private val lock = Mutex()
            private val parts = HashMap<HlsFile, ByteArray>()

            suspend fun init(init: HlsInit, beside: File): ByteArray = bytes(HlsFile.Init(init), beside) { fetched ->
                if (fetched.length() > INIT_MAX_BYTES) throw NotDownloadable()
                fetched.readBytes()
            }

            suspend fun opening(segment: HlsSegment, beside: File): ByteArray = bytes(HlsFile.Segment(segment, null), beside) { fetched ->
                fetched.inputStream().use { it.readNBytes(OPENING_BYTES) }
            }

            private suspend fun bytes(part: HlsFile, beside: File, kept: (File) -> ByteArray): ByteArray = lock.withLock {
                parts.getOrPut(part) {
                    val scratch = File(beside.parentFile, "${beside.name}.preceding")
                    try {
                        fetch(stream, part, scratch, keys)
                        kept(scratch)
                    } finally {
                        scratch.delete()
                    }
                }
            }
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

    private class Subtitle(val track: MediaTrack, val mime: String, val bytes: ByteArray)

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
    is NoSpaceLeft, is TransitFailed, is HttpStatusException, is ChapterUnavailable, is NotDownloadable, is BodyTooLarge, is UnsupportedAddress -> false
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
    is HttpStatusException -> !error.expired && !error.permanent
    is NoSpaceLeft, is NotDownloadable, is BodyTooLarge, is ChapterUnavailable, is UnsupportedAddress -> false
    else -> true
}

private fun MediaStream.isHls(): Boolean = baseMime() in HLS_MIMES || url.addressPath().endsWith(".m3u8")

private fun MediaStream.isDash(): Boolean = baseMime() == "application/dash+xml" || url.addressPath().endsWith(".mpd")

private fun MediaStream.baseMime(): String? = mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)

private fun MediaStream.separateAudio(): Boolean = audioTracks.any { it.url.isNotBlank() }

private val HLS_MIMES = setOf(HLS_MIME, "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl")

private fun String.addressPath(): String = withoutQuery().lowercase(Locale.ROOT)

fun offlineEntryMedia(media: List<ImageRef>): EntryMedia {
    val playable = media.firstOrNull()?.takeIf { it.isPlayableFile() } ?: return EntryMedia.Pages(media)
    val subtitles = media.filter { it.mime in SUBTITLE_MIMES }.mapNotNull { ref -> ref.localPath?.let { MediaTrack(it, ref.label.orEmpty()) } }
    val stream = MediaStream(url = checkNotNull(playable.localPath), label = playable.label.orEmpty(), mime = playable.mime, subtitles = subtitles)
    return EntryMedia.Streams(listOf(stream))
}

private fun ImageRef.isPlayableFile(): Boolean = !localPath.isNullOrBlank() && mime?.let { it.startsWith("video/") || it == HLS_MIME } == true
