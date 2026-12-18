package com.theoriacodex.app.ui

import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import com.theoriacodex.app.ui.components.TheoriaAlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.appshell.UpdateAction
import com.theoriacodex.app.appshell.WhatsNew
import com.theoriacodex.app.appshell.WhatsNewContent
import com.theoriacodex.app.appshell.WhatsNewUpdate
import com.theoriacodex.app.appshell.whatsNewContent
import com.theoriacodex.app.update.UpdateKey
import com.theoriacodex.app.update.key
import com.theoriacodex.app.update.toReleaseHistoryEntry
import java.util.Date

@Composable
internal fun ShellWhatsNewDialog(shell: TheoriaShell, whatsNew: WhatsNew, install: (UpdateKey) -> Unit) {
    val updater = shell.updates.updater
    val feed by updater.feed.collectAsStateWithLifecycle()
    val target by updater.target.collectAsStateWithLifecycle()
    val notes by updater.installedNotes.collectAsStateWithLifecycle()
    val installedVersionCode = rememberInstalledVersionCode(shell)
    val context = LocalContext.current
    val owner = shell.appShellOwner
    val content = whatsNewContent(
        whatsNew = whatsNew,
        feed = feed,
        target = target,
        installedNotes = notes.latest,
        installedVersionCode = installedVersionCode,
        updaterEnabled = shell.updates.enabled,
        formatTime = { DateFormat.getTimeFormat(context).format(Date(it)) },
    )
    WhatsNewDialog(
        content = content,
        installedVersionCode = installedVersionCode,
        onAction = { action, update ->
            when (action) {
                UpdateAction.Download, UpdateAction.Retry -> owner.downloadRelease(update.release)
                UpdateAction.Cancel -> owner.cancelUpdate(update.release.key)
                UpdateAction.Install -> install(update.release.key)
            }
        },
        onCheck = owner::checkForUpdates,
        onClose = owner::closeWhatsNew,
    )
}

@Composable
internal fun WhatsNewDialog(
    content: WhatsNewContent,
    installedVersionCode: Int,
    onAction: (UpdateAction, WhatsNewUpdate) -> Unit,
    onCheck: () -> Unit,
    onClose: () -> Unit,
) {
    TheoriaAlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
        dismissButton = if (content.showsCheck) {
            { TextButton(onClick = onCheck, enabled = content.checkEnabled) { Text("Check for updates") } }
        } else {
            null
        },
        title = { Text("Release changelog") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                content.update?.let { update ->
                    UpdateBlock(update, onAction)
                    HorizontalDivider()
                }
                content.status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                if (content.releases.isNotEmpty()) {
                    ReleaseChangelogList(
                        releases = content.releases,
                        installedVersionCode = installedVersionCode,
                        maxHeight = 420.dp,
                        itemSpacing = 14.dp,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
        },
    )
}

@Composable
private fun UpdateBlock(update: WhatsNewUpdate, onAction: (UpdateAction, WhatsNewUpdate) -> Unit) {
    val context = LocalContext.current
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val nameAndSize = update.release.toReleaseHistoryEntry().copy(publishedAtEpochMs = null)
        Text(
            releaseSummary(nameAndSize, formatSize = { Formatter.formatShortFileSize(context, it) }),
            style = MaterialTheme.typography.titleSmall,
        )
        update.status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        update.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        update.action?.let { action ->
            val onClick = { onAction(action, update) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = if (action == UpdateAction.Cancel) Arrangement.Start else Arrangement.End,
            ) {
                if (action == UpdateAction.Cancel) {
                    TextButton(onClick = onClick) { Text(action.label) }
                } else {
                    Button(onClick = onClick) { Text(action.label) }
                }
            }
        }
    }
}
