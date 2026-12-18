package com.theoriacodex.app.journeys

import android.os.Looper
import com.theoriacodex.domain.diagnostics.OffMainChecker
import com.theoriacodex.domain.diagnostics.OffMainLabel
import com.theoriacodex.domain.diagnostics.OffMainWork
import java.util.concurrent.atomic.AtomicInteger
import org.junit.rules.ExternalResource

class SourceParseRecorder : ExternalResource(), OffMainChecker {
    @Volatile private var appChecker: OffMainChecker? = null
    val parses = AtomicInteger()
    val mainThreadParses = AtomicInteger()

    override fun before() {
        appChecker = OffMainWork.install(this)
    }

    override fun after() {
        OffMainWork.install(appChecker)
    }

    fun reset() {
        parses.set(0)
        mainThreadParses.set(0)
    }

    override fun check(label: OffMainLabel) {
        if (label == OffMainLabel.SOURCE_PARSE) {
            parses.incrementAndGet()
            if (Looper.getMainLooper().isCurrentThread) mainThreadParses.incrementAndGet()
        }
        appChecker?.check(label)
    }
}
