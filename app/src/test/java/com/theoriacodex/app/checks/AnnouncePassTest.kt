package com.theoriacodex.app.checks

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.series.StoredOnly
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.checks.SeriesArrival
import com.theoriacodex.data.checks.SeriesCheckInput
import com.theoriacodex.data.checks.UnitAlerts
import com.theoriacodex.data.repository.CheckResult
import com.theoriacodex.data.repository.CreatorFollowsRepository
import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.data.repository.InMemoryUiRestoreRepository
import com.theoriacodex.data.repository.SavedSearchNewPosts
import com.theoriacodex.data.repository.SeriesUpdate
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.title
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import com.theoriacodex.data.checks.CheckUnitId
import com.theoriacodex.data.checks.CheckedUnit
import com.theoriacodex.data.repository.linkCreators
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AnnouncePassTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val settings = InMemorySettingsRepository()
    private val uiRestore = InMemoryUiRestoreRepository()
    private val alerts = UnitAlerts(uiRestore)
    private val creators = CreatorFollowsRepository(settings)
    private val artist = CreatorProfile(SourceKey.PIXIV, "Private Artist", "1", uploadsQuery = "user:1")
    private val day = 24 * 60 * 60 * 1000L
    private var counter = 0

    private val pass = AnnouncePass(
        SystemUnitNotifier(context),
        alerts,
        { current -> buildUnits(emptyList(), settings.observeSettings().first().followedCreators, settings.observeSettings().first().creatorAliases, emptyList(), uiRestore.observeSavedSearchNewPosts().first(), current) },
        null,
        settings,
        uiRestore,
    )

    private fun post(id: String): Post = testPost(sourcePostId = id)

    private fun lock(enabled: Boolean) =
        context.getSharedPreferences("app_lock", Context.MODE_PRIVATE).edit(commit = true) { putBoolean("enabled", enabled) }

    private suspend fun follow() {
        creators.follow(artist, listOf(post("seed")))
        alerts.sync(buildUnits(emptyList(), settings.observeSettings().first().followedCreators, settings.observeSettings().first().creatorAliases, emptyList(), uiRestore.observeSavedSearchNewPosts().first(), emptyMap()).units, 0L)
    }

    private suspend fun arrive(at: Long) {
        val id = settings.observeSettings().first().followedCreators.single().membershipId
        val latest = settings.observeSettings().first().followedCreators.single().marks.latestPostIds.map { post(it) }
        creators.recordChecks(mapOf(id to CheckResult(listOf(post("p${counter++}")) + latest, at)), at)
    }

    private fun showing() = manager.activeNotifications.map { it.id to it.notification }

    private fun Notification.text() = listOfNotNull(
        extras.getCharSequence(Notification.EXTRA_TITLE), extras.getCharSequence(Notification.EXTRA_TEXT), extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
    ).joinToString("|")

    @Test
    fun `linking two followed creators changes nothing else yet leaves one unit, one alert and one notification naming the creator once (ADR 0251)`() = runBlocking {
        lock(false)
        val other = CreatorProfile(SourceKey.IWARA, "Alt Name", "2", uploadsQuery = "user:2")
        fun postOf(creator: CreatorProfile, id: String) = testPost(source = creator.source, sourcePostId = id)
        creators.follow(artist, listOf(postOf(artist, "seed")))
        creators.follow(other, listOf(postOf(other, "seed2")))
        suspend fun units(): List<CheckedUnit> {
            val current = settings.observeSettings().first()
            return buildUnits(emptyList(), current.followedCreators, current.creatorAliases, emptyList(), uiRestore.observeSavedSearchNewPosts().first(), emptyMap()).units
        }
        alerts.sync(units(), 0L)
        assertEquals(2, alerts.observe().first().size)

        creators.linkCreators(other, artist)
        assertEquals(1, units().size)
        alerts.sync(units(), 0L)
        val follows = settings.observeSettings().first().followedCreators
        assertEquals(setOf(CheckUnitId("creator:${follows.first { it.creator == other }.membershipId}")), alerts.observe().first().keys)

        creators.recordChecks(follows.associate { it.membershipId to CheckResult(listOf(postOf(it.creator, "n-${it.membershipId}")) + it.marks.latestPostIds.map { id -> postOf(it.creator, id) }, day) }, day)
        assertTrue(settings.observeSettings().first().followedCreators.all { it.marks.unannounced })
        pass.run(day)
        assertTrue(settings.observeSettings().first().followedCreators.none { it.marks.unannounced })
        val text = showing().single().second.text()
        assertTrue(text.contains("Alt Name"))
        assertFalse(text.contains("Private Artist"))
        assertEquals(1, alerts.observe().first().values.single().pending)
    }

    private suspend fun ignoredLinkedCreatorSkipped(locked: Boolean): Notification {
        lock(false)
        val other = CreatorProfile(SourceKey.IWARA, "Alt Name", "2", uploadsQuery = "user:2")
        fun postOf(creator: CreatorProfile, id: String) = testPost(source = creator.source, sourcePostId = id)
        creators.follow(artist, listOf(postOf(artist, "seed")))
        creators.follow(other, listOf(postOf(other, "seed2")))
        creators.linkCreators(artist, other)
        suspend fun arriveLinked(at: Long) {
            val follows = settings.observeSettings().first().followedCreators
            creators.recordChecks(follows.associate { it.membershipId to CheckResult(listOf(postOf(it.creator, "n${counter++}")) + it.marks.latestPostIds.map { id -> postOf(it.creator, id) }, at) }, at)
        }
        val current = settings.observeSettings().first()
        alerts.sync(buildUnits(emptyList(), current.followedCreators, current.creatorAliases, emptyList(), uiRestore.observeSavedSearchNewPosts().first(), emptyMap()).units, 0L)
        listOf(1L, 2L, 3L).forEach { arriveLinked(it * day); pass.run(it * day) }
        manager.cancelAll()
        lock(locked)
        arriveLinked(40 * day)
        pass.run(40 * day)
        return showing().single().second
    }

    @Test
    fun `a linked creator the owner ignored is one Skipped entry naming it once (ADR 0251)`() = runBlocking {
        val skipped = ignoredLinkedCreatorSkipped(locked = false)
        assertTrue(skipped.text().contains("1 skipped"))
        assertEquals("Private Artist", skipped.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
        assertFalse(skipped.text().contains("Alt Name"))
    }

    @Test
    fun `an ignored linked creator shows only a title under the app lock (ADR 0251)`() = runBlocking {
        assertEquals("Skipped updates", ignoredLinkedCreatorSkipped(locked = true).text())
    }

    @Test
    fun `a discovery is announced once in one New posts notification naming the creator (ADR 0250)`() = runBlocking {
        lock(false)
        follow()
        arrive(day)

        pass.run(day)
        assertEquals(1, showing().size)
        assertTrue(showing().single().second.text().contains("Private Artist"))

        manager.cancelAll()
        pass.run(2 * day)
        assertTrue(showing().isEmpty())
    }

    @Test
    fun `three counted notifications over thirty days leave a creator in the one Skipped entry and a comeback still notifies (ADR 0250)`() = runBlocking {
        lock(false)
        follow()
        listOf(1L, 2L, 3L).forEach { arrive(it * day); pass.run(it * day) }
        manager.cancelAll()

        arrive(40 * day)
        pass.run(40 * day)
        val skipped = showing()
        assertEquals(1, skipped.size)
        assertTrue(skipped.single().second.text().contains("1 skipped"))
        assertFalse(skipped.single().second.text().contains("New posts"))

        arrive(130 * day)
        pass.run(130 * day)
        assertTrue(showing().any { it.second.text().contains("Private Artist") && it.second.text().contains("New posts") })
        assertTrue(showing().none { it.second.text().contains("skipped") })
    }

    @Test
    fun `with the app lock on neither notification carries a name, count or kind (ADR 0250)`() = runBlocking {
        lock(true)
        follow()
        arrive(day)
        pass.run(day)
        val announced = showing().single().second
        assertEquals("New posts", announced.text())

        manager.cancelAll()
        lock(false)
        listOf(2L, 3L, 4L).forEach { arrive(it * day); pass.run(it * day) }
        manager.cancelAll()
        lock(true)
        arrive(40 * day)
        pass.run(40 * day)
        assertEquals("Skipped updates", showing().single().second.text())
    }

    @Test
    fun `a notification nobody could see leaves the discovery to announce later and counts nothing (ADR 0250)`() = runBlocking {
        lock(false)
        follow()
        arrive(day)
        shadowOf(manager).setNotificationsEnabled(false)

        pass.run(day)
        assertTrue(showing().isEmpty())
        assertEquals(0, alerts.observe().first().values.single().pending)

        shadowOf(manager).setNotificationsEnabled(true)
        pass.run(2 * day)
        assertEquals(1, showing().size)
        assertEquals(1, alerts.observe().first().values.single().pending)
    }

    @Test
    fun `many creators discovered together share one New posts notification that credits every one (ADR 0250)`() = runBlocking {
        lock(false)
        (1..100).forEach { creators.follow(CreatorProfile(SourceKey.PIXIV, "Artist $it", "$it", uploadsQuery = "user:$it"), listOf(post("seed$it"))) }
        alerts.sync(buildUnits(emptyList(), settings.observeSettings().first().followedCreators, settings.observeSettings().first().creatorAliases, emptyList(), uiRestore.observeSavedSearchNewPosts().first(), emptyMap()).units, 0L)
        val follows = settings.observeSettings().first().followedCreators
        creators.recordChecks(follows.associate { it.membershipId to CheckResult(listOf(post("new-${it.creator.profileId}"), post("seed${it.creator.profileId}")), day) }, day)

        pass.run(day)
        assertEquals(1, showing().size)
        assertTrue(showing().single().second.text().contains("+92 more"))
        assertEquals(100, alerts.observe().first().values.count { it.pending == 1 })
    }

    @Test
    fun `an aggregate that is still showing keeps naming creators announced earlier that are still unread (ADR 0250)`() = runBlocking {
        lock(false)
        val other = CreatorProfile(SourceKey.PIXIV, "Other Artist", "2", uploadsQuery = "user:2")
        creators.follow(artist, listOf(post("seed")))
        creators.follow(other, listOf(post("seed2")))
        alerts.sync(buildUnits(emptyList(), settings.observeSettings().first().followedCreators, settings.observeSettings().first().creatorAliases, emptyList(), uiRestore.observeSavedSearchNewPosts().first(), emptyMap()).units, 0L)
        val follows = settings.observeSettings().first().followedCreators.associateBy { it.creator.profileId }
        creators.recordChecks(mapOf(follows.getValue("1").membershipId to CheckResult(listOf(post("a1"), post("seed")), day)), day)
        pass.run(day)
        creators.recordChecks(mapOf(follows.getValue("2").membershipId to CheckResult(listOf(post("b1"), post("seed2")), 2 * day)), 2 * day)
        pass.run(2 * day)
        val text = showing().single().second.text()
        assertTrue(text.contains("Other Artist") && text.contains("Private Artist"))
    }

    @Test
    fun `the pass posts, reads and cancels only through its notifier (ADR 0250)`() = runBlocking {
        lock(false)
        val series = Series(SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/series/a"), "Series")
        val chapter = StoredSeriesEntry(SeriesEntry("/c/1", "Chapter 1", 1f), 0, day)
        val notifier = RecordingNotifier()
        suspend fun units() = settings.observeSettings().first().let { current ->
            buildUnits(listOf(SeriesCheckInput(series.id, series.title, 0, listOf(SeriesArrival(day, read = false)))), current.followedCreators, current.creatorAliases, emptyList(), SavedSearchNewPosts(), alerts.observe().first())
        }
        val recorded = AnnouncePass(notifier, alerts, { units() }, StoredOnly(StoredSeries(series, followed = true), listOf(chapter)), settings, uiRestore)
        creators.follow(artist, listOf(post("seed")))
        alerts.sync(units().units, 0L)
        arrive(day)

        recorded.run(day)
        assertEquals(listOf("series Series: Chapter 1", "new posts Private Artist", "cancel skipped"), notifier.takeCalls())

        uiRestore.updateUnitAlerts { stored -> stored.mapValues { it.value.copy(pending = 3) } }
        recorded.run(40 * day)
        assertEquals(listOf("skipped Series, Private Artist", "cancel series ${series.id}"), notifier.takeCalls())

        recorded.run(40 * day)
        assertEquals(listOf("read"), notifier.takeCalls())

        notifier.skippedCount = 1
        recorded.run(40 * day)
        assertEquals(listOf("read", "skipped Series, Private Artist"), notifier.takeCalls())
        assertTrue(showing().isEmpty())
    }

    private class RecordingNotifier : UnitNotifier {
        private val calls = mutableListOf<String>()
        var skippedCount: Int? = null

        fun takeCalls(): List<String> = calls.toList().also { calls.clear() }

        override suspend fun postSeries(updates: List<SeriesUpdate>): Set<SeriesId> {
            updates.forEach { update -> calls += "series ${update.series.title}: ${update.newEntries.joinToString { it.title }}" }
            return updates.mapTo(HashSet()) { it.series.id }
        }

        override suspend fun postNewPosts(units: List<CheckedUnit>, carried: List<CheckedUnit>): Set<CheckUnitId> {
            calls += "new posts ${units.joinToString { it.title }}"
            return units.mapTo(HashSet()) { it.id }
        }

        override suspend fun postSkipped(members: List<CheckedUnit>): Boolean {
            calls += "skipped ${members.joinToString { it.title }}"
            skippedCount = members.size
            return true
        }

        override fun cancelSkipped() {
            calls += "cancel skipped"
        }

        override fun cancelSeries(key: String) {
            calls += "cancel series $key"
        }

        override fun showing(): List<ShownNotice> {
            calls += "read"
            return listOfNotNull(skippedCount?.let { ShownNotice(NoticeKind.SKIPPED, "$it skipped", null, it) })
        }
    }
}
