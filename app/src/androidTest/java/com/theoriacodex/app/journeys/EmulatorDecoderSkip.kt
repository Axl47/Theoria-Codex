package com.theoriacodex.app.journeys

import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import com.theoriacodex.app.viewer.assumeTheEmulatorDecoderWorks
import com.theoriacodex.domain.diagnostics.DiagnosticSink
import com.theoriacodex.domain.diagnostics.Diagnostics
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.rules.ExternalResource

enum class VideoSurface(val errorPrefix: String) {
    VIEWER("Viewer video error"),
    FEED("Feed video error"),
}

class PlaybackErrorRecorder : ExternalResource() {
    private val errors = CopyOnWriteArrayList<Pair<String, Throwable>>()
    private var previousSink: DiagnosticSink? = null

    override fun before() {
        previousSink = Diagnostics.install { area, message, error ->
            if (area == "playback" && error != null) errors += message to error
            previousSink?.record(area, message, error)
        }
    }

    override fun after() {
        previousSink?.let(Diagnostics::install)
    }

    fun recorded(): Int = errors.size

    fun skippingTheEmulatorDecoder(surface: VideoSurface, since: Int, journey: () -> Unit) = try {
        journey()
    } catch (failure: Throwable) {
        assumeTheEmulatorDecoderWorks(
            errors.drop(since).firstNotNullOfOrNull { (message, error) ->
                (error.cause as? MediaCodecDecoderException)?.codecInfo?.name?.takeIf { message.startsWith(surface.errorPrefix) }
            },
        )
        throw failure
    }
}
