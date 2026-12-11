@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import androidx.media3.common.C
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class HandOverCacheTest {
    @get:Rule val folder = TemporaryFolder()
    private val cache by lazy { SimpleCache(folder.newFolder(), NoOpCacheEvictor(), StandaloneDatabaseProvider(RuntimeEnvironment.getApplication())) }
    private val scope = CoroutineScope(Dispatchers.IO)

    @After fun release() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        cache.release()
    }

    @Test fun `playback opening a range a look-ahead fetch holds cancels that fetch and takes the range once it lets go (ADR 0262)`() {
        val fetch = holdingFetch()
        val playback = HandOverCache(cache) { key -> fetch.takeIf { key == KEY }?.apply { cancel() } }

        val span = playback.startReadWriteNonBlocking(KEY, 0L, C.LENGTH_UNSET.toLong())

        assertNotNull(span)
        assertTrue(fetch.isCompleted)
    }

    @Test fun `a range another writer holds stays busy, and a fetch that never lets go holds a playback binding up once, for at most a second (ADR 0262)`() {
        holdingFetch()
        val stuck = Job()
        assertNull(HandOverCache(cache) { null }.startReadWriteNonBlocking(KEY, 0L, C.LENGTH_UNSET.toLong()))

        val playback = HandOverCache(cache) { stuck }
        val started = System.nanoTime()
        val first = playback.startReadWriteNonBlocking(KEY, 0L, C.LENGTH_UNSET.toLong())
        val recheck = playback.startReadWriteNonBlocking(KEY, 0L, C.LENGTH_UNSET.toLong())

        assertNull(first ?: recheck)
        assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofMillis(HAND_OVER_WAIT_MS * 3 / 2))
    }

    private fun holdingFetch(): Job {
        val held = checkNotNull(cache.startReadWriteNonBlocking(KEY, 0L, C.LENGTH_UNSET.toLong()))
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                cache.releaseHoleSpan(held)
            }
        }
    }
}

private const val KEY = "clip"
