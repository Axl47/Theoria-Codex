@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.FileTypes
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaExtractor
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SingleSampleMediaSource
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import com.theoriacodex.app.diagnostics.MediaStartListener
import com.theoriacodex.domain.model.MediaTrack
import com.theoriacodex.domain.model.subtitleMimeType
import com.theoriacodex.sources.media.inferMimeFromUrl
import java.io.EOFException

internal fun streamMimeType(mime: String?): String? {
    val lower = mime?.trim()?.lowercase()?.takeIf(String::isNotEmpty) ?: return null
    return when (lower) {
        "application/vnd.apple.mpegurl", "audio/mpegurl", "audio/x-mpegurl" -> MimeTypes.APPLICATION_M3U8
        else -> MimeTypes.normalizeMimeType(lower)
    }
}

internal fun feedPreviewMime(location: String, rawMime: String?): String? {
    val normalized = streamMimeType(rawMime) ?: return null
    if (normalized == MimeTypes.APPLICATION_M3U8 || normalized == MimeTypes.APPLICATION_MPD) return normalized
    return when (inferUriStreamType(location)) {
        StreamType.HLS -> MimeTypes.APPLICATION_M3U8
        StreamType.DASH -> MimeTypes.APPLICATION_MPD
        StreamType.PROGRESSIVE -> normalized
    }
}

private fun inferUriStreamType(location: String): StreamType {
    val uriType = runCatching { streamType(videoLocationToUri(location), null) }.getOrNull()
    if (uriType != null) return uriType
    return when (streamMimeType(inferMimeFromUrl(location))) {
        MimeTypes.APPLICATION_M3U8 -> StreamType.HLS
        MimeTypes.APPLICATION_MPD -> StreamType.DASH
        else -> inferIsmStreamType(location)
    }
}

private fun inferIsmStreamType(location: String): StreamType {
    val raw = location.substringBefore('?').substringBefore('#').trim()
    val schemeEnd = raw.indexOf("://")
    val path = if (schemeEnd >= 0) {
        val start = raw.indexOf('/', schemeEnd + 3)
        if (start < 0) return StreamType.PROGRESSIVE else raw.substring(start)
    } else {
        raw
    }
    val format = ISM_PATH_PATTERN.matchEntire(path)?.groupValues?.getOrNull(2)?.lowercase().orEmpty()
    return when {
        "format=mpd-time-csf" in format -> StreamType.DASH
        "format=m3u8-aapl" in format -> StreamType.HLS
        else -> StreamType.PROGRESSIVE
    }
}

private val ISM_PATH_PATTERN = Regex("""(?:.*\.)?isml?(?:/(manifest(.*))?)?""", RegexOption.IGNORE_CASE)

internal enum class StreamType { HLS, DASH, PROGRESSIVE }

internal fun streamType(uri: Uri, mime: String?): StreamType = when (Util.inferContentTypeForUriAndMimeType(uri, mime)) {
    C.CONTENT_TYPE_HLS -> StreamType.HLS
    C.CONTENT_TYPE_DASH -> StreamType.DASH
    else -> StreamType.PROGRESSIVE
}

fun VideoPlaybackRequest.usesSharedCache(): Boolean =
    cache && isHttpVideoLocation(location) && streamType(videoLocationToUri(location), streamMimeType(mime)) == StreamType.PROGRESSIVE

fun VideoPlaybackRequest.readsAheadFreely(): Boolean = usesSharedCache() || !isHttpVideoLocation(location)

fun VideoPlaybackRequest.previewsScrubFrames(): Boolean =
    readsAheadFreely() && streamType(videoLocationToUri(location), streamMimeType(mime)) == StreamType.PROGRESSIVE

private fun separateAudioType(uri: Uri, main: StreamType): StreamType =
    if ('.' in uri.lastPathSegment.orEmpty()) streamType(uri, null) else main

internal data class SeparateAudioLabels(val labels: List<String>)

fun ExoPlayer.restartChangedVideo(error: PlaybackException): Boolean {
    if (generateSequence<Throwable>(error) { it.cause }.none { it is VideoChangedException }) return false
    MediaStartListener.of(this)?.suppressRecoveredError(error)
    seekToDefaultPosition()
    prepare()
    return true
}

private object ProgressiveLoadPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (loadErrorInfo.exception is VideoChangedException) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)
}

