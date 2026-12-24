package com.theoriacodex.app.ui

import com.theoriacodex.app.ui.backstack.AppScreen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.recents.RecentsInProgress
import com.theoriacodex.app.recents.RecentsUndoAnchor
import com.theoriacodex.app.resume.IN_PROGRESS_WINDOW_MS
import com.theoriacodex.app.resume.InProgressItem
import com.theoriacodex.app.ui.undo.LocalUndoSlot
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

@Composable
internal fun rememberInProgress(shell: TheoriaShell): RecentsInProgress {
    val undo = LocalUndoSlot.current
    val owner = viewModel<InProgressViewModel>(key = "history-in-progress") {
        InProgressViewModel(
            shell.data.recentsRepository, shell.data.readingPositions, shell.container.series?.repository, shell.data.uiRestoreRepository,
            { id -> shell.container.series?.downloads?.onDevice(id) ?: flowOf(emptySet()) },
        )
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(owner, lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { owner.refresh() } }
    val items by owner.items.collectAsStateWithLifecycle()
    LaunchedEffect(items) {
        val oldest = items.lastOrNull() ?: return@LaunchedEffect
        delay((oldest.atEpochMs + IN_PROGRESS_WINDOW_MS - System.currentTimeMillis() + 1L).coerceAtLeast(0L))
        owner.refresh()
    }
    return RecentsInProgress(
        items,
        onResume = shell::resume,
        onHide = { item ->
            undo.scope.launch {
                runCatchingPreservingCancellation { owner.hide(item) }.onFailure {
                    shell.toast("Couldn’t hide this item")
                    return@launch
                }
                if (undo.awaitAction("Hidden from In progress", RecentsUndoAnchor)) {
                    runCatchingPreservingCancellation { owner.restore(item) }.onFailure { shell.toast("Couldn’t undo hiding this item") }
                }
            }
        },
    )
}

private fun TheoriaShell.resume(item: InProgressItem) {
    when (item) {
        is InProgressItem.Gallery -> openRecentSection(listOf(item.entry), 0, item.entry.section)
        is InProgressItem.Chapter -> backStack.push(AppScreen.Series(item.resumable.series.id, item.resumable.entry.entry.address))
    }
}
