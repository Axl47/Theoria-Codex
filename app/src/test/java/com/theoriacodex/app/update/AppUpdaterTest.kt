package com.theoriacodex.app.update

import android.content.Context
import android.content.ContextWrapper
import java.io.File
import java.io.IOException
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppUpdaterTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `eligible update emits awaiting user choice`() = runTest {
        val feed = ScriptedFeed()
        val store = FakeUpdateStateStore()
        var nowMs = 1_000L
        val updater = buildUpdater(
            feedClient = feed,
            stateStore = store,
            nowProvider = { nowMs },
            installedVersionCode = 10,
        )
        val remote = sampleRemote(releaseId = 100, versionCode = 11)
        feed.serve(remote)

        val states = mutableListOf<StartupUpdateState>()
        val result = updater.checkForEligibleUpdate { state -> states += state }

        assertEquals(remote.releaseId, result.getOrNull()?.releaseId)
        assertTrue(states.first() is StartupUpdateState.Checking)
        assertTrue(states.last() is StartupUpdateState.AwaitingUserChoice)
    }

    @Test
    fun `no skips same release until newer`() = runTest {
        var nowMs = 1_000L
        val feed = ScriptedFeed()
        val store = FakeUpdateStateStore()
        val updater = buildUpdater(
            feedClient = feed,
            stateStore = store,
            nowProvider = { nowMs },
            installedVersionCode = 10,
        )

        val remoteV1 = sampleRemote(releaseId = 101, versionCode = 11)
        feed.serve(remoteV1)
        updater.onUserChoseNo(remoteV1)
        assertEquals(1, store.transactionCount)

        val sameRelease = updater.checkForEligibleUpdate { }
        assertNull(sameRelease.getOrNull())

        val remoteV2 = sampleRemote(releaseId = 102, versionCode = 12)
        feed.serve(remoteV2)
        nowMs += DiscoveryPolicy.SUCCESS_COOLDOWN_MS + 1L
        val newerRelease = updater.checkForEligibleUpdate { }
        assertEquals(102L, newerRelease.getOrNull()?.releaseId)
    }

    @Test
    fun `remind later suppresses prompt within window and re-prompts after expiry`() = runTest {
        val feed = ScriptedFeed()
        val store = FakeUpdateStateStore()
        var nowMs = 5_000L
        val updater = buildUpdater(
            feedClient = feed,
            stateStore = store,
            nowProvider = { nowMs },
            installedVersionCode = 10,
        )
        val remote = sampleRemote(releaseId = 103, versionCode = 11)
        feed.serve(remote)

        updater.onUserChoseRemindLater(remote, nowEpochMs = nowMs)

        val withinWindow = updater.checkForEligibleUpdate { }
        assertNull(withinWindow.getOrNull())

        nowMs += REMIND_LATER_WINDOW_MS + 1L
        val afterExpiry = updater.checkForEligibleUpdate { }
        assertEquals(103L, afterExpiry.getOrNull()?.releaseId)
    }

    @Test
    fun `yes clears matching deferrals`() = runTest {
        val feed = ScriptedFeed()
        val store = FakeUpdateStateStore().apply {
            snapshot = snapshot.copy(
                ignoredReleaseId = 201L,
                remindLaterReleaseId = 201L,
                remindLaterUntilEpochMs = 999_999L,
            )
        }
        val updater = buildUpdater(
            feedClient = feed,
            stateStore = store,
            nowProvider = { 1_000L },
            installedVersionCode = 10,
        )

        updater.onUserChoseYes(sampleRemote(releaseId = 201, versionCode = 12))

        val snapshot = store.snapshot()
        assertNull(snapshot.ignoredReleaseId)
        assertNull(snapshot.remindLaterReleaseId)
        assertNull(snapshot.remindLaterUntilEpochMs)
    }

    @Test
    fun `newer release clears stale prompt decisions before prompting`() = runTest {
        val feed = ScriptedFeed()
        val store = FakeUpdateStateStore().apply {
            snapshot = snapshot.copy(
                ignoredReleaseId = 301L,
                remindLaterReleaseId = 301L,
                remindLaterUntilEpochMs = 999_999L,
            )
        }
        val updater = buildUpdater(
            feedClient = feed,
            stateStore = store,
            nowProvider = { 1_000L },
            installedVersionCode = 10,
        )
        val newer = sampleRemote(releaseId = 302L, versionCode = 12)
        feed.serve(newer)

        val result = updater.checkForEligibleUpdate { }

        assertEquals(newer, result.getOrNull())
        assertNull(store.snapshot().ignoredReleaseId)
        assertNull(store.snapshot().remindLaterReleaseId)
        assertNull(store.snapshot().remindLaterUntilEpochMs)
    }

    @Test
    fun `installed release records last seen and clears pending install`() = runTest {
        val feed = ScriptedFeed()
        val store = FakeUpdateStateStore().apply {
            setPendingInstall(releaseId = 401L, versionCode = 12)
        }
        val updater = buildUpdater(
            feedClient = feed,
            stateStore = store,
            nowProvider = { 1_000L },
            installedVersionCode = 12,
        )
        val installed = sampleRemote(releaseId = 401L, versionCode = 12)
        feed.serve(installed)
        val states = mutableListOf<StartupUpdateState>()

        val result = updater.checkForEligibleUpdate(states::add)

        assertNull(result.getOrNull())
        assertTrue(states.last() is StartupUpdateState.NoUpdate)
        assertEquals(401L, store.snapshot().lastSeenReleaseId)
        assertNull(store.snapshot().pendingInstallReleaseId)
        assertNull(store.snapshot().pendingInstallVersionCode)
    }

    @Test
    fun `retry clears pending state when downloaded apk is missing`() = runTest {
        val context = TempFilesContext(tempFolder.newFolder("missing-apk"))
        val store = FakeUpdateStateStore().apply {
            setPendingInstall(releaseId = 501L, versionCode = 13)
        }
        val updater = buildUpdater(
            feedClient = ScriptedFeed(),
            stateStore = store,
            nowProvider = { 1_000L },
            installedVersionCode = 12,
            context = context,
        )

        val outcome = updater.retryPendingInstall(sampleRemote(501L, 13)) { }

        assertTrue(outcome is StartupUpdateOutcome.ContinueToAppWithError)
        assertNull(store.snapshot().pendingInstallReleaseId)
        assertNull(store.snapshot().pendingInstallVersionCode)
    }

    @Test
    fun `unknown sources retry preserves pending install for a later retry`() = runTest {
        val context = TempFilesContext(tempFolder.newFolder("unknown-sources"))
        val store = FakeUpdateStateStore().apply {
            setPendingInstall(releaseId = 601L, versionCode = 14)
        }
        val updater = buildUpdater(
            feedClient = ScriptedFeed(),
            stateStore = store,
            nowProvider = { 1_000L },
            installedVersionCode = 12,
            context = context,
            installer = object : ApkInstaller {
                override fun launchInstaller(apkFile: File): Result<Unit> {
                    return Result.failure(UnknownSourcesPermissionRequiredException())
                }
            },
        )
        val outputFile = ApkDownloadManager(
            context = context,
            outputFileName = "theoria-codex-main.apk",
        ).outputFile()
        outputFile.parentFile?.mkdirs()
        outputFile.writeBytes(byteArrayOf(1, 2, 3))
        val states = mutableListOf<StartupUpdateState>()

        val outcome = updater.retryPendingInstall(sampleRemote(601L, 14), states::add)

        assertTrue(outcome is StartupUpdateOutcome.AwaitingUnknownSources)
        assertTrue(states.last() is StartupUpdateState.Installing)
        assertEquals(601L, store.snapshot().pendingInstallReleaseId)
        assertEquals(14, store.snapshot().pendingInstallVersionCode)
    }

    @Test
    fun `canceled installer remains pending and does not claim the release was installed`() = runTest {
        val context = TempFilesContext(tempFolder.newFolder("cancelled-installer"))
        val store = FakeUpdateStateStore().apply {
            setPendingInstall(releaseId = 701L, versionCode = 15)
        }
        val installedVersionCode = 14
        val feed = ScriptedFeed()
        val updater = buildUpdater(
            feedClient = feed,
            stateStore = store,
            nowProvider = { 1_000L },
            installedVersionCode = installedVersionCode,
            installedVersionCodeProvider = { installedVersionCode },
            context = context,
        )
        writeUpdateFile(context)
        val remote = sampleRemote(releaseId = 701L, versionCode = 15)

        val outcome = updater.retryPendingInstall(remote) { }

        assertTrue(outcome is StartupUpdateOutcome.InstallerLaunched)
        val launchedSnapshot = store.snapshot()
        assertEquals(701L, launchedSnapshot.pendingInstallReleaseId)
        assertEquals(15, launchedSnapshot.pendingInstallVersionCode)
        assertEquals(15, launchedSnapshot.pendingPostInstallChangelog?.versionCode)
        assertEquals(14, launchedSnapshot.pendingPostInstallChangelog?.fromVersionCode)
        assertNull(launchedSnapshot.lastInstalledChangelog)
        assertNull(launchedSnapshot.lastSeenReleaseId)

        feed.serve()
        updater.checkForEligibleUpdate { }

        val cancelledSnapshot = store.snapshot()
        assertEquals(701L, cancelledSnapshot.pendingInstallReleaseId)
        assertEquals(15, cancelledSnapshot.pendingInstallVersionCode)
        assertNotNull(cancelledSnapshot.pendingPostInstallChangelog)
        assertNull(cancelledSnapshot.lastInstalledChangelog)
    }

    @Test
    fun `confirmed installed version promotes pending changelog before feed failure`() = runTest {
        val pending = PendingPostInstallChangelog(
            releaseId = 702L,
            fromVersionCode = 15,
            versionCode = 16,
            tagName = "v0.0.16",
            commitShaShort = "def5678",
        )
        val store = FakeUpdateStateStore().apply {
            snapshot = snapshot.copy(
                pendingInstallReleaseId = pending.releaseId,
                pendingInstallVersionCode = pending.versionCode,
                pendingPostInstallChangelog = pending,
            )
        }
        val feed = ScriptedFeed().apply {
            answer = { throw IOException("offline") }
        }
        val updater = buildUpdater(
            feedClient = feed,
            stateStore = store,
            nowProvider = { 1_000L },
            installedVersionCode = pending.versionCode,
        )

        val result = updater.checkForEligibleUpdate { }

        assertTrue(result.isFailure)
        val reconciled = store.snapshot()
        assertEquals(pending, reconciled.pendingPostInstallChangelog)
        assertEquals(pending, reconciled.lastInstalledChangelog)
        assertEquals(pending.releaseId, reconciled.lastSeenReleaseId)
        assertNull(reconciled.pendingInstallReleaseId)
        assertNull(reconciled.pendingInstallVersionCode)
    }

    @Test
    fun `newer installed version discards superseded pending changelog without promotion`() = runTest {
        val previous = PendingPostInstallChangelog(
            releaseId = 710L,
            versionCode = 14,
            tagName = "v0.0.14",
            commitShaShort = "old1234",
        )
        val superseded = PendingPostInstallChangelog(
            releaseId = 711L,
            fromVersionCode = 14,
            versionCode = 15,
            tagName = "v0.0.15",
            commitShaShort = "mid1234",
        )
        val store = FakeUpdateStateStore().apply {
            snapshot = snapshot.copy(
                pendingInstallReleaseId = superseded.releaseId,
                pendingInstallVersionCode = superseded.versionCode,
                pendingPostInstallChangelog = superseded,
                lastInstalledChangelog = previous,
            )
        }
        val updater = buildUpdater(
            feedClient = ScriptedFeed(),
            stateStore = store,
            nowProvider = { 1_000L },
            installedVersionCode = 16,
        )

        updater.checkForEligibleUpdate { }

        val reconciled = store.snapshot()
        assertNull(reconciled.pendingPostInstallChangelog)
        assertNull(reconciled.pendingInstallReleaseId)
        assertNull(reconciled.pendingInstallVersionCode)
        assertEquals(previous, reconciled.lastInstalledChangelog)
    }

    @Test
    fun `failed installer launch never creates or promotes a changelog`() = runTest {
        val context = TempFilesContext(tempFolder.newFolder("failed-installer"))
        val previous = PendingPostInstallChangelog(
            releaseId = 720L,
            versionCode = 14,
            tagName = "v0.0.14",
            commitShaShort = "old1234",
        )
        val store = FakeUpdateStateStore().apply {
            snapshot = snapshot.copy(
                pendingInstallReleaseId = 721L,
                pendingInstallVersionCode = 15,
                lastInstalledChangelog = previous,
            )
        }
        val updater = buildUpdater(
            feedClient = ScriptedFeed(),
            stateStore = store,
            nowProvider = { 1_000L },
            installedVersionCode = 14,
            context = context,
            installer = object : ApkInstaller {
                override fun launchInstaller(apkFile: File): Result<Unit> {
                    return Result.failure(IOException("installer unavailable"))
                }
            },
        )
        writeUpdateFile(context)

        val outcome = updater.retryPendingInstall(sampleRemote(721L, 15)) { }

        assertTrue(outcome is StartupUpdateOutcome.ContinueToAppWithError)
        val failed = store.snapshot()
        assertNull(failed.pendingPostInstallChangelog)
        assertEquals(previous, failed.lastInstalledChangelog)
        assertNull(failed.pendingInstallReleaseId)
        assertNull(failed.pendingInstallVersionCode)
    }

    @Test
    fun `the highest version is chosen before Skip applies and an older release never takes its place (ADR 0237)`() = runTest {
        val feed = ScriptedFeed()
        val store = FakeUpdateStateStore()
        val skipped = sampleRemote(releaseId = 801L, versionCode = 13, publishedAtEpochMs = 1L)
        val olderButNewerPublished = sampleRemote(releaseId = 802L, versionCode = 12, publishedAtEpochMs = 9L)
        feed.serve(olderButNewerPublished, skipped)
        val updater = buildUpdater(feed, store, nowProvider = { 1_000L }, installedVersionCode = 10)

        assertEquals(skipped, updater.checkForEligibleUpdate { }.getOrNull())
        updater.onUserChoseNo(skipped)

        assertNull(updater.checkForEligibleUpdate { }.getOrNull())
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

    private fun TestScope.buildUpdater(
        feedClient: UpdateFeedClient,
        stateStore: FakeUpdateStateStore,
        nowProvider: () -> Long,
        installedVersionCode: Int,
        context: Context = ContextWrapper(null),
        installer: ApkInstaller = object : ApkInstaller {
            override fun launchInstaller(apkFile: File): Result<Unit> = Result.success(Unit)
        },
        installedVersionCodeProvider: (() -> Int)? = null,
    ): AppUpdater = testUpdater(
        scope = backgroundScope,
        feedClient = feedClient,
        stateStore = stateStore,
        nowProvider = nowProvider,
        installedVersionCode = installedVersionCodeProvider ?: { installedVersionCode },
        context = context,
        installer = installer,
    )

    private class TempFilesContext(
        private val root: File,
    ) : ContextWrapper(null) {
        override fun getFilesDir(): File = root
    }

    private fun writeUpdateFile(context: Context) {
        val outputFile = ApkDownloadManager(
            context = context,
            outputFileName = "theoria-codex-main.apk",
        ).outputFile()
        outputFile.parentFile?.mkdirs()
        outputFile.writeBytes(byteArrayOf(1, 2, 3))
    }
}