internal class StreamMediaSourceFactory(
    private val dataSourceFactory: DataSource.Factory,
    private val audio: List<MediaTrack> = emptyList(),
    private val subtitles: List<MediaTrack> = emptyList(),
    internal val continueLoadingCheckIntervalBytes: Int? = null,
) : MediaSource.Factory {
    private var drmSessionManagerProvider: DrmSessionManagerProvider? = null
    private var loadErrorHandlingPolicy: LoadErrorHandlingPolicy? = null

    private val dashSources by lazy(LazyThreadSafetyMode.NONE) { DashMediaSource.Factory(dataSourceFactory) }

    private val hlsSources by lazy(LazyThreadSafetyMode.NONE) {
        HlsMediaSource.Factory(dataSourceFactory).setExtractorFactory(
            DefaultHlsExtractorFactory(0, false),
        )
    }
    private val subtitleSources by lazy(LazyThreadSafetyMode.NONE) {
        SingleSampleMediaSource.Factory(dataSourceFactory).setTreatLoadErrorsAsEndOfStream(true)
    }

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val configuration = requireNotNull(mediaItem.localConfiguration)
        val type = streamType(configuration.uri, configuration.mimeType)
        val main = sourceFor(type, mediaItem)
        if (audio.isEmpty() && subtitles.isEmpty()) return main
        return MergingMediaSource(
            main,
            *audio.map { track ->
                val uri = videoLocationToUri(track.url)
                sourceFor(separateAudioType(uri, type), MediaItem.fromUri(uri))
            }.toTypedArray(),
            *subtitles.map { track ->
                val subtitleConfiguration = MediaItem.SubtitleConfiguration.Builder(videoLocationToUri(track.url))
                    .setMimeType(subtitleMimeType(track.url) ?: MimeTypes.TEXT_UNKNOWN)
                    .setLabel(track.label)
                    .build()
                subtitleSources.apply { loadErrorHandlingPolicy?.let(::setLoadErrorHandlingPolicy) }
                    .createMediaSource(subtitleConfiguration, C.TIME_UNSET)
            }.toTypedArray(),
        )
    }

    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider): MediaSource.Factory =
        apply { drmSessionManagerProvider = provider }

    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy): MediaSource.Factory =
        apply { loadErrorHandlingPolicy = policy }

    override fun getSupportedTypes(): IntArray = intArrayOf(C.CONTENT_TYPE_HLS, C.CONTENT_TYPE_DASH, C.CONTENT_TYPE_OTHER)

    private fun sourceFor(type: StreamType, mediaItem: MediaItem): MediaSource {
        val factory = when (type) {
            StreamType.HLS -> hlsSources
            StreamType.DASH -> dashSources
            StreamType.PROGRESSIVE -> ProgressiveMediaSource.Factory(
                dataSourceFactory,
                ProgressiveMediaExtractor.Factory {
                    HintedProgressiveMediaExtractor(mediaItem.localConfiguration?.mimeType)
                },
            ).apply {
                setLoadErrorHandlingPolicy(ProgressiveLoadPolicy)
                continueLoadingCheckIntervalBytes?.let(::setContinueLoadingCheckIntervalBytes)
            }
        }
        drmSessionManagerProvider?.let(factory::setDrmSessionManagerProvider)
        loadErrorHandlingPolicy?.let(factory::setLoadErrorHandlingPolicy)
        return factory.createMediaSource(mediaItem)
    }
}

