package com.theoriacodex.app.journeys

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.semanticsTree
import java.io.File
import org.junit.rules.TestWatcher
import org.junit.runner.Description

private const val TAG = "JourneyEvidence"

class JourneyFailureEvidence(compose: ComposeTestRule) : TestWatcher() {
    private val texts = linkedMapOf("semantics" to { compose.semanticsTree() })

    fun evidence(name: String, text: () -> String) {
        texts[name] = text
    }

    override fun starting(description: Description) {
        attempt("clear the last run's evidence") { directoryFor(description).deleteRecursively() }
    }

    override fun failed(error: Throwable, description: Description) {
        attempt("save the failure's evidence") {
            val directory = directoryFor(description).apply { mkdirs() }
            attempt("save the screenshot") { saveScreenshot(directory.resolve("screenshot.png")) }
            texts.forEach { (name, text) ->
                attempt("save $name") {
                    directory.resolve("$name.txt").writeText(runCatching(text).getOrElse { "Capture failed: ${it.stackTraceToString()}" })
                }
            }
            Log.i(TAG, "Saved the failure's evidence in $directory")
        }
    }

    private fun saveScreenshot(file: File) {
        val screenshot = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        file.outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        screenshot.recycle()
    }

    private fun attempt(what: String, action: () -> Unit) {
        runCatching(action).onFailure { Log.w(TAG, "Could not $what", it) }
    }

    private fun directoryFor(description: Description) =
        journeyDiagnosticsDirectory("${description.testClass.simpleName}.${description.methodName}")
}

internal fun journeyDiagnosticsDirectory(name: String): File {
    val outputRoot = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let(::File)
        ?: requireNotNull(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null))
    return File(outputRoot, "journey-diagnostics/$name")
}
