package com.theoriacodex.macrobenchmark

import android.content.BroadcastReceiver
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val JOURNEY_TIMEOUT_MS = 15_000L
private val MEDIA_PATTERN = Pattern.compile("search_media_pixiv_benchmark_(video|gif|webp|ugoira)_.*")
private const val STATUS_TAG = "benchmark_journey_status"
private const val FIRST_SEARCH_VIDEO = "search_media_pixiv_benchmark_video_0"
private val ANIMATED_KINDS = setOf("video", "gif", "webp", "ugoira")

internal fun UiDevice.completeFiveFeedJourney() {
    exerciseCurrentFeed("Search")
    clickDescription("For You")
    requireChangingMedia("For You deck", minimumVisible = 1)
    switchForYouView("Switch to grid")
    exerciseCurrentFeed("For You grid")
    switchForYouView("Switch to deck")
    clickDescription("Library")
    clickText("History")
    clickDescription("Filter History by section")
    clickText("Watched")
    exerciseCurrentFeed("Watched Recents")
    clickText("Codices")
    clickText("Benchmark collection")
    exerciseCurrentFeed("Codex detail")
    pressBack()
    clickDescription("Search")
    requireMovingFeedPreviews("Search before creator")
    findObjects(By.res(MEDIA_PATTERN)).first().longClick()
    clickDescription("Open Benchmark creator's profile")
    exerciseCurrentFeed("Creator Profile")
    pressBack()
    clickDescription("Library")
    requireNoPreviewLeases()
    clickDescription("Search")
    requireMovingFeedPreviews("Search after tab return")
    val video = findObjects(By.res(MEDIA_PATTERN)).firstOrNull { "_video_" in it.resourceName.orEmpty() }
        ?: error("Search fixture must present a video for real Viewer entry")
    val viewerIdentity = "viewer_video_${video.resourceName.removePrefix("search_media_")}"
    video.click()
    requireMovingViewer(viewerIdentity, "Viewer opened from Search")
    pressBack()
    requireMovingFeedPreviews("Search after Viewer return")
    val sessionBeforeBackground = findObject(By.res(STATUS_TAG))?.contentDescription
        ?.substringBefore(" settled=") ?: error("Missing fixture session identity")
    requirePreviewLeaseCount("foreground Search") { it > 0 }
    pressHome()
    requirePreviewLeaseCount("background Home") { it == 0 }
    val context = InstrumentationRegistry.getInstrumentation().context
    context.startActivity(Intent().setComponent(ComponentName("com.theoriacodex.benchmark",
        "com.theoriacodex.app.benchmark.BenchmarkFixtureActivity"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    val resumed = wait(Until.findObject(By.res(STATUS_TAG)), JOURNEY_TIMEOUT_MS)
        ?: error("Could not resume the existing fixture activity")
    check(resumed.contentDescription?.substringBefore(" settled=") == sessionBeforeBackground) {
        "Background resume recreated the fixture instead of retaining the route owners"
    }
    requireMovingFeedPreviews("Search after background resume")
}

internal fun UiDevice.completeViewerSwipes(pages: Int) {
    val entry = wait(Until.findObject(By.res(FIRST_SEARCH_VIDEO)), JOURNEY_TIMEOUT_MS)
        ?: error("Search fixture must present its first video for Viewer entry")
    fun identity(page: Int) = "viewer_video_pixiv_benchmark_video_$page"
    entry.click()
    requireMovingViewer(identity(0), "Viewer opened from Search")
    for (page in 1 until pages) {
        swipeViewer(next = true)
        requireMovingViewer(identity(page), "Viewer page $page")
    }
    for (page in pages - 2 downTo 0) {
        swipeViewer(next = false)
        requireMovingViewer(identity(page), "Viewer page $page")
    }
    pressBack()
    requireMovingFeedPreviews("Search after Viewer swipes")
}

internal fun UiDevice.requireWatchedPosts(count: Int) {
    check(wait(Until.hasObject(By.res(STATUS_TAG).descContains(" watched=$count ")), JOURNEY_TIMEOUT_MS) == true) {
        "Viewer statistics did not record $count watched posts: ${findObject(By.res(STATUS_TAG))?.contentDescription}"
    }
}

private fun UiDevice.exerciseCurrentFeed(label: String) {
    val observedKinds = mutableSetOf<String>()
    fun verify(step: String) {
        requireMovingFeedPreviews(step).keys.forEach { identity ->
            val match = MEDIA_PATTERN.matcher(identity)
            if (match.find()) observedKinds += match.group(1)
        }
    }
    verify(label)
    repeat(3) {
        flingFeed(Direction.DOWN)
        verify("$label down $it")
    }
    repeat(3) {
        flingFeed(Direction.UP)
        verify("$label up $it")
    }
    check(observedKinds == ANIMATED_KINDS) {
        "$label did not exercise all four animated media kinds: $observedKinds"
    }
}

private fun UiDevice.flingFeed(direction: Direction) {
    val grid = findObjects(By.scrollable(true)).maxByOrNull { it.visibleBounds.height() }
        ?: error("Current real feed has no scrollable grid")
    grid.setGestureMargin(displayWidth / 6)
    grid.fling(direction)
}

internal fun UiDevice.requireMovingFeedPreviews(label: String) = requireChangingMedia(label, minimumVisible = 2)

internal fun UiDevice.requireMovingViewer(identity: String, label: String) = requireChangingMedia(
    label, minimumVisible = 1, snapshot = { viewerPreviewSnapshot(identity) },
)

private fun UiDevice.requireChangingMedia(
    label: String,
    minimumVisible: Int,
    snapshot: () -> Map<String, Rect> = { visiblePreviews() },
): Map<String, Rect> {
    val deadline = SystemClock.elapsedRealtime() + JOURNEY_TIMEOUT_MS
    while (SystemClock.elapsedRealtime() < deadline) {
        waitForIdle(500)
        val previews = snapshot()
        if (previews.size < minimumVisible) {
            SystemClock.sleep(100)
            continue
        }
        var previous = screenshotSamples(previews)
        val advances = previews.keys.associateWith { 0 }.toMutableMap()
        repeat(8) {
            SystemClock.sleep(150)
            val current = snapshot()
            if (current != previews) return@repeat
            val samples = screenshotSamples(current)
            previous.forEach { (identity, before) ->
                if (pixelsAdvanced(before, samples.getValue(identity))) {
                    advances[identity] = advances.getValue(identity) + 1
                }
            }
            previous = samples
            if (advances.values.all { it >= 2 }) return previews
        }
    }
    error("$label: every visibly presented MP4/GIF/WebP/Ugoira preview must render changing frames; visible=${snapshot().keys}")
}

internal fun viewerPreviewSnapshot(expectedIdentity: String): Map<String, Rect> {
    val completed = CountDownLatch(1)
    var preview = emptyMap<String, Rect>()
    val reply = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val data = getResultExtras(false)
            if (data?.getString("identity") == expectedIdentity) {
                val bounds = Rect(data.getInt("left"), data.getInt("top"), data.getInt("right"), data.getInt("bottom"))
                if (!bounds.isEmpty) preview = mapOf(expectedIdentity to bounds)
            }
            completed.countDown()
        }
    }
    val request = Intent("com.theoriacodex.action.BENCHMARK_VIEWER_SNAPSHOT")
        .setComponent(ComponentName("com.theoriacodex.benchmark",
            "com.theoriacodex.app.benchmark.BenchmarkDurationStartReceiver"))
    InstrumentationRegistry.getInstrumentation().context.sendOrderedBroadcast(
        request, null, reply, Handler(Looper.getMainLooper()), 0, null, null,
    )
    check(completed.await(2, TimeUnit.SECONDS)) { "Benchmark Viewer diagnostic did not answer" }
    return preview
}

private fun UiDevice.visiblePreviews(pattern: Pattern = MEDIA_PATTERN): Map<String, Rect> = try {
    findObjects(By.res(pattern)).mapNotNull { node ->
        val bounds = node.visibleBounds
        node.resourceName?.takeIf { bounds.width() > 0 && bounds.height() > 0 }?.let { it to bounds }
    }.toMap()
} catch (_: StaleObjectException) {
    emptyMap()
}

private fun screenshotSamples(previews: Map<String, Rect>): Map<String, IntArray> {
    val screenshot = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
    return try { previews.mapValues { (_, bounds) -> screenshot.sample(bounds) } } finally { screenshot.recycle() }
}

private fun Bitmap.sample(bounds: Rect): IntArray = IntArray(96) { index ->
    val x = bounds.left + bounds.width() * (index % 12 + 1) / 13
    val y = bounds.top + bounds.height() * (index / 12 + 1) / 9
    getPixel(x.coerceIn(0, width - 1), y.coerceIn(0, height - 1))
}

private fun pixelsAdvanced(before: IntArray, after: IntArray): Boolean = before.indices.count { index ->
    val a = before[index]
    val b = after[index]
    kotlin.math.abs(Color.red(a) - Color.red(b)) + kotlin.math.abs(Color.green(a) - Color.green(b)) +
        kotlin.math.abs(Color.blue(a) - Color.blue(b)) > 30
} >= 12

private fun UiDevice.switchForYouView(option: String) {
    clickDescription("View options")
    clickText(option)
}

private fun UiDevice.clickDescription(label: String) {
    val item = wait(Until.findObject(By.desc(label)), JOURNEY_TIMEOUT_MS)
        ?: error("Route control '$label' was unavailable")
    item.click()
}

private fun UiDevice.clickText(label: String) {
    val item = wait(Until.findObject(By.text(label)), JOURNEY_TIMEOUT_MS)
        ?: error("Real route action '$label' was unavailable")
    item.click()
}

private fun UiDevice.requireNoPreviewLeases() {
    val deadline = SystemClock.elapsedRealtime() + JOURNEY_TIMEOUT_MS
    while (SystemClock.elapsedRealtime() < deadline) {
        val status = findObject(By.res(STATUS_TAG))?.contentDescription.orEmpty()
        if (status.endsWith("active=0")) return
        SystemClock.sleep(100)
    }
    error("Leaving all feeds for Settings retained a preview player lease")
}

internal fun UiDevice.requireIntegratedDurationSettled() {
    val deadline = SystemClock.elapsedRealtime() + JOURNEY_TIMEOUT_MS
    while (SystemClock.elapsedRealtime() < deadline) {
        val status = findObject(By.res(STATUS_TAG))?.contentDescription.orEmpty()
        if ("settled=24/24" in status) {
            val ranges = Regex("ranges=(\\d+)").find(status)?.groupValues?.get(1)?.toLong() ?: 0
            val bytes = Regex("bytes=(\\d+)").find(status)?.groupValues?.get(1)?.toLong() ?: 0
            check(ranges > 0 && bytes in 1..ranges * 256 * 1024) {
                "Duration journey did not exercise bounded production acquisition: $status"
            }
            return
        }
        SystemClock.sleep(100)
    }
    error("Production feed demand did not settle all 24 duration decisions")
}


private fun requirePreviewLeaseCount(label: String, expected: (Int) -> Boolean) {
    val deadline = SystemClock.elapsedRealtime() + JOURNEY_TIMEOUT_MS
    var lastCount = -1
    while (SystemClock.elapsedRealtime() < deadline) {
        lastCount = previewLeaseSnapshot()
        if (expected(lastCount)) return
        SystemClock.sleep(100)
    }
    error("$label retained an unexpected preview lease count: $lastCount")
}

private fun previewLeaseSnapshot(): Int {
    val completed = CountDownLatch(1)
    var count: Int? = null
    val reply = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            count = resultData?.toIntOrNull()
            completed.countDown()
        }
    }
    val request = Intent("com.theoriacodex.action.BENCHMARK_PLAYBACK_SNAPSHOT")
        .setComponent(ComponentName("com.theoriacodex.benchmark",
            "com.theoriacodex.app.benchmark.BenchmarkDurationStartReceiver"))
    InstrumentationRegistry.getInstrumentation().context.sendOrderedBroadcast(
        request, null, reply, Handler(Looper.getMainLooper()), 0, null, null,
    )
    check(completed.await(2, TimeUnit.SECONDS)) { "Benchmark pool diagnostic did not answer" }
    return requireNotNull(count) { "Benchmark pool diagnostic returned no count" }
}
