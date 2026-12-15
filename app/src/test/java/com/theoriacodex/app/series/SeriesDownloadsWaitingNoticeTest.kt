package com.theoriacodex.app.series

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.data.repository.QueuedChapter
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SeriesDownloadsWaitingNoticeTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val manager = application.getSystemService(NotificationManager::class.java)
    private val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/series/a")

    @Test
    fun `each lane's notice follows its waiting chapters, one left by an earlier run is cleared, and a dismissed one stays away until its lane changes (ADR 0292)`() = runBlocking {
        showDownloadsWaiting(application, automatic = true, waiting = 3, series = null, locked = false)
        val waiting = flow {
            emit(lanes(user = 1))
            assertEquals(mapOf("user" to "1 download waiting · Extension unavailable"), notices())

            manager.cancel(laneTag(automatic = false), DOWNLOADS_WAITING_NOTIFICATION_ID)
            emit(lanes(user = 1, automatic = 2))
            assertEquals(mapOf("automatic" to "2 downloads waiting · Extension unavailable"), notices())

            emit(lanes(user = 2, automatic = 2))
            assertEquals(setOf("user", "automatic"), notices().keys)
            emit(emptyMap())
            assertEquals(emptyMap<String, String>(), notices())
        }

        followDownloadsWaiting(application, waiting) { Series(it, "Series") }
    }

    private fun lanes(user: Int = 0, automatic: Int = 0) =
        mapOf(false to user, true to automatic).mapValues { (lane, count) -> (1..count).map { QueuedChapter(id, "/c/$it", lane) } }

    private fun notices() = manager.activeNotifications.associate { it.tag to it.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString() }
}
