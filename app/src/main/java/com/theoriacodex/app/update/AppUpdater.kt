package com.theoriacodex.app.update

import android.content.Context
import android.content.pm.PackageManager
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val REMIND_LATER_WINDOW_MS: Long = 24L * 60L * 60L * 1000L

sealed interface StartupUpdateOutcome {
    data object ContinueToApp : StartupUpdateOutcome
    data class ContinueToAppWithError(val message: String) : StartupUpdateOutcome
    data class AwaitingUnknownSources(
        val remote: RemoteUpdate,
        val apkFile: File,
    ) : StartupUpdateOutcome

    data class InstallerLaunched(
        val remote: RemoteUpdate,
        val apkFile: File,
    ) : StartupUpdateOutcome
}

class AppUpdater(
    private val context: Context,
    feedClient: UpdateFeedClient,
    private val downloadManager: ApkDownloadManager,
    private val validator: ApkUpdateValidator,
    private val installer: ApkInstaller,
    private val stateStore: UpdateStateStore,
    private val scope: CoroutineScope,
    private val installedVersionCodeProvider: (() -> Int)? = null,
    private val nowProvider: () -> Long = System::currentTimeMillis,
) : StartupUpdateOperations {
    private val discovery = ReleaseDiscovery(feedClient, stateStore, scope, nowProvider)
    private val initialization = Mutex()
    private var initialized = false

    val feed: StateFlow<ReleaseFeedState> get() = discovery.state

    override suspend fun checkForEligibleUpdate(
        onState: (StartupUpdateState) -> Unit,
    ): Result<RemoteUpdate?> {
        onState(StartupUpdateState.Checking)
        ensureInitialized()
        val refresh = discovery.refreshIfDue()
        val releases = discovery.releases
        if (releases == null) refresh?.exceptionOrNull()?.let { return Result.failure(it) }
        val remote = releases?.newestRelease()
        if (remote == null) {
            onState(StartupUpdateState.NoUpdate)
            return Result.success(null)
        }

        if (remote.versionCode <= currentInstalledVersionCode()) {
            onState(StartupUpdateState.NoUpdate)
            stateStore.update { current ->
                current.copy(
                    lastSeenReleaseId = remote.releaseId,
                    pendingInstallReleaseId = null,
                    pendingInstallVersionCode = null,
                )
            }
            return Result.success(null)
        }

        if (!shouldPromptFor(remote)) {
            onState(StartupUpdateState.NoUpdate)
            return Result.success(null)
        }

        onState(StartupUpdateState.AwaitingUserChoice(remote))
        return Result.success(remote)
    }

    suspend fun checkNow(): Result<RemoteUpdate?> {
        ensureInitialized()
        return discovery.refreshNow().map {
            discovery.releases.orEmpty().newestRelease()?.takeIf { it.versionCode > currentInstalledVersionCode() }
        }
    }

    override suspend fun releaseHistory(): List<RemoteUpdate> {
        ensureInitialized()
        discovery.releases?.let { cached ->
            scope.launch { discovery.refreshIfDue() }
            return cached
        }
        discovery.refreshIfDue()
        return discovery.releases.orEmpty()
    }

    private suspend fun ensureInitialized() = initialization.withLock {
        if (initialized) return@withLock
        reconcilePendingInstallation(currentInstalledVersionCode())
        discovery.publish(stateStore.snapshot())
        initialized = true
    }

    private suspend fun shouldPromptFor(remote: RemoteUpdate): Boolean {
        val snapshot = stateStore.snapshot()
        if (snapshot.ignoredReleaseId == remote.releaseId) {
            return false
        }

        val remindLaterReleaseId = snapshot.remindLaterReleaseId
        val remindUntil = snapshot.remindLaterUntilEpochMs
        var matchingReminderExpired = false
        if (remindLaterReleaseId == remote.releaseId && remindUntil != null) {
            if (nowProvider() < remindUntil) {
                return false
            }
            matchingReminderExpired = true
        }

        val hasStalePromptDecision =
            (snapshot.ignoredReleaseId != null && snapshot.ignoredReleaseId != remote.releaseId) ||
            (remindLaterReleaseId != null && remindLaterReleaseId != remote.releaseId)
        if (matchingReminderExpired || hasStalePromptDecision) {
            stateStore.update { current ->
                current.copy(
                    ignoredReleaseId = if (hasStalePromptDecision) null else current.ignoredReleaseId,
                    remindLaterReleaseId = null,
                    remindLaterUntilEpochMs = null,
                )
            }
        }

        return true
    }

    override suspend fun installUpdate(
        remote: RemoteUpdate,
        onState: (StartupUpdateState) -> Unit,
    ): StartupUpdateOutcome {
        val updateFile = resolveUpdateFile(remote, onState)
            ?: return StartupUpdateOutcome.ContinueToAppWithError("Could not download update APK")

        onState(StartupUpdateState.Validating)
        val validation = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            validator.validate(apkFile = updateFile, expectedVersionCode = remote.versionCode)
        }
        if (validation.isFailure) {
            stateStore.clearPendingInstall()
            return StartupUpdateOutcome.ContinueToAppWithError(
                validation.exceptionOrNull()?.message ?: "Downloaded update is invalid",
            )
        }

        stateStore.setPendingInstall(remote.releaseId, remote.versionCode)
        onState(StartupUpdateState.Installing)
        return launchInstaller(remote = remote, apkFile = updateFile)
    }

    override suspend fun onUserChoseNo(remote: RemoteUpdate) {
        stateStore.update { current ->
            current.copy(
                ignoredReleaseId = remote.releaseId,
                remindLaterReleaseId = null,
                remindLaterUntilEpochMs = null,
                pendingInstallReleaseId = null,
                pendingInstallVersionCode = null,
            )
        }
    }

    override suspend fun onUserChoseRemindLater(remote: RemoteUpdate, nowEpochMs: Long?) {
        stateStore.update { current ->
            current.copy(
                ignoredReleaseId = null,
                remindLaterReleaseId = remote.releaseId,
                remindLaterUntilEpochMs = (nowEpochMs ?: nowProvider()) + REMIND_LATER_WINDOW_MS,
                pendingInstallReleaseId = null,
                pendingInstallVersionCode = null,
            )
        }
    }

    override suspend fun onUserChoseYes(remote: RemoteUpdate) {
        stateStore.update { current ->
            current.copy(
                ignoredReleaseId = current.ignoredReleaseId.takeUnless { releaseId ->
                    releaseId == remote.releaseId
                },
                remindLaterReleaseId = current.remindLaterReleaseId.takeUnless { releaseId ->
                    releaseId == remote.releaseId
                },
                remindLaterUntilEpochMs = current.remindLaterUntilEpochMs.takeUnless {
                    current.remindLaterReleaseId == remote.releaseId
                },
            )
        }
    }

    override suspend fun retryPendingInstall(
        remote: RemoteUpdate,
        onState: (StartupUpdateState) -> Unit,
    ): StartupUpdateOutcome {
        val file = downloadManager.outputFile()
        if (!file.exists()) {
            stateStore.clearPendingInstall()
            return StartupUpdateOutcome.ContinueToAppWithError("Update file missing; continuing with current app")
        }
        onState(StartupUpdateState.Installing)
        return launchInstaller(remote = remote, apkFile = file)
    }

    override suspend fun pendingSnapshot(): UpdateStateSnapshot {
        ensureInitialized()
        return stateStore.snapshot()
    }

    override suspend fun dismissPostInstallChangelog() { stateStore.setPendingPostInstallChangelog(null) }

    suspend fun clearPendingInstall() {
        stateStore.clearPendingInstall()
    }

    private suspend fun resolveUpdateFile(
        remote: RemoteUpdate,
        onState: (StartupUpdateState) -> Unit,
    ): File? {
        val snapshot = stateStore.snapshot()
        val outputFile = downloadManager.outputFile()
        if (snapshot.pendingInstallReleaseId == remote.releaseId && outputFile.exists()) {
            return outputFile
        }

        val downloadResult = downloadManager.download(remote) { progress ->
            onState(StartupUpdateState.Downloading(progress))
        }
        return downloadResult.getOrNull()
    }

    private suspend fun launchInstaller(
        remote: RemoteUpdate,
        apkFile: File,
    ): StartupUpdateOutcome {
        val result = installer.launchInstaller(apkFile)
        return if (result.isSuccess) {
            val changelog = PendingPostInstallChangelog(
                releaseId = remote.releaseId,
                fromVersionCode = currentInstalledVersionCode(),
                versionCode = remote.versionCode,
                tagName = remote.tagName,
                commitShaShort = remote.commitShaShort,
                releaseName = remote.releaseName,
                changelogMarkdown = remote.changelogMarkdown,
                changelogSections = remote.changelogSections,
            )
            stateStore.update { current ->
                current.copy(
                    pendingPostInstallChangelog = changelog,
                )
            }
            StartupUpdateOutcome.InstallerLaunched(remote = remote, apkFile = apkFile)
        } else {
            val error = result.exceptionOrNull()
            if (error is UnknownSourcesPermissionRequiredException) {
                StartupUpdateOutcome.AwaitingUnknownSources(remote = remote, apkFile = apkFile)
            } else {
                stateStore.clearPendingInstall()
                StartupUpdateOutcome.ContinueToAppWithError(
                    error?.message ?: "Could not launch Android installer",
                )
            }
        }
    }

    private suspend fun reconcilePendingInstallation(installedVersionCode: Int) {
        val snapshot = stateStore.snapshot()
        val pending = snapshot.pendingPostInstallChangelog ?: return
        val alreadyPromoted =
            snapshot.lastInstalledChangelog == pending &&
                snapshot.lastSeenReleaseId == pending.releaseId &&
                snapshot.pendingInstallReleaseId == null &&
                snapshot.pendingInstallVersionCode == null
        if (installedVersionCode < pending.versionCode ||
            (installedVersionCode == pending.versionCode && alreadyPromoted)
        ) {
            return
        }

        stateStore.update { current ->
            val currentPending = current.pendingPostInstallChangelog ?: return@update current
            when {
                installedVersionCode == currentPending.versionCode -> current.copy(
                    lastSeenReleaseId = currentPending.releaseId,
                    pendingInstallReleaseId = null,
                    pendingInstallVersionCode = null,
                    lastInstalledChangelog = currentPending,
                )

                installedVersionCode > currentPending.versionCode -> current.copy(
                    pendingInstallReleaseId = null,
                    pendingInstallVersionCode = null,
                    pendingPostInstallChangelog = null,
                )

                else -> current
            }
        }
    }

    private fun currentInstalledVersionCode(): Int {
        return installedVersionCodeProvider?.invoke() ?: readInstalledVersionCode(context)
    }

    private fun readInstalledVersionCode(context: Context): Int {
        val packageInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.PackageInfoFlags.of(0),
        )
        return packageInfo.longVersionCode.toInt()
    }
}
