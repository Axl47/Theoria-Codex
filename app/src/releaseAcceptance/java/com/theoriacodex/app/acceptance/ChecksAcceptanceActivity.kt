package com.theoriacodex.app.acceptance

import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.core.content.edit
import com.theoriacodex.app.AppJob
import com.theoriacodex.app.checks.NoticeKind
import com.theoriacodex.app.checks.ShownNotice
import com.theoriacodex.app.checks.SystemUnitNotifier
import com.theoriacodex.app.checks.liveUnits
import com.theoriacodex.app.di.TheoriaAppContainer
import com.theoriacodex.app.di.TheoriaAppContainerOwner
import com.theoriacodex.app.media.APP_LOCK_ENABLED_KEY
import com.theoriacodex.app.media.appLockOn
import com.theoriacodex.app.media.appLockPreferences
import com.theoriacodex.data.checks.UnitAlert
import com.theoriacodex.data.checks.UnitAlertRules
import com.theoriacodex.data.repository.CheckResult
import com.theoriacodex.data.repository.CreatorFollowsRepository
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.SeriesUpdateInterval
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.data.repository.linkCreators
import com.theoriacodex.data.repository.unlinkCreator
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

class ChecksAcceptanceActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runAcceptancePhase("Background checks", setOf("seed", "open", "lock", "locked", "ignore", "skipped", "clean")) { _, phase ->
            val container = (application as TheoriaAppContainerOwner).awaitAppContainer()
            ChecksPhases(applicationContext, container).run(phase)
        }
    }
}

private class ChecksPhases(private val context: Context, private val container: TheoriaAppContainer) {
    private val settings = container.data.settingsRepository
    private val uiRestore = container.data.uiRestoreRepository
    private val follows = CreatorFollowsRepository(settings)
    private val notifier = SystemUnitNotifier(context)
    private val remembered = context.getSharedPreferences("checks_acceptance", Context.MODE_PRIVATE)

    suspend fun run(phase: String) = when (phase) {
        "seed" -> seed()
        "open" -> verifyNamed(notice(NoticeKind.NEW_POSTS))
        "lock" -> {
            clearNotices()
            lock(true)
            discover(phase)
        }
        "locked" -> {
            val notice = notice(NoticeKind.NEW_POSTS)
            check(notice.title == "New posts" && notice.text == null) { "locked notice was $notice" }
        }
        "ignore" -> {
            clearNotices()
            lock(false)
            ignore()
            discover(phase)
        }
        "skipped" -> {
            val notice = notice(NoticeKind.SKIPPED)
            verifyNamed(notice)
            check(notice.count == 1) { "skipped notice was $notice" }
            check(notifier.showing().none { it.kind == NoticeKind.NEW_POSTS }) { "an ignored creator was announced: ${notifier.showing()}" }
            check(fixtureFollows().all { it.attemptedAtEpochMs == null }) { "a check requested a fixture creator" }
        }
        else -> clean()
    }

    private suspend fun seed() {
        clean()
        remembered.edit(commit = true) {
            putString(INTERVAL, settings.observeSettings().first().seriesUpdateInterval.name)
            putBoolean(LOCKED, appLockOn(context))
        }
        checkEvery(SeriesUpdateInterval.OFF)
        waitFor("the scheduled check to be cancelled") { pendingCheck() == null }
        lock(false)
        listOf(primary, linked).forEach { follows.follow(it, listOf(post(it, "checks-seed"))) }
        follows.linkCreators(primary, linked)
        discover("open")
        checkEvery(SeriesUpdateInterval.HOURS_6)
        waitFor("the check to be scheduled") { pendingCheck() != null }
    }

    private suspend fun clean() {
        val alerts = fixtureFollows().mapTo(HashSet()) { "creator:${it.membershipId}" }
        follows.unlinkCreator(linked)
        follows.unfollow(listOf(primary, linked))
        uiRestore.updateUnitAlerts { it - alerts }
        clearNotices()
        val interval = SeriesUpdateInterval.entries.firstOrNull { it.name == remembered.getString(INTERVAL, null) } ?: return
        checkEvery(interval)
        lock(remembered.getBoolean(LOCKED, false))
        remembered.edit(commit = true) { clear() }
    }

    private suspend fun discover(phase: String) {
        val now = System.currentTimeMillis()
        val results = fixtureFollows().associate { follow ->
            val found = if (follow.creator.followKey() == linked.followKey()) listOf("checks-$phase") else emptyList()
            follow.membershipId to CheckResult((found + follow.marks.latestPostIds).map { post(follow.creator, it) }, now)
        }
        follows.recordChecks(results, now)
    }

    private suspend fun ignore() {
        val members = fixtureFollows().mapTo(HashSet()) { it.membershipId }
        val unit = container.liveUnits(container.data.unitAlerts.observe().first()).units.single { unit -> unit.members.any { it.key in members } }
        val since = System.currentTimeMillis() - UnitAlertRules.IGNORED_AFTER_MS
        uiRestore.updateUnitAlerts { alerts ->
            val alert = alerts[unit.id.value] ?: UnitAlert()
            alerts + (unit.id.value to alert.copy(pending = UnitAlertRules.IGNORED_NOTIFICATIONS, since = since, witness = unit.witness))
        }
    }

    private suspend fun fixtureFollows(): List<FollowedCreator> {
        val fixtures = setOf(primary.followKey(), linked.followKey())
        return settings.observeSettings().first().followedCreators.filter { it.creator.followKey() in fixtures }
    }

    private suspend fun notice(kind: NoticeKind): ShownNotice {
        waitFor("a $kind notice") { notifier.showing().any { it.kind == kind } }
        return notifier.showing().single { it.kind == kind }
    }

    private fun verifyNamed(notice: ShownNotice) {
        val text = notice.text.orEmpty()
        check(Regex(primary.displayName).findAll(text).count() == 1 && linked.displayName !in text) { "notice was $notice" }
    }

    private suspend fun clearNotices() {
        context.getSystemService(NotificationManager::class.java).cancelAll()
        waitFor("the notices to clear") { notifier.showing().isEmpty() }
    }

    private suspend fun checkEvery(interval: SeriesUpdateInterval) = settings.updateSettings { it.copy(seriesUpdateInterval = interval) }

    private fun lock(enabled: Boolean) = appLockPreferences(context).edit(commit = true) { putBoolean(APP_LOCK_ENABLED_KEY, enabled) }

    private fun pendingCheck() = context.getSystemService(JobScheduler::class.java).getPendingJob(AppJob.SERIES_UPDATE.id)
}

private suspend fun waitFor(what: String, met: () -> Boolean) {
    val deadline = System.nanoTime() + WAIT_NS
    while (!met()) {
        check(System.nanoTime() < deadline) { "timed out waiting for $what" }
        delay(250)
    }
}

private fun post(creator: CreatorProfile, id: String) = Post(
    id = PostId(creator.source, id),
    preview = ImageRef(null, null, null),
    full = null,
    pageUrl = null,
    width = null,
    height = null,
    canonicalTags = emptyList(),
    rawTags = emptyList(),
    authorName = creator.displayName,
    createdAtEpochMs = null,
)

private val primary = CreatorProfile(SourceKey.PIXIV, "Checks Fixture Artist", "checks-fixture-1", uploadsQuery = "user:checks-fixture-1")
private val linked = CreatorProfile(SourceKey.GELBOORU, "Checks Fixture Linked", "checks-fixture-2", uploadsQuery = "checks-fixture-2")
private const val INTERVAL = "interval"
private const val LOCKED = "locked"
private const val WAIT_NS = 30_000_000_000L
