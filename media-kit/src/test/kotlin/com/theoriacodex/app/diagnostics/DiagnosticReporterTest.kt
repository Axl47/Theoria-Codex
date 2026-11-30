package com.theoriacodex.app.diagnostics

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DiagnosticReporterTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `every section of the report passes through redaction (ADR 0103)`() {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
            ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                .setReason(ApplicationExitInfo.REASON_CRASH)
                .setTimestamp(1_000L)
                .setDescription("lost https://cdn.example/private/exit.jpg api_key=EXITSECRET")
                .build(),
        )
        folder.root.resolve("crash-1.txt").writeText("crashed at https://cdn.example/private/crash.jpg api_key=CRASHSECRET")
        folder.root.resolve("events.log").writeText("failed https://cdn.example/private/event.jpg api_key=EVENTSECRET\n")
        val reporter = DiagnosticReporter(
            context,
            DiagnosticLogStore(folder.root),
            appVersion = "1.0 api_key=SECRET123",
            readSystemLog = { "I Theoria: fetched https://cdn.example/private/log.jpg api_key=LOGSECRET\nI Theoria: player ready" },
        )

        val report = runBlocking { reporter.build(DiagnosticSection.entries.toSet()) }

        assertTrue(report, "CRASH" in report)
        assertTrue(report, "App 1.0 api_key=" in report)
        assertTrue(report, "I Theoria: player ready" in report)
        assertTrue(report, "crashed at" in report)
        assertTrue(report, "failed " in report)
        listOf(
            "SECRET123", "EXITSECRET", "private/exit.jpg", "LOGSECRET", "private/log.jpg",
            "CRASHSECRET", "private/crash.jpg", "EVENTSECRET", "private/event.jpg",
        ).forEach { secret ->
            assertFalse(report, secret in report)
        }
    }

    @Test
    fun `the media timing section carries timings but no source, post, address or file name, and debug references are redacted (ADR 0103, 0227)`() {
        val context = RuntimeEnvironment.getApplication()
        val ref = { MediaDebugRef("https://cdn.example/private/clip.mp4?token=abc", "post-77") }
        val event = MediaTimingEvent(
            MediaKind.EPISODE, MediaSurface.VIEWER, container = MediaContainer.MP4, protocol = MediaProtocol.HTTP_2,
            path = MediaStartPath.WARM_CONNECTION, mediaDurationMs = 1_440_000L, byteSize = 9_000_000L, bytesLoaded = 600_000L,
            resolveMs = 320L, firstByteMs = 410L, loadedMs = 450L, firstFrameMs = 480L, firstMotionMs = 500L,
            stallCount = 1, stallMs = 90L, failure = MediaFailure.TIMEOUT, metered = true, promoted = true, prefixFrame = true,
        )
        fun report(debugEnabled: Boolean) = runBlocking {
            val timings = MediaTimingLog(debugEnabled = debugEnabled).apply { record(event, ref) }
            DiagnosticReporter(context, DiagnosticLogStore(folder.root), "1.0", { "" }, timings).build(setOf(DiagnosticSection.MEDIA_TIMING))
        }

        val release = report(debugEnabled = false)
        val debug = report(debugEnabled = true)

        assertTrue(release, "EPISODE VIEWER container=MP4 protocol=HTTP_2 path=WARM_CONNECTION" in release)
        listOf("resolve=320ms", "firstByte=410ms", "firstFrame=480ms", "firstMotion=500ms", "metered=true", "promoted=true", "prefixFrame=true").forEach { assertTrue(release, it in release) }
        listOf("cdn.example", "clip.mp4", "post-77", "debugSource").forEach { assertFalse(release, it in release) }
        assertTrue(debug, "debugPost=post-77" in debug && "cdn.example/[redacted]" in debug)
        listOf("private", "clip.mp4", "abc").forEach { assertFalse(debug, it in debug) }
    }
}
