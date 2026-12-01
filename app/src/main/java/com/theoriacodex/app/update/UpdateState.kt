package com.theoriacodex.app.update

import kotlinx.coroutines.Job

data class UpdateKey(val releaseId: Long, val versionCode: Int)

val RemoteUpdate.key: UpdateKey get() = UpdateKey(releaseId, versionCode)

class UpdateFailure(val release: RemoteUpdate, val message: String)

enum class AcquisitionPhase { Transferring, Verifying, Committing }

sealed interface UpdateState {
    data object Unloaded : UpdateState

    data class Idle(val failure: UpdateFailure? = null) : UpdateState

    data class Acquiring(
        val release: RemoteUpdate,
        val claim: Job,
        val progress: Float? = null,
        val phase: AcquisitionPhase = AcquisitionPhase.Transferring,
    ) : UpdateState

    data class Ready(val release: RemoteUpdate, val error: String? = null) : UpdateState

    class Preparing(val release: RemoteUpdate) : UpdateState
}

val UpdateState.release: RemoteUpdate?
    get() = when (this) {
        UpdateState.Unloaded -> null
        is UpdateState.Idle -> failure?.release
        is UpdateState.Acquiring -> release
        is UpdateState.Ready -> release
        is UpdateState.Preparing -> release
    }

data class InstalledNotes(
    val unseen: PendingPostInstallChangelog? = null,
    val latest: PendingPostInstallChangelog? = null,
)

internal val RemoteUpdate.isIdentified: Boolean get() = releaseId > 0L && versionCode > 0

internal fun RemoteUpdate.isInstallable(installedVersionCode: Int): Boolean =
    isIdentified && versionCode > installedVersionCode && assetDownloadUrl.isNotBlank()

internal fun UpdateStateSnapshot.admissibleTarget(installedVersionCode: Int): RemoteUpdate? =
    releaseFeedCache?.entries?.newestRelease()?.takeIf { it.isInstallable(installedVersionCode) }

internal val UpdateStateSnapshot.hasPendingTarget: Boolean
    get() = pendingInstallReleaseId != null || pendingInstallVersionCode != null

internal fun UpdateStateSnapshot.isPendingTarget(key: UpdateKey): Boolean =
    pendingInstallReleaseId == key.releaseId && pendingInstallVersionCode == key.versionCode

internal fun UpdateStateSnapshot.withPendingTarget(key: UpdateKey?) =
    copy(pendingInstallReleaseId = key?.releaseId, pendingInstallVersionCode = key?.versionCode)

internal fun UpdateStateSnapshot.reconciledWith(installedVersionCode: Int): UpdateStateSnapshot {
    val pendingVersion = pendingInstallVersionCode
    val settled = if (pendingVersion != null && pendingVersion <= installedVersionCode) withPendingTarget(null) else this
    val notes = settled.pendingPostInstallChangelog ?: return settled
    return when {
        notes.versionCode == installedVersionCode ->
            settled.copy(lastInstalledChangelog = notes, lastSeenReleaseId = notes.releaseId)
        notes.versionCode < installedVersionCode -> settled.copy(pendingPostInstallChangelog = null)
        else -> settled
    }
}

internal val UpdateStateSnapshot.promotedNotes: PendingPostInstallChangelog?
    get() = pendingPostInstallChangelog?.takeIf { it == lastInstalledChangelog }

internal fun UpdateStateSnapshot.installedNotes(installedVersionCode: Int) = InstalledNotes(
    unseen = promotedNotes?.takeIf { it.versionCode == installedVersionCode },
    latest = lastInstalledChangelog,
)

internal fun UpdateStateSnapshot.suppressesPrompt(releaseId: Long, nowEpochMs: Long): Boolean {
    if (ignoredReleaseId == releaseId) return true
    val until = remindLaterUntilEpochMs ?: return false
    return remindLaterReleaseId == releaseId && nowEpochMs < until
}

internal fun UpdateStateSnapshot.cleanedForPrompt(releaseId: Long, nowEpochMs: Long): UpdateStateSnapshot {
    if (suppressesPrompt(releaseId, nowEpochMs)) return this
    val stale = (ignoredReleaseId != null && ignoredReleaseId != releaseId) ||
        (remindLaterReleaseId != null && remindLaterReleaseId != releaseId)
    val expired = remindLaterReleaseId == releaseId && remindLaterUntilEpochMs != null
    if (!stale && !expired) return this
    return copy(ignoredReleaseId = null, remindLaterReleaseId = null, remindLaterUntilEpochMs = null)
}

internal fun RemoteUpdate.installationNotes(fromVersionCode: Int) = PendingPostInstallChangelog(
    releaseId = releaseId,
    fromVersionCode = fromVersionCode,
    versionCode = versionCode,
    tagName = tagName,
    commitShaShort = commitShaShort,
    releaseName = releaseName,
    changelogMarkdown = changelogMarkdown,
    changelogSections = changelogSections,
)
