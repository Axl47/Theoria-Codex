package com.theoriacodex.extensionhost

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.MediaTrack
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.EntryMedia
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.Hoster.Companion.toHosterList
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import java.util.IdentityHashMap
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal class AniyomiStreams(
    private val source: AnimeSource,
    private val key: SourceKey,
    private val host: HostServices,
    private val calls: ExtensionCalls,
    internal val limits: Limits = Limits(),
) {
    private val http = source as? AnimeHttpSource
    private val hasServerList = declaresServerList(source.javaClass)

    data class Limits(val serverMs: Long = SERVER_LIMIT_MS, val listMs: Long = LIST_LIMIT_MS, val preferredHoldMs: Long = PREFERRED_HOLD_MS)

    suspend fun of(episode: SEpisode): EntryMedia.Streams = updates(episode).last()

    fun updates(episode: SEpisode): Flow<EntryMedia.Streams> = channelFlow {
        val servers = abandoning("the server list", limits.listMs) { servers(episode) } ?: throw noServerAnswered()
        val answers = Channel<Answer>(Channel.UNLIMITED)
        servers.forEachIndexed { index, server ->
            launch {
                val outcome = attempt {
                    abandoning(server.hosterName, limits.serverMs) {
                        videos(server) { place, video -> answers.trySend(Answer.Resolved(index, place, video)) }
                    }
                }
                answers.send(Answer.Settled(index, outcome))
            }
        }
        val board = Board(servers)
        var hold: Job? = null
        var sent: List<MediaStream>? = null
        while (!board.allSettled) {
            board.take(answers.receive())
            if (board.found.isNotEmpty() && !board.released && hold == null) hold = launch { delay(limits.preferredHoldMs); answers.send(Answer.HoldOver) }
            if (board.released) board.streams().takeIf { it != sent }?.let { send(EntryMedia.Streams(it)); sent = it }
        }
        hold?.cancel()
        if (board.found.isEmpty()) send(board.emptyAnswer())
    }

    private sealed interface Answer {
        data class Resolved(val server: Int, val place: Int, val video: Video?) : Answer
        data class Settled(val server: Int, val outcome: Result<Unit?>) : Answer
        data object HoldOver : Answer
    }

    private inner class Board(private val servers: List<Hoster>) {
        val found = sortedMapOf<Pair<Int, Int>, Video>(compareBy<Pair<Int, Int>> { it.first }.thenBy { it.second })
        private val failures = sortedMapOf<Int, Throwable>()
        private var holdOver = false
        private var cutOff = false
        private val answered = List(servers.size) { mutableSetOf<Int>() }
        private val closed = BooleanArray(servers.size)

        val allSettled get() = closed.all { it }

        val released: Boolean get() {
            val (server, place) = found.keys.firstOrNull() ?: return false
            return holdOver || allSettled || (0 until server).all { closed[it] } &&
                (closed[server] || (0 until place).all { it in answered[server] })
        }

        fun take(answer: Answer) {
            when (answer) {
                is Answer.Resolved -> answered(answer.server, answer.place, answer.video)
                is Answer.Settled -> settled(answer.server, answer.outcome.onFailure { failures[answer.server] = calls.failure(it) })
                Answer.HoldOver -> holdOver = true
            }
        }

        fun emptyAnswer(): EntryMedia.Streams {
            failures.values.toList().mostUseful()?.let { throw it }
            if (cutOff) throw noServerAnswered()
            return EntryMedia.Streams(emptyList())
        }

        private fun answered(server: Int, place: Int, video: Video?) {
            if (closed[server]) return
            answered[server] += place
            if (video != null) found[server to place] = video
        }

        private fun settled(server: Int, outcome: Result<Unit?>) {
            closed[server] = true
            if (outcome.isSuccess && outcome.getOrNull() == null) cutOff = true
        }

        suspend fun streams(): List<MediaStream> {
            val serverOf = IdentityHashMap<Video, Hoster>().apply { found.forEach { (key, video) -> put(video, servers[key.first]) } }
            val (videos, headers) = ordered(found.values.toList())
            return videos.sortedByDescending { it.preferred }.map { it.toStream(serverOf[it], headers) }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun servers(episode: SEpisode): List<Hoster> {
        val servers = if (hasServerList) {
            try {
                source.getHosterList(episode)
            } catch (_: AbstractMethodError) {
                null
            }
        } else {
            null
        } ?: source.getVideoList(episode).toHosterList()
        return http?.run { servers.sortHosters() } ?: servers
    }

    private suspend fun videos(server: Hoster, answered: (place: Int, Video?) -> Unit) = coroutineScope {
        val outcomes = (server.videoList ?: source.getVideoList(server)).mapIndexed { place, video -> async { attempt { finished(video) }.also { answered(place, it.getOrNull()) } } }.awaitAll()
        if (outcomes.none { it.getOrNull() != null }) outcomes.mapNotNull { it.exceptionOrNull() }.mostUseful()?.let { throw it }
    }


    private suspend fun finished(video: Video): Video? {
        val http = http ?: return video.takeIf { it.hasAddress() }
        val resolved = http.resolveVideo(video) ?: return null
        if (!resolved.hasAddress()) resolved.videoUrl = http.getVideoUrl(resolved)
        return resolved.takeIf { it.hasAddress() }
    }

    private fun Video.hasAddress() = videoUrl.isNotBlank() && videoUrl != "null"

    private suspend fun ordered(videos: List<Video>): Pair<List<Video>, Headers?> {
        val http = http ?: return videos to null
        return abandoning("ordering streams", limits.serverMs) { http.run { videos.sortVideos() } to http.headers } ?: (videos to null)
    }

    private fun Video.toStream(server: Hoster?, sourceHeaders: Headers?): MediaStream = MediaStream(
        url = videoUrl,
        label = label(server),
        mime = impliedMime(),
        headers = streamHeaders(headers?.takeIf { it.size > 0 } ?: sourceHeaders),
        subtitles = subtitleTracks.map(Track::toMediaTrack),
        audioTracks = audioTracks.map(Track::toMediaTrack),
    )

    private fun streamHeaders(own: Headers?): Map<String, String> =
        (own?.newBuilder() ?: Headers.Builder()).set(ExtensionImages.STREAM_SOURCE, key.id).build().toMap()

    private fun Video.label(server: Hoster?): String {
        val serverName = server?.hosterName?.takeIf { it.isNotBlank() && it != Hoster.NO_HOSTER_LIST && !videoTitle.contains(it, ignoreCase = true) }
        return listOfNotNull(videoTitle.trim().takeIf(String::isNotEmpty), serverName).joinToString(" · ")
    }

    private fun Video.impliedMime(): String? {
        val path = videoUrl.toHttpUrlOrNull()?.encodedPath.orEmpty().lowercase()
        return when {
            ".m3u8" in path -> HLS_MIME
            ".mpd" in path -> DASH_MIME
            FILE_EXTENSIONS.any { path.endsWith(it) } -> null
            HLS_NAME.containsMatchIn(videoTitle) -> HLS_MIME
            else -> null
        }
    }

    private suspend fun <T : Any> abandoning(what: String, limitMs: Long, block: suspend () -> T): T? =
        host.work.limited(host.detached, limitMs, limits.listMs, block = block)
            .also { if (it == null) host.log("${source.name}: $what took longer than $limitMs ms") }

    @Suppress("TooGenericExceptionCaught", "SuspendFunSwallowedCancellation")
    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (error: Throwable) {
        val failure = extensionFailure(error)
        Diagnostics.report("extensions", "${source.name} stream lookup failed", failure)
        Result.failure(failure)
    }

    private fun noServerAnswered() = SourceAdapterException(SourceFailureReason.NETWORK, "No server answered in time")

    companion object {
        const val SERVER_LIMIT_MS = 6_000L

        const val LIST_LIMIT_MS = 50_000L

        const val PREFERRED_HOLD_MS = 1_000L
        private const val HLS_MIME = "application/x-mpegURL"
        private const val DASH_MIME = "application/dash+xml"
        private val FILE_EXTENSIONS = listOf(".mp4", ".mkv", ".webm")
        private val HLS_NAME = Regex("""\b(hls|m3u8)\b""", RegexOption.IGNORE_CASE)
    }
}

private fun Track.toMediaTrack() = MediaTrack(url, lang)

internal fun declaresServerList(type: Class<*>): Boolean = try {
    generateSequence(type) { it.superclass }
        .takeWhile { it != Any::class.java && !it.name.startsWith(HOST_ANIME_PACKAGE) }
        .any { declared -> declared.declaredMethods.any { it.name in SERVER_LIST_STEPS } }
} catch (_: LinkageError) {
    true
}

private const val HOST_ANIME_PACKAGE = "eu.kanade.tachiyomi.animesource."
private val SERVER_LIST_STEPS = setOf("getHosterList", "hosterListParse", "hosterListSelector")