internal class HintedProgressiveMediaExtractor(
    private val hintedMimeType: String?,
    private val fallbackFactory: () -> ExtractorsFactory = { DefaultExtractorsFactory() },
) : ProgressiveMediaExtractor {
    private var extractor: Extractor? = null
    private var extractorInput: ExtractorInput? = null

    override fun init(
        dataReader: DataReader,
        uri: Uri,
        responseHeaders: Map<String, List<String>>,
        position: Long,
        length: Long,
        output: ExtractorOutput,
    ) {
        val input = DefaultExtractorInput(dataReader, position, length)
        extractorInput = input
        if (extractor != null) return

        val hinted = hintedProgressiveExtractors(hintedMimeType, responseHeaders, uri)
        val sniffFailures = mutableListOf<SniffFailure>()
        val tried = mutableListOf<Extractor>()
        if (sniffCandidates(hinted, input, position, sniffFailures, tried)) {
            checkNotNull(extractor).init(output)
            return
        }

        val triedClasses = tried.mapTo(hashSetOf()) { it.underlyingImplementation.javaClass }
        val fallback = fallbackFactory().createExtractors(uri, responseHeaders)
            .filter { it.underlyingImplementation.javaClass !in triedClasses }
        if (fallback.size == 1 && tried.isEmpty()) {
            extractor = fallback[0]
        } else {
            sniffCandidates(fallback, input, position, sniffFailures, tried)
        }
        val selected = extractor ?: throw UnrecognizedInputFormatException(
            "None of the available extractors (${tried.joinToString(", ") { it.underlyingImplementation.javaClass.simpleName }}) could read the stream.",
            uri,
            sniffFailures,
        )
        selected.init(output)
    }

    override fun release() {
        extractor?.release()
        extractor = null
        extractorInput = null
    }

    override fun disableSeekingOnMp3Streams() {
        val underlying = extractor?.underlyingImplementation
        if (underlying is Mp3Extractor) underlying.disableSeeking()
    }

    override fun getCurrentInputPosition(): Long = extractorInput?.position ?: C.INDEX_UNSET.toLong()

    override fun seek(position: Long, timeUs: Long) {
        checkNotNull(extractor).seek(position, timeUs)
    }

    override fun read(positionHolder: PositionHolder): Int =
        checkNotNull(extractor).read(checkNotNull(extractorInput), positionHolder)

    override fun getUnderlyingImplementationName(): String? =
        extractor?.underlyingImplementation?.javaClass?.simpleName

    private fun sniffCandidates(
        candidates: List<Extractor>,
        input: ExtractorInput,
        position: Long,
        sniffFailures: MutableList<SniffFailure>,
        tried: MutableList<Extractor>,
    ): Boolean {
        for (candidate in candidates) {
            tried += candidate
            try {
                if (candidate.sniff(input)) {
                    extractor = candidate
                    return true
                }
                sniffFailures += candidate.sniffFailureDetails
            } catch (_: EOFException) {
            } finally {
                check(extractor != null || input.position == position)
                input.resetPeekPosition()
            }
        }
        return false
    }
}

internal fun hintedProgressiveFileType(
    hintedMimeType: String?,
    responseHeaders: Map<String, List<String>>,
    uri: Uri,
): Int {
    val fromMime = inferHintedMimeFileType(hintedMimeType)
    if (fromMime != FileTypes.UNKNOWN) return fromMime
    val fromHeaders = FileTypes.inferFileTypeFromResponseHeaders(responseHeaders)
    if (fromHeaders != FileTypes.UNKNOWN) return fromHeaders
    return FileTypes.inferFileTypeFromUri(uri)
}

private fun inferHintedMimeFileType(mime: String?): Int {
    val normalized = streamMimeType(mime) ?: return FileTypes.UNKNOWN
    if (normalized == "video/quicktime" || normalized == "video/x-m4v") return FileTypes.MP4
    return FileTypes.inferFileTypeFromMimeType(normalized)
}

private fun hintedProgressiveExtractors(
    hintedMimeType: String?,
    responseHeaders: Map<String, List<String>>,
    uri: Uri,
): List<Extractor> = when (hintedProgressiveFileType(hintedMimeType, responseHeaders, uri)) {
    FileTypes.MP4 -> listOf(
        Mp4Extractor(
            SUBTITLE_PARSER_FACTORY,
            Mp4Extractor.codecsToParseWithinGopSampleDependenciesAsFlags(DEFAULT_GOP_SAMPLE_DEPENDENCY_CODECS),
        ),
        FragmentedMp4Extractor(
            SUBTITLE_PARSER_FACTORY,
            FragmentedMp4Extractor.FLAG_READ_MFRA_FOR_SEEK_MAP or
                FragmentedMp4Extractor.codecsToParseWithinGopSampleDependenciesAsFlags(DEFAULT_GOP_SAMPLE_DEPENDENCY_CODECS),
        ),
    )
    FileTypes.MATROSKA -> listOf(MatroskaExtractor(SUBTITLE_PARSER_FACTORY, 0))
    else -> emptyList()
}

private val SUBTITLE_PARSER_FACTORY = DefaultSubtitleParserFactory()
private const val DEFAULT_GOP_SAMPLE_DEPENDENCY_CODECS = C.VIDEO_CODEC_FLAG_H264 or C.VIDEO_CODEC_FLAG_H265

internal fun isHttpVideoLocation(location: String): Boolean =
    location.startsWith("http://", ignoreCase = true) || location.startsWith("https://", ignoreCase = true)
