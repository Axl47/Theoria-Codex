package com.theoriacodex.app.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp

enum class LibraryTransfersPresence { ACTIVE, IDLE, HIDDEN }

data class LibraryTransfersStatus(val active: Boolean, val remaining: Int, val hasContent: Boolean) {
    val presence: LibraryTransfersPresence
        get() = when {
            active -> LibraryTransfersPresence.ACTIVE
            hasContent -> LibraryTransfersPresence.IDLE
            else -> LibraryTransfersPresence.HIDDEN
        }
}

fun libraryTransfersStatus(offline: OfflineStorageUiState, batches: List<PostDownloadBatch>): LibraryTransfersStatus {
    val runningJobs = offline.owners.mapNotNull { owner -> owner.job?.takeIf { it.isRunning } }
    val offlineLeft = runningJobs.sumOf { (it.totalPosts - it.completedPosts - it.failedPosts.size).coerceAtLeast(0) }
    val downloadsLeft = batches.sumOf { batch -> batch.items.count { it.active } }
    return LibraryTransfersStatus(
        active = runningJobs.isNotEmpty() || downloadsLeft > 0 || offline.owners.any { it.preparing },
        remaining = offlineLeft + downloadsLeft,
        hasContent = offline.owners.isNotEmpty() || batches.any { it.items.isNotEmpty() },
    )
}

@Composable
fun LibraryTransfersButton(status: LibraryTransfersStatus, onClick: () -> Unit) {
    when (status.presence) {
        LibraryTransfersPresence.ACTIVE -> Surface(
            onClick = onClick,
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.heightIn(min = 36.dp).clearAndSetSemantics {
                contentDescription = transfersDescription(status.remaining)
                role = Role.Button
                onClick { onClick(); true }
            },
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                if (status.remaining > 0) Text("${status.remaining} left", style = MaterialTheme.typography.labelLarge)
            }
        }
        LibraryTransfersPresence.IDLE -> IconButton(onClick = onClick) {
            Icon(Icons.Default.Download, contentDescription = TRANSFERS_LABEL)
        }
        LibraryTransfersPresence.HIDDEN -> Unit
    }
}

private fun transfersDescription(remaining: Int) =
    if (remaining > 0) "$PROGRESS_LABEL, $remaining left" else "$PROGRESS_LABEL, saving"

internal const val TRANSFERS_LABEL = "Transfers"
private const val PROGRESS_LABEL = "Offline and downloads"
