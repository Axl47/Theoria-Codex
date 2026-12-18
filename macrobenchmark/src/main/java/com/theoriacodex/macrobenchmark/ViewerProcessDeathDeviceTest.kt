package com.theoriacodex.macrobenchmark

import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerProcessDeathDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)

    @Test
    fun aViewerKilledInTheBackgroundComesBackOnTheSamePostAndWindow() {
        launch(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        try {
            val entry = device.wait(Until.findObject(By.res("search_media_pixiv_benchmark_video_0")), TIMEOUT_MS)
                ?: error("Search video unavailable")
            val sessionBefore = sessionId()
            entry.click()
            device.requireMovingViewer(viewer("video_0"), "Viewer opened from Search")
            openFromStrip("video_4", Direction.RIGHT)
            device.requireMovingViewer(viewer("video_4"), "Viewer moved along its window")

            device.pressHome()
            killFixtureProcess()
            launch(0)

            check(device.wait(Until.hasObject(By.res(STATUS_TAG)), TIMEOUT_MS)) { "The fixture did not come back" }
            check(sessionId() != sessionBefore) { "The fixture survived, so nothing was restored from saved state" }
            device.requireMovingViewer(viewer("video_4"), "Viewer restored after process death")
            openFromStrip("video_0", Direction.LEFT)
            device.requireMovingViewer(viewer("video_0"), "Restored Viewer kept the posts before the selected one")
            device.pressBack()
            check(device.wait(Until.hasObject(By.res("search_media_pixiv_benchmark_video_0")), TIMEOUT_MS)) {
                "Back from the restored Viewer did not return to Search"
            }
        } finally {
            device.executeShellCommand("am force-stop $PACKAGE")
        }
    }

    private fun launch(flags: Int) {
        instrumentation.context.startActivity(Intent("com.theoriacodex.action.BENCHMARK_FIXTURE")
            .setComponent(ComponentName(PACKAGE, "com.theoriacodex.app.benchmark.BenchmarkFixtureActivity"))
            .putExtra("benchmark_scenario", "journey_mixed")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or flags))
    }

    private fun sessionId(): String = device.findObject(By.res(STATUS_TAG))?.contentDescription
        ?.substringBefore(" settled=") ?: error("Missing fixture session identity")

    private fun killFixtureProcess() {
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(500)
            device.executeShellCommand("am kill $PACKAGE")
            if (device.executeShellCommand("pidof $FIXTURE_PROCESS").isBlank()) return
        }
        error("Android never killed $FIXTURE_PROCESS in the background")
    }

    private fun openFromStrip(post: String, toward: Direction) {
        val label = By.desc("Open post benchmark_$post")
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            device.wait(Until.findObject(label), CHROME_WAIT_MS)?.let { it.click(); return }
            val strip = device.findObject(By.res("viewer-post-navigation-strip"))
            if (strip != null) strip.scroll(toward, 1f) else device.click(device.displayWidth / 2, device.displayHeight / 2)
        }
        error("The Viewer's post strip never offered benchmark_$post")
    }

    private fun viewer(post: String) = "viewer_video_pixiv_benchmark_$post"

    private companion object {
        const val PACKAGE = "com.theoriacodex.benchmark"
        const val FIXTURE_PROCESS = "$PACKAGE:benchmarkFixture"
        const val STATUS_TAG = "benchmark_journey_status"
        const val TIMEOUT_MS = 15_000L
        const val CHROME_WAIT_MS = 1_500L
    }
}
