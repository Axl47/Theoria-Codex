@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.media

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UriUtil
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import com.theoriacodex.data.repository.BodyTooLarge
import com.theoriacodex.data.repository.ChapterUnavailable
import com.theoriacodex.data.repository.FetchedFile
import com.theoriacodex.data.repository.FetchedText
import com.theoriacodex.data.repository.FileTracks
import com.theoriacodex.data.repository.HlsInit
import com.theoriacodex.data.repository.HlsKey
import com.theoriacodex.data.repository.HlsMedia
import com.theoriacodex.data.repository.HlsMultivariant
import com.theoriacodex.data.repository.HlsPlaylist
import com.theoriacodex.data.repository.HlsRendition
import com.theoriacodex.data.repository.HlsSegment
import com.theoriacodex.data.repository.HlsVariant
import com.theoriacodex.data.repository.HttpStatusException
import com.theoriacodex.data.repository.SeriesTransport
import com.theoriacodex.data.repository.TransitFailed
import com.theoriacodex.data.repository.UnsupportedAddress
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

class SeriesHttpTransport(private val client: OkHttpClient, private val storage: File) : SeriesTransport {
    override suspend fun page(url: String, into: File): String {
        try {
            file(url, emptyMap(), into, null) { done, total ->
                if (maxOf(done, total ?: 0L) > MAX_OFFLINE_MEDIA_BYTES) throw ChapterUnavailable("A page is too large")
            }
        } catch (error: HttpStatusException) {
            if (error.gone) throw ChapterUnavailable("A page is gone")
            throw error
        } catch (_: UnsupportedAddress) {
            throw ChapterUnavailable("A page can't be fetched")
        }
        return decodableImageType(into) ?: throw ChapterUnavailable("A page is not an image")
    }

    override suspend fun file(
        url: String,
        headers: Map<String, String>,
        into: File,
        range: LongRange?,
        onBytes: suspend (done: Long, total: Long?) -> Unit,
    ): FetchedFile = withContext(Dispatchers.IO) {
        val request = request(url, headers).newBuilder()
            .apply { range?.let { header("Range", "bytes=${it.first}-${it.last}") } }
            .build()
        transit(request) { response ->
            if (!response.isSuccessful) throw HttpStatusException(response.code, url)
            val window = window(response, range)
            own { onBytes(0L, window.total) }
            val written = copy(response.body.byteStream(), into, window, onBytes)
            if (written == 0L || window.total != null && written != window.total) throw IOException("The download was incomplete")
            FetchedFile(response.request.url.toString())
        }
    }

    override suspend fun text(url: String, headers: Map<String, String>, maxBytes: Int): FetchedText = withContext(Dispatchers.IO) {
        transit(request(url, headers)) { response ->
            if (!response.isSuccessful) throw HttpStatusException(response.code, url)
            val total = window(response, null).total
            if ((total ?: 0L) > maxBytes) throw BodyTooLarge(url)
            val bytes = response.body.byteStream().use { it.readNBytes(maxBytes + 1) }
            if (bytes.size > maxBytes) throw BodyTooLarge(url)
            if (total != null && bytes.size.toLong() != total) throw IOException("The download was incomplete")
            FetchedText(response.request.url.toString(), bytes)
        }
    }

    override fun playlist(text: String, baseUrl: String): HlsPlaylist? {
        val parsed = try {
            HlsPlaylistParser().parse(Uri.parse(baseUrl), text.byteInputStream())
        } catch (_: ParserException) {
            return null
        }
        return when (parsed) {
            is HlsMultivariantPlaylist -> parsed.toModel(text)
            is HlsMediaPlaylist -> parsed.toModel(unsupportedKeys = KEY_LINE.findAll(text).any { !it.value.supportedKey() })
            else -> null
        }
    }

