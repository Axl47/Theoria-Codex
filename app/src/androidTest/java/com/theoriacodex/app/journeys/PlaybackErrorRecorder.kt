package com.theoriacodex.app.journeys

import com.theoriacodex.domain.diagnostics.DiagnosticSink
import com.theoriacodex.domain.diagnostics.Diagnostics
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.rules.ExternalResource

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

    fun report(): String = errors.joinToString("\n") { (message, error) -> "$message\n${error.stackTraceToString()}" }
}
