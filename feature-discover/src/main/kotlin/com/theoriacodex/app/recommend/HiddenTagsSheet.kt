package com.theoriacodex.app.recommend

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.ui.components.ActionMenuSheet
import com.theoriacodex.app.ui.components.EmptyState
import com.theoriacodex.app.ui.components.SheetHeader
import com.theoriacodex.app.ui.undo.UndoAnchor
import com.theoriacodex.app.ui.undo.UndoRow
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.SettingsRepository
import com.theoriacodex.data.repository.membersOf

val HiddenTagsUndoAnchor = UndoAnchor("hidden-tags")

class HiddenEntry(
    val label: String,
    val detail: String,
    val unhide: suspend SettingsRepository.(profileId: String) -> Boolean,
    val hideAgain: suspend SettingsRepository.(profileId: String) -> Boolean,
)

fun AppSettings.hiddenEntries(): List<HiddenEntry> {
    val creators = hiddenCreatorsByProfile[activeProfileId].orEmpty().groupBy(creatorAliases::membersOf).map { (accounts, hidden) ->
        val sources = accounts.map { it.source.displayName() }.distinct().joinToString(" · ")
        HiddenEntry(accounts.first().displayName, "Creator · $sources", { unhideCreators(it, hidden) }, { hideCreators(it, hidden) })
    }.sortedBy { it.label.lowercase() }
    val tags = forYouBlacklistByProfile[activeProfileId].orEmpty()
        .sortedWith(compareBy({ it.source.id }, { it.tags.joinToString(" ") }))
        .map { (source, tags) ->
            HiddenEntry(
                tags.joinToString(" + "), source.displayName(),
                { removeForYouBlacklistEntry(it, source, tags) }, { addForYouBlacklistEntry(it, source, tags) },
            )
        }
    return creators + tags
}

@Composable
fun HiddenTagsSheet(
    entries: List<HiddenEntry>,
    onUnhide: (HiddenEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    ActionMenuSheet(onDismiss) {
        SheetHeader("Hidden tags", "Close hidden tags", onDismiss)
        if (entries.isEmpty()) EmptyState("No hidden tags")
        entries.forEach { entry ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(entry.label, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        entry.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton({ onUnhide(entry) }, Modifier.semantics { contentDescription = "Unhide ${entry.label}" }) { Text("Unhide") }
            }
        }
        UndoRow(HiddenTagsUndoAnchor, Modifier.padding(top = 8.dp))
    }
}
