package com.theoriacodex.app.codex.transfer

import com.theoriacodex.app.codex.postCount
import com.theoriacodex.app.ui.components.TheoriaAlertDialog
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.ui.routes.CollectRouteEffects

@Composable
fun CodexImportHost(owner: CodexImportViewModel, snackbar: SnackbarHostState, onSetUpSite: (String) -> Unit) {
    val state by owner.state.collectAsStateWithLifecycle()
    CollectRouteEffects(owner.effects) { (request, result) ->
        val retryable = result == CodexImportResult.Failure || result == CodexImportResult.TimedOut
        val missingSite = (result as? CodexImportResult.Success)?.missingSiteHosts?.firstOrNull()
        val actionLabel = when {
            retryable -> "Retry"
            missingSite != null -> "Set up"
            else -> null
        }
        try {
            if (snackbar.showSnackbar(result.feedbackMessage(), actionLabel = actionLabel, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                if (retryable) owner.retry(request) else missingSite?.let(onSetUpSite)
            }
        } finally {
            owner.releaseRetry(request)
        }
    }
    CodexImportDialog(state, owner)
}

@Composable
private fun CodexImportDialog(state: CodexImportState, owner: CodexImportViewModel) {
    when (state) {
        CodexImportState.Idle -> Unit
        is CodexImportState.Reading -> TheoriaAlertDialog(
            onDismissRequest = { owner.dismiss(state.request) },
            title = { Text("Reading Codex file…") },
            confirmButton = { TextButton(onClick = { owner.dismiss(state.request) }) { Text("Cancel") } },
        )
        is CodexImportState.Confirm -> TheoriaAlertDialog(
            onDismissRequest = { owner.dismiss(state.request) },
            title = { Text("Import “${state.title}”?", maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = { Text(postCount(state.postCount)) },
            confirmButton = { TextButton(onClick = { owner.confirm(state.request) }) { Text("Import") } },
            dismissButton = { TextButton(onClick = { owner.dismiss(state.request) }) { Text("Cancel") } },
        )
        is CodexImportState.Importing -> ImportingDialog(state.progress) { owner.cancel(state.request) }
    }
}

@Composable
private fun ImportingDialog(progress: CodexImportProgress?, cancel: () -> Unit) {
    TheoriaAlertDialog(
        onDismissRequest = cancel,
        title = { Text("Importing Codex") },
        text = { Text(when {
            progress == null -> "Preparing…"
            progress.committing -> "Saving ${progress.total} posts…"
            else -> "Prepared ${progress.completed} of ${progress.total} posts"
        }) },
        confirmButton = { TextButton(onClick = cancel, enabled = progress?.committing != true) { Text("Cancel") } },
    )
}

internal fun CodexImportResult.feedbackMessage(): String = when (this) {
    CodexImportResult.Failure -> "Could not import Codex. Please try again."
    CodexImportResult.TimedOut -> "Import timed out before saving. Please try again."
    CodexImportResult.Unreadable -> "Could not read Codex file."
    CodexImportResult.TooLarge -> "Codex files must be 32 MiB or smaller."
    CodexImportResult.NewerVersion -> "Update Theoria Codex to open this file"
    CodexImportResult.Invalid -> "Not a valid Codex file."
    is CodexImportResult.Success -> "Imported ${postCount(imported)}" +
        (if (skipped > 0) " ($skipped skipped)" else "") +
        when (missingSiteHosts.size) {
            0 -> ""
            1 -> ". ${missingSiteHosts.single()} isn't set up here."
            else -> ". ${missingSiteHosts.size} sites aren't set up here."
        }
}
