@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class)

package com.theoriacodex.app.viewer

import android.content.Context
import android.os.Looper
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.text.SubtitleDecoderFactory
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SimpleSubtitleDecoder
import androidx.media3.extractor.text.Subtitle
import androidx.media3.extractor.text.SubtitleDecoder
import androidx.media3.extractor.text.SubtitleDecoderException
import com.theoriacodex.domain.model.sniffedSubtitleMimeType

internal class SideLoadedSubtitleRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>,
    ) {
        out.add(DelayedTextRenderer(TextRenderer(output, outputLooper, SideLoadedSubtitleDecoders).apply { experimentalSetLegacyDecodingEnabled(true) }))
    }
}

private object SideLoadedSubtitleDecoders : SubtitleDecoderFactory {
    private val captions = setOf(MimeTypes.APPLICATION_CEA608, MimeTypes.APPLICATION_MP4CEA608, MimeTypes.APPLICATION_CEA708)

    override fun supportsFormat(format: Format): Boolean =
        format.sampleMimeType == MimeTypes.TEXT_UNKNOWN || SubtitleDecoderFactory.DEFAULT.supportsFormat(format)

    override fun createDecoder(format: Format): SubtitleDecoder =
        if (format.sampleMimeType in captions) SubtitleDecoderFactory.DEFAULT.createDecoder(format) else SniffingSubtitleDecoder(format)
}

private class SniffingSubtitleDecoder(private val format: Format) : SimpleSubtitleDecoder("SniffingSubtitleDecoder") {
    private val parsers = DefaultSubtitleParserFactory()

    override fun decode(data: ByteArray, length: Int, reset: Boolean): Subtitle {
        val sniffed = format.buildUpon().setSampleMimeType(sniffedSubtitleMimeType(data, length) ?: format.sampleMimeType).build()
        if (!parsers.supportsFormat(sniffed)) throw SubtitleDecoderException("Unrecognised subtitle format")
        return parsers.create(sniffed).parseToLegacySubtitle(data, 0, length)
    }
}
