@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.media

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaChunkExtractor
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.text.webvtt.WebvttParserUtil
import com.theoriacodex.data.repository.MediaFile
import com.theoriacodex.domain.model.sniffedSubtitleMimeType
import com.theoriacodex.domain.model.subtitleMimeType
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

internal class Media3FileProbe {
    fun recognise(file: File): MediaFile? = judged {
        Contents(file).use { reader ->
            val extractors = DefaultExtractorsFactory().createExtractors()
            val extractor = extractors.firstOrNull { reader.sniffs(it) } ?: return@use null
            val tracks = Tracks(sampled = false)
            try {
                extractor.init(tracks)
                val position = PositionHolder()
                var input = reader.input(0L)
                while (!tracks.known() && reader.consumed < PROBE_MAX_BYTES) {
                    when (extractor.read(input, position)) {
                        Extractor.RESULT_END_OF_INPUT -> break
                        Extractor.RESULT_SEEK -> input = reader.input(position.position)
                    }
                }
            } finally {
                extractor.release()
            }
            tracks.file()
        }
    }

    fun segment(file: File, preceding: ByteArray?): MediaFile? = judged {
        Contents(file).use { reader ->
            val extractor = DefaultHlsExtractorFactory().createExtractor(
                Uri.EMPTY,
                Format.Builder().build(),
                emptyList(),
                TimestampAdjuster(TimestampAdjuster.MODE_NO_OFFSET),
                emptyMap(),
                preceding?.let(::input) ?: reader.input(0L),
                PlayerId.UNSET,
            )
            val tracks = Tracks(sampled = preceding != null)
            extractor.init(tracks)
            if (preceding != null) {
                if (!extractor.isReusable) return@use null
                carry(extractor, preceding, tracks)
            }
            val input = reader.input(0L)
            while (!tracks.known() && reader.consumed < PROBE_MAX_BYTES && extractor.read(input)) Unit
            tracks.file()
        }
    }

    private fun carry(extractor: HlsMediaChunkExtractor, preceding: ByteArray, tracks: Tracks) {
        val input = input(preceding)
        while (extractor.read(input)) Unit
        tracks.forgetSamples()
    }

    fun subtitle(bytes: ByteArray, locations: Array<out String>): String? =
        (listOf(sniffedSubtitleMimeType(bytes)) + locations.map(::subtitleMimeType)).filterNotNull().distinct().firstOrNull { cued(it, bytes) }

    fun webvttSegment(bytes: ByteArray): Boolean = WebvttParserUtil.isWebvttHeaderLine(ParsableByteArray(bytes))

    fun decodable(codecs: String?): Boolean = codecs.orEmpty().split(',').map(String::trim).filter(String::isNotEmpty).all { codec ->
        val mime = MimeTypes.getMediaMimeType(codec)
        !MimeTypes.isVideo(mime) || decoderListed(Format.Builder().setSampleMimeType(mime).setCodecs(codec).build())
    }

    private fun decoderListed(format: Format): Boolean = try {
        MediaCodecUtil.getDecoderInfosSoftMatch(MediaCodecSelector.DEFAULT, format, false, false).isNotEmpty()
    } catch (_: MediaCodecUtil.DecoderQueryException) {
        true
    }

    private fun cued(mime: String, bytes: ByteArray): Boolean {
        val format = Format.Builder().setSampleMimeType(mime).build()
        val parsers = DefaultSubtitleParserFactory()
        if (!parsers.supportsFormat(format)) return false
        var cues = 0
        judged { parsers.create(format).parse(bytes, SubtitleParser.OutputOptions.allCues()) { cues += it.cues.size } }
        return cues > 0
    }

    private inline fun <T> judged(block: () -> T): T? = try {
        block()
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    private fun input(bytes: ByteArray): ExtractorInput {
        val data = bytes.inputStream()
        return DefaultExtractorInput({ buffer, offset, length -> data.read(buffer, offset, length) }, 0L, bytes.size.toLong())
    }

    private class Contents(file: File) : DataReader, Closeable {
        private val data = RandomAccessFile(file, "r")
        var consumed = 0L
            private set

        fun input(at: Long): ExtractorInput {
            data.seek(at)
            return DefaultExtractorInput(this, at, data.length())
        }

        fun sniffs(extractor: Extractor): Boolean = try {
            extractor.sniff(input(0L))
        } catch (_: IOException) {
            false
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = data.read(buffer, offset, length)
            if (count < 0) return C.RESULT_END_OF_INPUT
            consumed += count
            return count
        }

        override fun close() = data.close()
    }

    private class Tracks(private val sampled: Boolean) : ExtractorOutput {
        private val types = LinkedHashMap<Int, Int>()
        private val formats = LinkedHashMap<Int, Format>()
        private val discarding = DiscardingTrackOutput()
        private var ended = false
        private var samples = 0

        fun known(): Boolean = ended && formats.size == types.size && (!sampled || samples > 0)

        fun file(): MediaFile? {
            if (!ended || formats.isEmpty() || sampled && samples == 0) return null
            val video = types.filterValues { it == C.TRACK_TYPE_VIDEO }.keys.firstNotNullOfOrNull(formats::get)
            val mime = (video ?: formats.values.first()).containerMimeType ?: return null
            return MediaFile(mime, video = C.TRACK_TYPE_VIDEO in types.values, audio = C.TRACK_TYPE_AUDIO in types.values)
        }

        fun forgetSamples() {
            samples = 0
        }

        override fun track(id: Int, type: Int): TrackOutput {
            types[id] = type
            return Track(id)
        }

        override fun endTracks() {
            ended = true
        }

        override fun seekMap(seekMap: SeekMap) = Unit

        private inner class Track(private val id: Int) : TrackOutput {
            override fun format(format: Format) {
                formats[id] = format
            }

            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int =
                discarding.sampleData(input, length, allowEndOfInput, sampleDataPart)

            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = data.skipBytes(length)

            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                samples++
            }
        }
    }

    private companion object {
        const val PROBE_MAX_BYTES = 4L * 1024 * 1024
    }
}
