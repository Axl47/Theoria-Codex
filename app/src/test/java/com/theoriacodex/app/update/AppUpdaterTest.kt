package com.theoriacodex.app.update

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppUpdaterTest {
    @get:Rule val temporary = TemporaryFolder()

    private val harness by lazy { UpdateHarness(temporary.root) }
    private val release get() = harness.release
    private val newer get() = harness.newer

    @Test
    fun `a skipped release stays hidden until a newer one appears`() = runTest {
        val updater = harness.updater(backgroundScope)
        harness.feed.serve(release)
        updater.skip(release)

        assertNull(updater.checkForEligibleUpdate().getOrThrow())

        harness.feed.serve(newer, release)
        harness.now += DiscoveryPolicy.SUCCESS_COOLDOWN_MS + 1L
        assertEquals(newer, updater.checkForEligibleUpdate().getOrThrow())
        assertNull(harness.store.snapshot.ignoredReleaseId)
    }

    @Test
    fun `remind later hides the release for a day`() = runTest {
        val updater = harness.updater(backgroundScope)
        harness.feed.serve(release)
        updater.remindLater(release)

        assertNull(updater.checkForEligibleUpdate().getOrThrow())

        harness.now += REMIND_LATER_WINDOW_MS + 1L
        assertEquals(release, updater.checkForEligibleUpdate().getOrThrow())
        assertNull(harness.store.snapshot.remindLaterReleaseId)
    }

    @Test
    fun `a Skip stored while a check clears an old decision survives and keeps the release hidden (ADR 0237)`() = runTest {
        harness.publish(release)
        val updater = harness.updater(backgroundScope)
        updater.checkForEligibleUpdate()
        harness.store.snapshot = harness.store.snapshot.copy(ignoredReleaseId = release.releaseId - 1)
        val resume = CompletableDeferred<Unit>()
        harness.store.beforeWrite = {
            harness.store.beforeWrite = {}
            resume.await()
        }
        val check = async { updater.checkForEligibleUpdate().getOrThrow() }
        runCurrent()

        updater.skip(release)
        resume.complete(Unit)

        assertNull(check.await())
        assertEquals(release.releaseId, harness.store.snapshot.ignoredReleaseId)
    }

    @Test
    fun `downloading a release withdraws the decisions that hid it`() = runTest {
        harness.publish(release)
        harness.store.snapshot = harness.store.snapshot.copy(
            ignoredReleaseId = release.releaseId,
            remindLaterReleaseId = release.releaseId,
            remindLaterUntilEpochMs = Long.MAX_VALUE,
        )

        val updater = harness.updater(backgroundScope)
        updater.reconcile()
        updater.download(release)
        runCurrent()

        assertNull(harness.store.snapshot.ignoredReleaseId)
        assertNull(harness.store.snapshot.remindLaterReleaseId)
        assertNull(harness.store.snapshot.remindLaterUntilEpochMs)
    }

    @Test
    fun `an installed release is recorded as seen and is not offered`() = runTest {
        harness.publish(release)
        harness.installed = release.versionCode
        harness.store.snapshot = harness.store.snapshot.withPendingTarget(release.key)

        assertNull(harness.updater(backgroundScope).checkForEligibleUpdate().getOrThrow())

        assertEquals(release.releaseId, harness.store.snapshot.lastSeenReleaseId)
        assertNull(harness.pendingTarget())
    }

    @Test
    fun `the installed version promotes its pending notes before a failing check`() = runTest {
        val notes = release.installationNotes(fromVersionCode = 10)
        harness.installed = release.versionCode
        harness.store.snapshot = UpdateStateSnapshot(pendingPostInstallChangelog = notes)
            .withPendingTarget(release.key)
        harness.feed.answer = { throw IOException("offline") }
        val updater = harness.updater(backgroundScope)

        assertTrue(updater.checkForEligibleUpdate().isFailure)

        assertEquals(notes, harness.store.snapshot.lastInstalledChangelog)
        assertEquals(release.releaseId, harness.store.snapshot.lastSeenReleaseId)
        assertEquals(InstalledNotes(unseen = notes, latest = notes), updater.installedNotes.value)
        assertNull(harness.pendingTarget())
    }

    @Test
    fun `notes of a version that was skipped past are discarded without promotion`() = runTest {
        val previous = release.installationNotes(fromVersionCode = 9)
        harness.installed = newer.versionCode + 1
        harness.store.snapshot = UpdateStateSnapshot(
            pendingPostInstallChangelog = newer.installationNotes(fromVersionCode = 11),
            lastInstalledChangelog = previous,
        ).withPendingTarget(newer.key)
        val updater = harness.updater(backgroundScope)

        updater.checkForEligibleUpdate()

        assertNull(harness.store.snapshot.pendingPostInstallChangelog)
        assertEquals(previous, harness.store.snapshot.lastInstalledChangelog)
        assertEquals(InstalledNotes(latest = previous), updater.installedNotes.value)
        assertNull(harness.pendingTarget())
    }

    @Test
    fun `dismissing installed notes leaves notes stored for a later install`() = runTest {
        val notes = release.installationNotes(fromVersionCode = 10)
        harness.installed = release.versionCode
        harness.store.snapshot = UpdateStateSnapshot(pendingPostInstallChangelog = notes)
        val updater = harness.updater(backgroundScope)
        updater.releaseHistory()
        val later = newer.installationNotes(fromVersionCode = release.versionCode)
        harness.store.snapshot = harness.store.snapshot.copy(pendingPostInstallChangelog = later)

        updater.dismissInstalledNotes(notes)
        assertEquals(later, harness.store.snapshot.pendingPostInstallChangelog)

        updater.dismissInstalledNotes(later)
        assertEquals(later, harness.store.snapshot.pendingPostInstallChangelog)

        harness.installed = newer.versionCode
        updater.reconcile()
        updater.dismissInstalledNotes(later)
        assertNull(harness.store.snapshot.pendingPostInstallChangelog)
        assertNull(updater.installedNotes.value.unseen)
    }

    @Test
    fun `the highest version is chosen before Skip applies and an older release never takes its place (ADR 0237)`() = runTest {
        val skipped = sampleRemote(releaseId = 801L, versionCode = 13, publishedAtEpochMs = 1L)
        val olderButNewerPublished = sampleRemote(releaseId = 802L, versionCode = 12, publishedAtEpochMs = 9L)
        harness.feed.serve(olderButNewerPublished, skipped)
        val updater = harness.updater(backgroundScope)

        assertEquals(skipped, updater.checkForEligibleUpdate().getOrNull())
        updater.skip(skipped)

        assertNull(updater.checkForEligibleUpdate().getOrNull())
        assertEquals(skipped, updater.checkNow().getOrNull())
        assertEquals(
            sampleRemote(releaseId = 804L, versionCode = 13, publishedAtEpochMs = 2L),
            listOf(
                sampleRemote(releaseId = 803L, versionCode = 13, publishedAtEpochMs = 2L),
                sampleRemote(releaseId = 804L, versionCode = 13, publishedAtEpochMs = 2L),
                skipped,
            ).newestRelease(),
        )
    }
}
