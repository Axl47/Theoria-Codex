package com.theoriacodex.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.recommend.HiddenTagsSheet
import com.theoriacodex.app.recommend.HiddenTagsUndoAnchor
import com.theoriacodex.app.recommend.hiddenEntries
import com.theoriacodex.app.ui.navigation.HiddenTagsOpener
import com.theoriacodex.app.ui.navigation.LocalHiddenTagsOpener
import com.theoriacodex.app.ui.undo.LocalUndoSlot
import com.theoriacodex.app.ui.undo.UndoOffer
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import kotlinx.coroutines.launch

@Stable
internal class HiddenTagsRequests : HiddenTagsOpener {
    var open by mutableStateOf(false)

    override fun openHiddenTags() {
        open = true
    }
}

@Composable
internal fun ShellHiddenTagsSheet(shell: TheoriaShell) {
    val requests = LocalHiddenTagsOpener.current as? HiddenTagsRequests ?: return
    if (!requests.open) return
    val repository = shell.data.settingsRepository
    val settings by repository.observeSettings().collectAsStateWithLifecycle(null)
    val profileId = settings?.activeProfileId
    val undo = LocalUndoSlot.current
    val scope = undo.scope
    val saved: suspend (suspend () -> Boolean) -> Boolean? = { write ->
        runCatchingPreservingCancellation { write() }
            .onFailure { shell.snackbarHostState.showSnackbar("Hidden tags could not be saved.") }.getOrNull()
    }
    HiddenTagsSheet(
        entries = settings?.hiddenEntries().orEmpty(),
        onUnhide = { entry ->
            profileId?.let { profile ->
                scope.launch {
                    val removed = saved { entry.unhide(repository, profile) }
                    if (removed != true) return@launch
                    undo.offer(scope, UndoOffer("Unhid ${entry.label}", HiddenTagsUndoAnchor) {
                        saved { entry.hideAgain(repository, profile) }
                    })
                }
            }
        },
        onDismiss = { requests.open = false },
    )
}
