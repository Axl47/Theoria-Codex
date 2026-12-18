package com.theoriacodex.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import com.theoriacodex.journeys.MIXED_JOURNEY
import com.theoriacodex.journeys.SERIES_JOURNEY
import com.theoriacodex.journeys.awaitSeriesJourney
import com.theoriacodex.journeys.fixtureJourneyIntent
import com.theoriacodex.journeys.seriesReaderAndDeck
import java.util.regex.Pattern
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Test
    fun startup() = baselineProfileRule.collect(
        packageName = PACKAGE_NAME,
        includeInStartupProfile = true,
    ) {
        pressHome()
        startActivityAndWait()
    }

    @Test
    fun topLevelNavigation() = baselineProfileRule.collect(
        packageName = PACKAGE_NAME,
    ) {
        startActivityAndWait()
        TOP_LEVEL_DESTINATIONS.forEach { destination ->
            val navigationItem = device.wait(
                Until.findObject(By.desc(destination)),
                UI_TIMEOUT_MS,
            ) ?: error("Top-level destination '$destination' did not become available")
            navigationItem.click()
            device.waitForIdle()
        }
    }

    @Test
    fun feedViewerAndSearchEditor() = baselineProfileRule.collect(
        packageName = PACKAGE_NAME,
    ) {
        startActivityAndWait(fixtureJourneyIntent(PACKAGE_NAME, MIXED_JOURNEY))
        val media = device.wait(Until.findObject(By.res(FEED_MEDIA)), UI_TIMEOUT_MS)
            ?: error("Fixture feed did not present media")
        repeat(FEED_FLINGS) { flingFeed(Direction.DOWN) }
        repeat(FEED_FLINGS) { flingFeed(Direction.UP) }
        (device.findObject(By.res(FEED_MEDIA)) ?: media).click()
        device.wait(Until.findObject(By.res(VIEWER_MEDIA)), UI_TIMEOUT_MS)
            ?: error("Viewer did not open from the fixture feed")
        repeat(VIEWER_SWIPES) {
            device.swipe(device.displayWidth * 4 / 5, device.displayHeight / 2, device.displayWidth / 5, device.displayHeight / 2, 24)
            device.waitForIdle()
        }
        device.pressBack()
        device.wait(Until.findObject(By.res(FEED_MEDIA)), UI_TIMEOUT_MS)
            ?: error("Viewer did not return to the fixture feed")
        (device.wait(Until.findObject(By.desc(EXPAND_SEARCH)), UI_TIMEOUT_MS)
            ?: error("Collapsed search strip was unavailable")).click()
        device.waitForIdle()
        device.pressBack()
    }

    @Test
    fun seriesReaderAndForYouDeck() = baselineProfileRule.collect(
        packageName = PACKAGE_NAME,
    ) {
        startActivityAndWait(fixtureJourneyIntent(PACKAGE_NAME, SERIES_JOURNEY))
        device.awaitSeriesJourney()
        device.seriesReaderAndDeck()
    }

    private fun MacrobenchmarkScope.flingFeed(direction: Direction) {
        val grid = device.findObjects(By.scrollable(true)).maxByOrNull { it.visibleBounds.height() }
            ?: error("Fixture feed has no scrollable grid")
        grid.setGestureMargin(device.displayWidth / 6)
        grid.fling(direction)
        device.waitForIdle()
    }

    private companion object {
        const val PACKAGE_NAME = "com.theoriacodex.baselineprofile"
        const val FEED_FLINGS = 3
        const val VIEWER_SWIPES = 3
        const val EXPAND_SEARCH = "Expand Search"
        val FEED_MEDIA: Pattern = Pattern.compile("search_media_pixiv_benchmark_video_.*")
        val VIEWER_MEDIA: Pattern = Pattern.compile("viewer_video_pixiv_benchmark_video_.*")
        const val UI_TIMEOUT_MS = 15_000L
        val TOP_LEVEL_DESTINATIONS = listOf("Search", "For You", "Library")
    }
}
