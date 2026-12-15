package com.theoriacodex.app.journeys

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.waitForValue
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.Description
import org.junit.runners.model.Statement

class JourneyEvidenceDeviceTest : AppJourneyFixture() {
    @Test
    fun aFailedJourneyLeavesItsScreenRequestsAndPlaybackErrorsBehind_adr_0286() {
        openRecentSearch("journey:evidence")
        waitFor("the fixture posts' images are on screen") {
            showsFixtureMedia(checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()))
        }
        Diagnostics.report("playback", "Viewer video error", IllegalStateException("fixture decoder failure"))
        failureEvidence.evidence("unreadable") { error("this capture fails") }

        val directory = journeyDiagnosticsDirectory("${javaClass.simpleName}.$FAILING").apply { mkdirs() }
        val stale = directory.resolve("stale.txt").apply { writeText("an earlier run") }
        val failure = AssertionError("the journey failed")
        val failing = object : Statement() {
            override fun evaluate() = throw failure
        }
        val journey = failureEvidence.apply(failing, Description.createTestDescription(javaClass, FAILING))
        try {
            assertSame("a failed capture replaced the journey's failure", failure, assertThrows(Throwable::class.java) { journey.evaluate() })

            fun saved(name: String) = directory.resolve(name).readText()
            assertFalse("an earlier run's evidence is still there", stale.exists())
            assertTrue(saved("semantics.txt"), searchCardTestTag(posts.getValue(SourceKey.PIXIV).first().id) in saved("semantics.txt"))
            assertTrue(saved("requests.txt"), "source=${SourceKey.PIXIV}" in saved("requests.txt"))
            assertTrue(saved("playback-errors.txt"), "fixture decoder failure" in saved("playback-errors.txt"))
            assertTrue(saved("unreadable.txt"), "this capture fails" in saved("unreadable.txt"))
            assertTrue("the screenshot shows the fixture screen", showsFixtureMedia(BitmapFactory.decodeFile(directory.resolve("screenshot.png").path)))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun aValueWaitThatTimesOutReportsTheLastValueItSaw_adr_0286() {
        var reads = 0
        val timeout = assertThrows(ComposeTimeoutException::class.java) {
            compose.waitForValue("the count reaches three", expected = 3, timeoutMillis = 500) { (++reads).coerceAtMost(2) }
        }
        val message = timeout.message.orEmpty()
        assertTrue(message, "the count reaches three" in message && "expected 3, last saw 2" in message)
    }

    private fun showsFixtureMedia(screen: Bitmap): Boolean {
        val pixels = IntArray(screen.width * screen.height)
        screen.getPixels(pixels, 0, screen.width, 0, 0, screen.width, screen.height)
        screen.recycle()
        return Color.CYAN in pixels
    }

    private companion object {
        const val FAILING = "aFailingJourney"
    }
}
