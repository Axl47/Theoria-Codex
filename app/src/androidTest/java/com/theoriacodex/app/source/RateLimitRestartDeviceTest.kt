package com.theoriacodex.app.source

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.TheoriaApplication
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RateLimitRestartDeviceTest {
    private val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as TheoriaApplication
    private val file = File(application.noBackupFilesDir, "rate_limit_holds.json")

    @Test
    fun aRateLimitIsSavedForTheNextProcess() = runBlocking {
        val outages = application.awaitAppContainer().sources.outages
        outages.recordResponse("https://$HELD/posts.json", 429, mapOf("Retry-After" to listOf("1800")))

        withTimeout(5_000L) { while (!file.exists() || HELD !in file.readText()) delay(20L) }
    }

    @Test
    fun aRateLimitSavedByAnEarlierProcessHoldsFromStartup() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("afterRestart") == "1")
        val outages = application.awaitAppContainer().sources.outages

        assertTrue(outages.isRateLimited("https://$HELD/tags.json"))
    }

    private companion object {
        const val HELD = "held.danbooru.test"
    }
}
