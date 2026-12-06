package com.theoriacodex.app.checks

import android.app.NotificationManager
import android.content.Context
import android.app.job.JobScheduler
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.AppJob
import com.theoriacodex.app.di.TheoriaAppContainerOwner
import com.theoriacodex.data.checks.CheckUnitId
import com.theoriacodex.data.checks.UnitAlert
import com.theoriacodex.data.repository.CreatorFollowsRepository
import com.theoriacodex.data.repository.SeriesUpdateInterval
import com.theoriacodex.data.repository.SettingsRepository
import com.theoriacodex.data.repository.linkCreators
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LinkedCreatorBackgroundCheckDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val primary = CreatorProfile(SourceKey.PIXIV, "Linked Probe Artist", "linked-probe-1", uploadsQuery = "user:linked-probe-1")
    private val alternate = CreatorProfile(SourceKey.GELBOORU, "Linked Probe Alt", "linked-probe-2", uploadsQuery = "linked-probe-2")
    private var counter = 0

    @Test
    fun aLinkedCreatorIsOneNewPostsEntryOneLockedTitleAndOneSkippedEntryThroughJobScheduler() = runBlocking {
        check(context.packageName == "com.theoriacodex.debug")
        shell("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        val container = (context.applicationContext as TheoriaAppContainerOwner).awaitAppContainer()
        val settings = container.data.settingsRepository
        val follows = CreatorFollowsRepository(settings)
        suspend fun unitId() = settings.observeSettings().first().followedCreators.first { it.creator == primary }.let { CheckUnitId("creator:${it.membershipId}") }
        check(settings.observeSettings().first().followedCreators.isEmpty() && container.data.savedSearches.observeSavedSearches().first().isEmpty() && container.series?.repository?.observeFollowedIds()?.first().orEmpty().isEmpty()) {
            "The background job also checks other follows, searches and series on this install; run this test on a clean debug install"
        }
        val originalInterval = settings.observeSettings().first().seriesUpdateInterval
        val originalLock = locked()
        try {
            lock(false)
            manager.cancelAll()
            settings.updateSettings { it.copy(seriesUpdateInterval = SeriesUpdateInterval.HOURS_6) }
            follows.follow(primary, listOf(post(primary, "seed")))
            follows.follow(alternate, listOf(post(alternate, "seed")))
            follows.linkCreators(primary, alternate)
            waitFor("the background check is scheduled") {
                context.getSystemService(JobScheduler::class.java).getPendingJob(AppJob.SERIES_UPDATE.id) != null
            }
            waitFor("the linked creator has one alert") { container.data.unitAlerts.observe().first().containsKey(unitId()) }

            discover(follows, settings)
            runJob()
            waitFor("one New posts notification") { shown(NEW_POSTS) != null }
            waitFor("both members' evidence is consumed") { fixtureFollows(settings).none { it.unannounced } }
            val named = shown(NEW_POSTS)!!.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString()
            assertEquals(1, Regex("Linked Probe Artist").findAll(named).count())
            assertFalse(named.contains("Linked Probe Alt"))

            manager.cancelAll()
            lock(true)
            discover(follows, settings)
            runJob()
            waitFor("a locked New posts notification") { shown(NEW_POSTS) != null }
            waitFor("both members' evidence is consumed") { fixtureFollows(settings).none { it.unannounced } }
            val locked = shown(NEW_POSTS)!!.extras
            assertEquals("New posts", locked.getCharSequence(android.app.Notification.EXTRA_TITLE).toString())
            assertEquals(null, locked.getCharSequence(android.app.Notification.EXTRA_TEXT))

            manager.cancelAll()
            lock(false)
            discover(follows, settings)
            val unit = container.liveUnits(container.data.unitAlerts.observe().first()).units.first { it.id == unitId() }
            val day = 24 * 60 * 60 * 1000L
            val ignoredId = unitId().value
            container.data.uiRestoreRepository.updateUnitAlerts {
                it + (ignoredId to UnitAlert(baselineAt = 0L, witness = unit.witness, pending = 3, since = System.currentTimeMillis() - 31 * day))
            }
            runJob()
            waitFor("one Skipped notification") { shown(SKIPPED) != null }
            waitFor("both members' evidence is consumed") { fixtureFollows(settings).none { it.unannounced } }
            val skipped = shown(SKIPPED)!!.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString()
            assertEquals(1, Regex("Linked Probe Artist").findAll(skipped).count())
            assertFalse(skipped.contains("Linked Probe Alt"))
            assertEquals(null, shown(NEW_POSTS))
            assertNotNull(shown(SKIPPED))
        } finally {
            lock(originalLock)
            manager.cancelAll()
            settings.updateSettings { it.copy(seriesUpdateInterval = originalInterval) }
            val gone = setOf(primary, alternate)
            val alertId = settings.observeSettings().first().followedCreators.firstOrNull { it.creator == primary }?.let { "creator:${it.membershipId}" }
            settings.updateSettings { current ->
                current.copy(
                    followedCreators = current.followedCreators.filter { it.creator !in gone },
                    creatorAliases = current.creatorAliases.filter { group -> group.none { it in gone } },
                )
            }
            container.data.uiRestoreRepository.updateUnitAlerts { alerts -> alerts - setOfNotNull(alertId) }
        }
    }

    private suspend fun fixtureFollows(settings: SettingsRepository) =
        settings.observeSettings().first().followedCreators.filter { it.creator == primary || it.creator == alternate }

    private suspend fun discover(follows: CreatorFollowsRepository, settings: SettingsRepository) {
        follows.recordChecks(
            fixtureFollows(settings).associate { follow ->
                follow.membershipId to listOf(post(follow.creator, "new-${counter++}")) + follow.latestPostIds.map { post(follow.creator, it) }
            },
            System.currentTimeMillis(),
        )
    }

    private fun post(creator: CreatorProfile, id: String) = Post(
        PostId(creator.source, id), ImageRef(null, null, null), null, pageUrl = null, width = null, height = null,
        canonicalTags = emptyList(), rawTags = emptyList(), authorName = creator.displayName, createdAtEpochMs = null,
    )

    private fun locked() = context.getSharedPreferences("app_lock", Context.MODE_PRIVATE).getBoolean("enabled", false)

    private fun lock(enabled: Boolean) =
        context.getSharedPreferences("app_lock", Context.MODE_PRIVATE).edit(commit = true) { putBoolean("enabled", enabled) }

    private fun shown(id: Int) = manager.activeNotifications.firstOrNull { it.id == id && it.tag == null }?.notification

    private suspend fun runJob() {
        val before = finishedJobs()
        shell("cmd jobscheduler run -f ${context.packageName} ${AppJob.SERIES_UPDATE.id}")
        waitFor("the background check finished") { finishedJobs() > before }
    }

    private fun finishedJobs(): Int =
        shell("dumpsys jobscheduler").lines().count { "/${AppJob.SERIES_UPDATE.id} " in it && "app called jobFinished" in it }

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).use { descriptor ->
            java.io.FileInputStream(descriptor.fileDescriptor).use { String(it.readBytes()) }
        }

    private suspend fun waitFor(what: String, timeoutMs: Long = 30_000, condition: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for $what" }
            delay(250)
        }
    }

    private companion object {
        const val NEW_POSTS = 10
        const val SKIPPED = 11
    }
}
