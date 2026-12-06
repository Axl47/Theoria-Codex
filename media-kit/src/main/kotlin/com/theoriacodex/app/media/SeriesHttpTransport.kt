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
import com.theoriacodex.data.repository.LocalWriteFailed
import com.theoriacodex.data.repository.SeriesTransport
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Response

class SeriesHttpTransport(private val client: OkHttpClient, private val storage: File) : SeriesTransport {
    override suspend fun page(url: String, into: File): String {
        try {
            downloadMediaFile(url, emptyMap(), into, client = client)
        } catch (error: MediaHttpException) {
            if (error.code == HTTP_NOT_FOUND || error.code == HTTP_GONE) throw ChapterUnavailable("A page is gone")
            throw error
        } catch (_: UnsupportedMediaException) {
            throw ChapterUnavailable("A page is not an image")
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
        val request = mediaRequest(url, headers).newBuilder().apply { range?.let { header("Range", "bytes=${it.first}-${it.last}") } }.build()
        client.withResponse(request) { response ->
            if (!response.isSuccessful) throw HttpStatusException(response.code, url)
            val window = window(response, range)
            onBytes(0L, window.total)
            val written = copy(response.body.byteStream(), into, window, onBytes)
            if (written == 0L || window.total != null && written != window.total) throw IOException("The download was incomplete")
            FetchedFile(response.request.url.toString())
        }
    }

    override suspend fun text(url: String, headers: Map<String, String>, maxBytes: Int): FetchedText = withContext(Dispatchers.IO) {
        client.withResponse(mediaRequest(url, headers)) { response ->
            if (!response.isSuccessful) throw HttpStatusException(response.code, url)
            if (response.body.contentLength() > maxBytes) throw BodyTooLarge(url)
            val bytes = response.body.byteStream().use { it.readNBytes(maxBytes + 1) }
            if (bytes.size > maxBytes) throw BodyTooLarge(url)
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
            is HlsMultivariantPlaylist -> parsed.toModel()
            is HlsMediaPlaylist -> parsed.toModel(unsupportedKeys = KEY_METHOD.findAll(text).any { it.groupValues[1] !in SUPPORTED_KEY_METHODS })
            else -> null
        }
    }

    override fun tracks(file: File): FileTracks {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.path)
            val mimes = (0 until extractor.trackCount).mapNotNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
            FileTracks(video = mimes.any { it.startsWith("video/") }, audio = mimes.any { it.startsWith("audio/") })
        } catch (_: IOException) {
            FileTracks(video = false, audio = false)
        } finally {
            extractor.release()
        }
    }

    override fun freeBytes(): Long = storage.apply { mkdirs() }.usableSpace

    private suspend fun copy(body: InputStream, into: File, window: Window, onBytes: suspend (Long, Long?) -> Unit): Long {
        val written = body.use { input ->
            if (window.skip > 0L) input.skipNBytes(window.skip)
            writing { FileOutputStream(into) }.use { output ->
                pump(input, output, window.total, onBytes).also { writing { output.fd.sync() } }
            }
        }
        onBytes(written, window.total)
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
            writing { output.write(buffer, 0, count) }
            written += count
            if (written - reported >= REPORT_BYTES) {
                reported = written
                onBytes(written, total)
            }
        }
        return written
    }

    private inline fun <T> writing(block: () -> T): T = try {
        block()
    } catch (error: IOException) {
        throw LocalWriteFailed(error)
    }

    private fun window(response: Response, range: LongRange?): Window {
        if (range == null) return Window(skip = 0L, total = response.body.contentLength().takeIf { it >= 0L })
        val length = range.last - range.first + 1
        if (response.code != HTTP_PARTIAL) return Window(skip = range.first, total = length)
        val start = response.header("Content-Range")?.substringAfter("bytes ")?.substringBefore('-')?.trim()?.toLongOrNull()
        if (start != range.first) throw IOException("The server answered a different byte range")
        return Window(skip = 0L, total = length)
    }

    private class Window(val skip: Long, val total: Long?)

    private companion object {
        const val HTTP_PARTIAL = 206
        const val HTTP_NOT_FOUND = 404
        const val HTTP_GONE = 410
        const val BUFFER_BYTES = 64 * 1024
        const val REPORT_BYTES = 512L * 1024
    }
}

private val KEY_METHOD = Regex("""#EXT-X-KEY:[^\n]*?METHOD=([A-Za-z0-9-]+)""")
private val SUPPORTED_KEY_METHODS = setOf("NONE", "AES-128")

private fun HlsMultivariantPlaylist.toModel() = HlsMultivariant(
    variants = variants.map { variant ->
        val format = variant.format
        HlsVariant(
            url = variant.url.toString(),
            bandwidth = format.peakBitrate.takeIf { it > 0 } ?: format.bitrate,
            audioGroup = variant.audioGroupId,
            codecs = format.codecs,
            resolution = if (format.width > 0 && format.height > 0) "${format.width}x${format.height}" else null,
        )
    },
    audio = audios.map { rendition ->
        HlsRendition(
            url = rendition.url?.toString(),
            group = rendition.groupId,
            name = rendition.name,
            default = rendition.format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0,
        )
    },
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
        ended = hasEndTag,
        protected = unsupportedKeys || protectionSchemes != null || segments.any { it.drmInitData != null },
    )
}
