@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.media

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.ParserException
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSchemeDataSource
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import com.theoriacodex.data.repository.BodyTooLarge
import com.theoriacodex.data.repository.ChapterUnavailable
import com.theoriacodex.data.repository.FetchedFile
import com.theoriacodex.data.repository.FetchedText
import com.theoriacodex.data.repository.HlsInit
import com.theoriacodex.data.repository.HlsKey
import com.theoriacodex.data.repository.HlsMedia
import com.theoriacodex.data.repository.HlsMultivariant
import com.theoriacodex.data.repository.HlsPlaylist
import com.theoriacodex.data.repository.HlsRendition
import com.theoriacodex.data.repository.HlsSegment
import com.theoriacodex.data.repository.HlsVariant
import com.theoriacodex.data.repository.HttpStatusException
import com.theoriacodex.data.repository.MediaFile
import com.theoriacodex.data.repository.Opened
import com.theoriacodex.data.repository.Resume
import com.theoriacodex.data.repository.SeriesTransport
import com.theoriacodex.data.repository.TransitFailed
import com.theoriacodex.data.repository.UnsupportedAddress
import com.theoriacodex.data.repository.addressOrigin
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import com.theoriacodex.sources.http.RateLimitInterceptor.Companion.standingDownWhileHeld
import com.theoriacodex.sources.http.isRateLimitHold
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

