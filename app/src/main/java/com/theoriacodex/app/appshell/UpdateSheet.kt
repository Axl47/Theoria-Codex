package com.theoriacodex.app.appshell

import com.theoriacodex.app.update.AcquisitionPhase
import com.theoriacodex.app.update.PendingPostInstallChangelog
import com.theoriacodex.app.update.RemoteUpdate
import com.theoriacodex.app.update.UpdateFailure
import com.theoriacodex.app.update.UpdateState
import com.theoriacodex.app.update.key
import com.theoriacodex.app.update.newestRelease
import com.theoriacodex.app.update.release

internal data class UpdateSheet(val release: RemoteUpdate, val offer: Boolean)

internal enum class UpdateSheetPrimary(val label: String) { Download("Download"), Install("Install") }

internal sealed interface UpdateSheetContent {
    data class Prompt(val primary: UpdateSheetPrimary) : UpdateSheetContent
    data class Progress(val status: String) : UpdateSheetContent
    data class Ready(val tagName: String, val error: String?) : UpdateSheetContent
    data class Failed(val failure: UpdateFailure) : UpdateSheetContent
}

internal sealed interface UpdaterDialog {
    data class Notes(val installed: PendingPostInstallChangelog) : UpdaterDialog
    data class History(val whatsNew: WhatsNew) : UpdaterDialog
    data class Sheet(val content: UpdateSheetContent) : UpdaterDialog
}

internal const val OPENING_INSTALLER = "Opening installer..."

internal fun updateSheetContent(
    sheet: UpdateSheet,
    target: UpdateState,
    releases: List<RemoteUpdate>?,
): UpdateSheetContent? {
    if (target.release?.key == sheet.release.key) {
        return when (target) {
            is UpdateState.Acquiring -> UpdateSheetContent.Progress(acquisitionStatus(target))
            is UpdateState.Preparing -> UpdateSheetContent.Progress(OPENING_INSTALLER)
            is UpdateState.Ready ->
                if (sheet.offer) UpdateSheetContent.Prompt(UpdateSheetPrimary.Install)
                else UpdateSheetContent.Ready(target.release.tagName, target.error)
            is UpdateState.Idle -> target.failure?.let { UpdateSheetContent.Failed(it) }
            UpdateState.Unloaded -> null
        }
    }
    val downloadable = sheet.offer && target == UpdateState.Idle() &&
        releases?.newestRelease()?.key == sheet.release.key
    return UpdateSheetContent.Prompt(UpdateSheetPrimary.Download).takeIf { downloadable }
}

internal fun acquisitionStatus(target: UpdateState.Acquiring): String {
    if (target.phase != AcquisitionPhase.Transferring) return "Validating update..."
    val progress = target.progress ?: return "Downloading update..."
    return "Downloading update... ${(progress * 100).toInt().coerceIn(0, 100)}%"
}
