package com.theoriacodex.app.update

import android.content.Context
import android.content.pm.PackageManager
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal const val REMIND_LATER_WINDOW_MS: Long = 24L * 60L * 60L * 1000L

class AppUpdater(
    private val context: Context,
    feedClient: UpdateFeedClient,
    downloadManager: ApkDownloadManager,
    validator: ApkValidator,
    private val stateStore: UpdateStateStore,
    private val scope: CoroutineScope,
    private val installedVersionCodeProvider: (() -> Int)? = null,
    private val nowProvider: () -> Long = System::currentTimeMillis,
    private val io: CoroutineContext = Dispatchers.IO,
    main: CoroutineContext = Dispatchers.Main.immediate,
) {
    private val targets = UpdateTargetOwner(
        files = downloadManager,
        validator = validator,
        stateStore = stateStore,
        scope = scope,
        installedVersionCode = ::currentInstalledVersionCode,
        io = io,
        main = main,
    )
    private val discovery = ReleaseDiscovery(feedClient, stateStore, scope, nowProvider, targets::retire)
    private val storedState = Mutex()
    private var storedStateLoaded = false
    private val notesPublication = Mutex()
    private val mutableInstalledNotes = MutableStateFlow(InstalledNotes())

    val feed: StateFlow<ReleaseFeedState> get() = discovery.state
    val target: StateFlow<UpdateState> get() = targets.state
    val installedNotes: StateFlow<InstalledNotes> = mutableInstalledNotes.asStateFlow()

    suspend fun checkForEligibleUpdate(): Result<RemoteUpdate?> = runCatchingPreservingCancellation {
        ensureRecovered()
        val refresh = discovery.refreshIfDue()
        val releases = discovery.releases
        if (releases == null) refresh?.getOrThrow()
        releases?.newestRelease()?.let { eligible(it) }
    }

    suspend fun checkNow(): Result<RemoteUpdate?> {
        ensureRecovered()
        return discovery.refreshNow().map {
            discovery.releases.orEmpty().newestRelease()?.takeIf { it.isInstallable(currentInstalledVersionCode()) }
        }
    }

    suspend fun releaseHistory(): List<RemoteUpdate> {
        ensureStoredState()
        discovery.releases?.let { cached ->
            scope.launch { discovery.refreshIfDue() }
            return cached
        }
        discovery.refreshIfDue()
        return discovery.releases.orEmpty()
    }

    fun download(release: RemoteUpdate): Boolean = targets.download(release)

    fun cancel(key: UpdateKey): Boolean = targets.cancel(key)

    fun clearFailure(key: UpdateKey) = targets.clearFailure(key)

    fun install(key: UpdateKey, installer: ApkInstaller, host: CoroutineScope): Boolean =
        targets.install(key, installer, host) {
            runCatchingPreservingCancellation { publishInstalledNotes() }
                .onFailure { Diagnostics.report("update", "Installed notes could not be read", it) }
        }

    suspend fun reconcile() {
        ensureRecovered()
        val installed = withContext(io) { currentInstalledVersionCode() }
        reconcileStoredState(installed)
        targets.reconcile(installed)
        publishInstalledNotes(installed)
    }

    suspend fun permissionResult(granted: Boolean) {
        ensureRecovered()
        val asked = target.value.release?.key
        reconcile()
        targets.permissionResult(asked, granted)
    }

    suspend fun skip(release: RemoteUpdate) = write { current ->
        current.copy(
            ignoredReleaseId = release.releaseId,
            remindLaterReleaseId = null,
            remindLaterUntilEpochMs = null,
        )
    }

    suspend fun remindLater(release: RemoteUpdate, nowEpochMs: Long? = null) = write { current ->
        current.copy(
            ignoredReleaseId = null,
            remindLaterReleaseId = release.releaseId,
            remindLaterUntilEpochMs = (nowEpochMs ?: nowProvider()) + REMIND_LATER_WINDOW_MS,
        )
    }

    suspend fun dismissInstalledNotes(notes: PendingPostInstallChangelog) {
        ensureStoredState()
        write { current ->
            if (current.promotedNotes != notes) current
            else current.copy(pendingPostInstallChangelog = null)
        }
        publishInstalledNotes()
    }

    private suspend fun write(change: (UpdateStateSnapshot) -> UpdateStateSnapshot) =
        withContext(io) { stateStore.update(change) }

    private suspend fun ensureStoredState() = storedState.withLock {
        if (storedStateLoaded) return@withLock
        val installed = withContext(io) { currentInstalledVersionCode() }
        reconcileStoredState(installed)
        withContext(io) { discovery.publish(stateStore.snapshot()) }
        publishInstalledNotes(installed)
        storedStateLoaded = true
    }

    private suspend fun ensureRecovered() {
        ensureStoredState()
        targets.recover()
    }

    private suspend fun reconcileStoredState(installed: Int) = withContext(io) {
        val snapshot = stateStore.snapshot()
        if (snapshot.reconciledWith(installed) != snapshot) stateStore.update { it.reconciledWith(installed) }
    }

    private suspend fun publishInstalledNotes(installed: Int? = null) = notesPublication.withLock {
        withContext(io) {
            val snapshot = stateStore.snapshot()
            mutableInstalledNotes.value = snapshot.installedNotes(installed ?: currentInstalledVersionCode())
        }
    }

    private suspend fun eligible(remote: RemoteUpdate): RemoteUpdate? = withContext(io) {
        val installed = currentInstalledVersionCode()
        if (remote.versionCode <= installed) {
            if (stateStore.snapshot().lastSeenReleaseId != remote.releaseId) {
                stateStore.update { it.copy(lastSeenReleaseId = remote.releaseId) }
            }
            return@withContext null
        }
        remote.takeIf { it.isInstallable(installed) && shouldPromptFor(it) }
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
