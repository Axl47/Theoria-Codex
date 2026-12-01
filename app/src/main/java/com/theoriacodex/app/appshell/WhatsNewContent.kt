package com.theoriacodex.app.appshell

import com.theoriacodex.app.update.AcquisitionPhase
import com.theoriacodex.app.update.PendingPostInstallChangelog
import com.theoriacodex.app.update.ReleaseChangelogEntry
import com.theoriacodex.app.update.ReleaseFeedPhase
import com.theoriacodex.app.update.ReleaseFeedState
import com.theoriacodex.app.update.RemoteUpdate
import com.theoriacodex.app.update.UpdateState
import com.theoriacodex.app.update.isInstallable
import com.theoriacodex.app.update.mergeReleaseHistory
import com.theoriacodex.app.update.newestRelease

internal data class WhatsNew(val check: ManualCheck? = null, val loadFailed: Boolean = false)

internal sealed interface ManualCheck {
    data object Running : ManualCheck
    data object UpToDate : ManualCheck
    data object Failed : ManualCheck
    data class Held(val retryNotBeforeEpochMs: Long) : ManualCheck
}

internal enum class UpdateAction(val label: String) {
    Download("Download"),
    Retry("Retry"),
    Cancel("Cancel"),
    Install("Install"),
}

internal data class WhatsNewUpdate(
    val release: RemoteUpdate,
    val action: UpdateAction?,
    val status: String? = null,
    val error: String? = null,
)

internal data class WhatsNewContent(
    val releases: List<ReleaseChangelogEntry>,
    val update: WhatsNewUpdate?,
    val status: String?,
    val showsCheck: Boolean,
    val checkEnabled: Boolean,
)

internal fun whatsNewContent(
    whatsNew: WhatsNew,
    feed: ReleaseFeedState,
    target: UpdateState,
    installedNotes: PendingPostInstallChangelog?,
    installedVersionCode: Int,
    updaterEnabled: Boolean,
    formatTime: (Long) -> String,
): WhatsNewContent {
    val releases = mergeReleaseHistory(feed.releases.orEmpty(), installedNotes)
    val update = if (updaterEnabled) whatsNewUpdate(target, feed.releases, installedVersionCode) else null
    val emptyHistory = emptyHistoryStatus(whatsNew, feed.phase).takeIf { releases.isEmpty() }
    val status = if (updaterEnabled) {
        checkStatus(whatsNew.check, update, formatTime)
            ?: emptyHistory
            ?: CHECKING.takeIf { feed.phase == ReleaseFeedPhase.Checking }
    } else {
        emptyHistory
    }
    return WhatsNewContent(
        releases = releases,
        update = update,
        status = status,
        showsCheck = updaterEnabled,
        checkEnabled = whatsNew.check != ManualCheck.Running,
    )
}

private fun checkStatus(check: ManualCheck?, update: WhatsNewUpdate?, formatTime: (Long) -> String): String? =
    when (check) {
        null -> null
        ManualCheck.Running -> CHECKING
        ManualCheck.UpToDate -> "Up to date".takeIf { update == null }
        ManualCheck.Failed -> "Couldn't check for updates"
        is ManualCheck.Held -> "Try again after ${formatTime(check.retryNotBeforeEpochMs)}"
    }

private fun emptyHistoryStatus(whatsNew: WhatsNew, phase: ReleaseFeedPhase): String = when {
    whatsNew.loadFailed || phase == ReleaseFeedPhase.Unavailable -> "Couldn't load release history"
    phase == ReleaseFeedPhase.Cached -> "No release history"
    else -> "Loading release history..."
}

private fun whatsNewUpdate(
    target: UpdateState,
    releases: List<RemoteUpdate>?,
    installedVersionCode: Int,
): WhatsNewUpdate? = when (target) {
    UpdateState.Unloaded -> null
    is UpdateState.Idle -> target.failure
        ?.let { WhatsNewUpdate(it.release, UpdateAction.Retry, error = it.message) }
        ?: releases?.newestRelease()?.takeIf { it.isInstallable(installedVersionCode) }
            ?.let { WhatsNewUpdate(it, UpdateAction.Download) }
    is UpdateState.Acquiring -> WhatsNewUpdate(
        release = target.release,
        action = UpdateAction.Cancel.takeIf { target.phase != AcquisitionPhase.Committing },
        status = acquisitionStatus(target),
    )
    is UpdateState.Ready -> WhatsNewUpdate(target.release, UpdateAction.Install, error = target.error)
    is UpdateState.Preparing -> WhatsNewUpdate(target.release, UpdateAction.Cancel, status = OPENING_INSTALLER)
}

private const val CHECKING = "Checking for updates..."