    override fun tracks(file: File): FileTracks? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.path)
            val mimes = (0 until extractor.trackCount).mapNotNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
            FileTracks(video = mimes.any { it.startsWith("video/") }, audio = mimes.any { it.startsWith("audio/") })
        } catch (_: IOException) {
            null
        } finally {
            extractor.release()
        }
    }

    override fun freeBytes(): Long = storage.apply { mkdirs() }.usableSpace

    private suspend fun copy(body: InputStream, into: File, window: Window, onBytes: suspend (Long, Long?) -> Unit): Long {
        val written = body.use { input ->
            if (window.skip > 0L) input.skipNBytes(window.skip)
            val output = own { FileOutputStream(into) }
            try {
                pump(input, output, window.total, onBytes).also { own { output.fd.sync() } }
            } finally {
                own { output.close() }
            }.also { if (window.exact && window.total != null && input.read() != -1) throw IOException("The server sent more than it declared") }
        }
        own { onBytes(written, window.total) }
        return written
    }

    private suspend fun pump(input: InputStream, output: FileOutputStream, total: Long?, onBytes: suspend (Long, Long?) -> Unit): Long {
        var written = 0L
        var reported = 0L
        val buffer = ByteArray(BUFFER_BYTES)
        while (true) {
            currentCoroutineContext().ensureActive()
            val limit = total?.let { minOf(buffer.size.toLong(), it - written).toInt() } ?: buffer.size
            val count = input.read(buffer, 0, limit)
            if (count <= 0) break
            own { output.write(buffer, 0, count) }
            written += count
            if (written - reported >= REPORT_BYTES) {
                reported = written
                own { onBytes(written, total) }
            }
        }
        return written
    }

    private suspend fun <T> transit(request: Request, block: suspend CoroutineScope.(Response) -> T): T = try {
        client.withResponse(request, block)
    } catch (own: OwnFailure) {
        throw own.failure
    } catch (status: HttpStatusException) {
        throw status
    } catch (large: BodyTooLarge) {
        throw large
    } catch (failure: IOException) {
        throw TransitFailed(failure)
    }

    private fun request(url: String, headers: Map<String, String>): Request = try {
        mediaRequest(url, headers.filterKeys { !it.equals("Range", ignoreCase = true) })
    } catch (_: IllegalArgumentException) {
        throw UnsupportedAddress(url)
    }

    private inline fun <T> own(block: () -> T): T = try {
        block()
    } catch (failure: IOException) {
        throw OwnFailure(failure)
    }

    private class OwnFailure(val failure: IOException) : IOException(failure)

    private fun window(response: Response, range: LongRange?): Window {
        val partial = response.code == HTTP_PARTIAL
        val answered = if (partial) contentRange(response) else null
        if (range == null) {
            if (!partial) return Window(skip = 0L, total = response.body.contentLength().takeIf { it >= 0L })
            if (answered?.first != 0L || answered.last + 1 != answered.size) throw IOException("The server answered part of the file")
            return Window(skip = 0L, total = answered.size)
        }
        val length = range.last - range.first + 1
        if (!partial) return Window(skip = range.first, total = length, exact = false)
        if (answered?.first != range.first || answered.last != range.last) throw IOException("The server answered a different byte range")
        return Window(skip = 0L, total = length)
    }

    private fun contentRange(response: Response): ContentRange? {
        val match = CONTENT_RANGE.matchEntire(response.header("Content-Range")?.trim().orEmpty()) ?: return null
        val (first, last, size) = match.destructured
        return ContentRange(first.toLongOrNull() ?: return null, last.toLongOrNull() ?: return null, size.toLongOrNull())
    }

    private class ContentRange(val first: Long, val last: Long, val size: Long?)

    private class Window(val skip: Long, val total: Long?, val exact: Boolean = true)

    private companion object {
        const val HTTP_PARTIAL = 206
        const val BUFFER_BYTES = 64 * 1024
        const val REPORT_BYTES = 512L * 1024
    }
}

private val KEY_LINE = Regex("""#EXT-X-KEY:[^\r\n]*""")
private val KEY_METHOD = Regex("""METHOD=([A-Za-z0-9-]+)""")
private val KEY_FORMAT = Regex("""KEYFORMAT="([^"]*)"""")
private val MEDIA_LINE = Regex("""#EXT-X-MEDIA:[^\r\n]*""")
private val ATTRIBUTE = Regex("""([A-Z0-9-]+)=("[^"]*"|[^,]*)""")
private val CONTENT_RANGE = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""")

private fun String.supportedKey(): Boolean = when (KEY_METHOD.find(this)?.groupValues?.get(1)) {
    "NONE" -> true
    "AES-128" -> KEY_FORMAT.find(this)?.groupValues?.get(1).let { it == null || it == "identity" }
    else -> false
}

private fun HlsMultivariantPlaylist.toModel(text: String) = HlsMultivariant(
    variants = variants.filter { it.format.roleFlags and C.ROLE_FLAG_TRICK_PLAY == 0 }.map { variant ->
        val format = variant.format
        HlsVariant(
            url = variant.url.toString(),
            bandwidth = format.peakBitrate.takeIf { it > 0 } ?: format.bitrate,
            audioGroup = variant.audioGroupId,
            codecs = format.codecs,
            resolution = if (format.width > 0 && format.height > 0) "${format.width}x${format.height}" else null,
        )
    },
    audio = MEDIA_LINE.findAll(text).map { line -> ATTRIBUTE.findAll(line.value).associate { it.groupValues[1] to it.groupValues[2].removeSurrounding("\"") } }
        .filter { it["TYPE"] == "AUDIO" }
        .map { attributes ->
            val group = attributes["GROUP-ID"].orEmpty()
            val name = attributes["NAME"].orEmpty()
            HlsRendition(
                url = attributes["URI"]?.let { audios.firstOrNull { it.groupId == group && it.name == name }?.url?.toString() },
                group = group,
                name = name,
                default = attributes["DEFAULT"] == "YES",
            )
        }.toList(),
)

private fun HlsMediaPlaylist.toModel(unsupportedKeys: Boolean): HlsMedia {
    fun resolve(url: String) = UriUtil.resolve(baseUri, url)
    fun range(segment: HlsMediaPlaylist.Segment) = segment.byteRangeLength.takeIf { it != C.LENGTH_UNSET.toLong() }
        ?.let { segment.byteRangeOffset until segment.byteRangeOffset + it }
    fun key(segment: HlsMediaPlaylist.Segment) = segment.fullSegmentEncryptionKeyUri?.let { HlsKey(resolve(it), segment.encryptionIV) }
    return HlsMedia(
        segments = segments.mapIndexed { index, segment ->
            HlsSegment(
                url = resolve(segment.url),
                range = range(segment),
                durationUs = segment.durationUs,
                discontinuity = segment.relativeDiscontinuitySequence,
                sequence = mediaSequence + index,
                init = segment.initializationSegment?.let { HlsInit(resolve(it.url), range(it), key(it)) },
                key = key(segment),
            )
        },
        ended = hasEndTag || playlistType == HlsMediaPlaylist.PLAYLIST_TYPE_VOD,
        protected = unsupportedKeys || protectionSchemes != null || segments.any { it.drmInitData != null },
        gaps = segments.any { it.hasGapTag },
    )
}
