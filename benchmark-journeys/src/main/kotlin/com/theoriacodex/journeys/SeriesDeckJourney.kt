package com.theoriacodex.journeys

import android.content.ComponentName
import android.content.Intent
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

const val MIXED_JOURNEY = "journey_mixed"
const val SERIES_JOURNEY = "journey_series"

private const val TIMEOUT_MS = 15_000L
private const val MAX_READER_DRAGS = 6
private const val READER_DRAG_STEPS = 100
private const val DECK_SWIPES = 3
private const val CHAPTER = "Chapter 4"
private const val DECK = "triage-deck"
private val SEARCH_MEDIA: Pattern = Pattern.compile("search_media_.*")
private val LATER_PAGE: Pattern = Pattern.compile("Page [3-5]")
private val DECK_CARD: Pattern = Pattern.compile("search_card_.*")

fun fixtureJourneyIntent(packageName: String, scenario: String): Intent =
    Intent("com.theoriacodex.action.BENCHMARK_FIXTURE")
        .setComponent(ComponentName(packageName, "com.theoriacodex.app.benchmark.BenchmarkFixtureActivity"))
        .putExtra("benchmark_scenario", scenario)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)

fun UiDevice.awaitSeriesJourney() {
    await(By.res(SEARCH_MEDIA), "Search feed")
    waitForIdle()
}

fun UiDevice.seriesReaderAndDeck() {
    await(By.desc("Series"), "Series tab").click()
    await(By.text("Fixture Saga"), "Fixture series on the Series tab").click()
    await(By.textContains(CHAPTER), "Chapter row on the series page").click()
    await(By.desc("Page 1"), "Vertical reader")
    var drags = 0
    while (!hasObject(By.desc(LATER_PAGE)) && drags < MAX_READER_DRAGS) {
        swipe(displayWidth / 2, displayHeight * 3 / 5, displayWidth / 2, displayHeight / 4, READER_DRAG_STEPS)
        waitForIdle()
        drags++
    }
    await(By.desc(LATER_PAGE), "A later reader page after scrolling")
    pressBack()
    await(By.textContains(CHAPTER), "Series page after the reader")
    pressBack()
    await(By.desc("For You"), "For You tab").click()
    val deck = await(By.res(DECK), "For You deck").visibleBounds
    val left = deck.left + deck.width() / 5
    val right = deck.right - deck.width() / 5
    repeat(DECK_SWIPES) { swipeDeckCard(right, left, deck.centerY()) }
    swipeDeckCard(left, right, deck.centerY())
}

private fun UiDevice.swipeDeckCard(fromX: Int, toX: Int, y: Int) {
    val card = deckCard()
    swipe(fromX, y, toX, y, 16)
    check(wait(Until.gone(By.res(card)), TIMEOUT_MS)) { "The For You deck did not advance past $card" }
}

private fun UiDevice.deckCard(): String =
    await(By.res(DECK), "For You deck").findObject(By.res(DECK_CARD))?.resourceName
        ?: error("The For You deck shows no card")

private fun UiDevice.await(selector: BySelector, label: String): UiObject2 =
    wait(Until.findObject(selector), TIMEOUT_MS) ?: error("$label did not appear")