class SeriesHttpTransport(private val client: OkHttpClient, private val storage: File) : SeriesTransport {
    private val probe = Media3FileProbe()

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
        resume: Resume?,
        onOpen: suspend (Opened) -> Unit,
        onBytes: suspend (done: Long, total: Long?) -> Unit,
    ): FetchedFile = withContext(Dispatchers.IO) {
        val whole = request(url, headers)
        val continued = resume?.takeIf { range == null }?.let { point ->
            val rest = whole.newBuilder().header("Range", "bytes=${point.offset}-").header("If-Range", point.validator).build()
            transit(rest) { response -> resumedWindow(response, point)?.let { receive(response, into, it, onOpen, onBytes) } }
        }
        val wanted = range?.let { whole.newBuilder().header("Range", "bytes=${it.first}-${it.last}").build() } ?: whole
        continued ?: transit(wanted) { response ->
            if (!response.isSuccessful) throw HttpStatusException(response.code, url)
            receive(response, into, window(response, range), onOpen, onBytes)
        }
    }

    private suspend fun receive(
        response: Response,
        into: File,
        window: Window,
        onOpen: suspend (Opened) -> Unit,
        onBytes: suspend (Long, Long?) -> Unit,
    ): FetchedFile {
        val address = response.request.url.toString()
        own {
            onOpen(Opened(address, strongValidator(response), window.total, window.start))
            onBytes(window.start, window.total)
        }
        val length = copy(response.body.byteStream(), into, window, onBytes)
        if (length == 0L || window.total != null && length != window.total) throw IOException("The download was incomplete")
        return FetchedFile(address)
    }

    override suspend fun text(url: String, headers: Map<String, String>, maxBytes: Int): FetchedText {
        if (url.startsWith(DATA_SCHEME, ignoreCase = true)) return inline(url, maxBytes)
        return fetchedText(url, headers, maxBytes)
    }

    private suspend fun fetchedText(url: String, headers: Map<String, String>, maxBytes: Int): FetchedText = withContext(Dispatchers.IO) {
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

    private fun inline(url: String, maxBytes: Int): FetchedText {
        val source = DataSchemeDataSource()
        return try {
            if (source.open(DataSpec(Uri.parse(DATA_SCHEME + url.drop(DATA_SCHEME.length)))) > maxBytes) throw BodyTooLarge(url)
            FetchedText(url, DataSourceUtil.readToEnd(source))
        } catch (_: ParserException) {
            throw UnsupportedAddress(url)
        } catch (_: IllegalArgumentException) {
            throw UnsupportedAddress(url)
        } finally {
            source.close()
        }
    }

    override fun playlist(text: String, baseUrl: String, parent: FetchedText?): HlsPlaylist? {
        val multivariant = parent?.let { parsed(HlsPlaylistParser(), it.text, it.url) } as? HlsMultivariantPlaylist
        return when (val parsed = parsed(multivariant?.let { HlsPlaylistParser(it, null) } ?: HlsPlaylistParser(), text, baseUrl)) {
            is HlsMultivariantPlaylist -> parsed.toModel()
            is HlsMediaPlaylist -> parsed.toModel(unsupportedKeys = KEY_LINE.findAll(text).any { !it.value.supportedKey() })
            else -> null
        }
    }

    private fun parsed(parser: HlsPlaylistParser, text: String, url: String) = try {
        parser.parse(Uri.parse(url), text.byteInputStream())
    } catch (_: ParserException) {
        null
    }

    override fun recognise(file: File): MediaFile? = probe.recognise(file)

    override fun segment(file: File, preceding: ByteArray?): MediaFile? = probe.segment(file, preceding)

    override fun subtitle(bytes: ByteArray, vararg locations: String): String? = probe.subtitle(bytes, locations)

    override fun webvttSegment(bytes: ByteArray): Boolean = probe.webvttSegment(bytes)

    override fun decodable(codecs: String?): Boolean = probe.decodable(codecs)

    override fun freeBytes(): Long = storage.apply { mkdirs() }.usableSpace

    private suspend fun copy(body: InputStream, into: File, window: Window, onBytes: suspend (Long, Long?) -> Unit): Long {
        val written = body.use { input ->
            if (window.skip > 0L) input.skipNBytes(window.skip)
            val output = own { FileOutputStream(into, window.start > 0L) }
            try {
                own { output.channel.truncate(window.start) }
                pump(input, output, window, onBytes).also { own { output.fd.sync() } }
            } finally {
                own { output.close() }
            }.also { if (window.exact && window.total != null && input.read() != -1) throw IOException("The server sent more than it declared") }
        }
        own { onBytes(written, window.total) }
        return written
    }

    private suspend fun pump(input: InputStream, output: FileOutputStream, window: Window, onBytes: suspend (Long, Long?) -> Unit): Long {
        val total = window.total
        var written = window.start
        var reported = written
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
        if (failure.isRateLimitHold) throw HttpStatusException(HTTP_TOO_MANY_REQUESTS, request.url.toString())
        throw TransitFailed(failure)
    }

    private fun request(url: String, headers: Map<String, String>): Request = try {
        mediaRequest(url, headers.filterKeys { !it.equals("Range", ignoreCase = true) }).newBuilder().standingDownWhileHeld().build()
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

    private fun resumedWindow(response: Response, resume: Resume): Window? {
        if (response.code == HTTP_OK) return window(response, null)
        val answered = contentRange(response)?.takeIf { response.code == HTTP_PARTIAL } ?: return null
        val continues = answered.first == resume.offset && answered.last == resume.total - 1 && answered.size == resume.total
        if (!continues || addressOrigin(response.request.url.toString()) != resume.origin) return null
        return Window(skip = 0L, total = resume.total, start = resume.offset)
    }

    private fun strongValidator(response: Response): String? {
        response.header("ETag")?.takeIf { tag -> tag.isNotBlank() && !tag.startsWith(WEAK_TAG) && tag.all { it in ' '..'~' } }?.let { return it }
        val modified = response.headers.getDate(LAST_MODIFIED) ?: return null
        val answered = response.headers.getDate("Date") ?: return null
        return response.header(LAST_MODIFIED)?.takeIf { answered.time - modified.time >= SETTLED_MS }
    }

    private fun contentRange(response: Response): ContentRange? {
        val match = CONTENT_RANGE.matchEntire(response.header("Content-Range")?.trim().orEmpty()) ?: return null
        val (first, last, size) = match.destructured
        return ContentRange(first.toLongOrNull() ?: return null, last.toLongOrNull() ?: return null, size.toLongOrNull()).takeIf { it.consistent }
    }

    private class ContentRange(val first: Long, val last: Long, val size: Long?) {
        val consistent: Boolean get() = first <= last && (size == null || last < size)
    }

    private class Window(val skip: Long, val total: Long?, val exact: Boolean = true, val start: Long = 0L)

    private companion object {
        const val HTTP_OK = 200
        const val HTTP_PARTIAL = 206
        const val WEAK_TAG = "W/"
        const val LAST_MODIFIED = "Last-Modified"
        const val SETTLED_MS = 60_000L
        const val BUFFER_BYTES = 64 * 1024
        const val REPORT_BYTES = 512L * 1024
        const val DATA_SCHEME = "data:"
    }
}

private val KEY_LINE = Regex("""#EXT-X-KEY:[^\r\n]*""")
private val KEY_METHOD = Regex("""METHOD=([A-Za-z0-9-]+)""")
private val KEY_FORMAT = Regex("""KEYFORMAT="([^"]*)"""")
private val CONTENT_RANGE = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""")

private fun String.supportedKey(): Boolean = when (KEY_METHOD.find(this)?.groupValues?.get(1)) {
    "NONE" -> true
    "AES-128" -> KEY_FORMAT.find(this)?.groupValues?.get(1).let { it == null || it == "identity" }
    else -> false
}

private fun HlsMultivariantPlaylist.toModel() = HlsMultivariant(
    variants = variants.filter { it.format.roleFlags and C.ROLE_FLAG_TRICK_PLAY == 0 }.map { variant ->
        val format = variant.format
        HlsVariant(
            url = variant.url.toString(),
            bandwidth = format.peakBitrate.takeIf { it > 0 } ?: format.bitrate,
            audioGroup = variant.audioGroupId,
            codecs = format.codecs,
            resolution = if (format.width > 0 && format.height > 0) "${format.width}x${format.height}" else null,
            subtitleGroup = variant.subtitleGroupId,
        )
    },
    audio = listOfNotNull(muxedAudioFormat?.muxedRendition()) + audios.map { HlsRendition(it.url.toString(), it.groupId, it.name, it.format.isDefault()) },
    subtitles = subtitles.map { HlsRendition(it.url?.toString(), it.groupId, it.name, it.format.isDefault(), it.format.language) },
)

private fun Format.muxedRendition(): HlsRendition? {
    val name = label ?: return null
    val group = id?.takeIf { it.endsWith(":$name") }?.dropLast(name.length + 1) ?: return null
    return HlsRendition(url = null, group = group, name = name, default = isDefault())
}

private fun Format.isDefault(): Boolean = selectionFlags and C.SELECTION_FLAG_DEFAULT != 0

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

private const val HTTP_TOO_MANY_REQUESTS = 429
