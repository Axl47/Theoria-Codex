package com.theoriacodex.app.creator

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.ui.components.SheetHeader
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.domain.model.CreatorProfile

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LinkedProfilesSheet(
    members: List<CreatorProfile>,
    failedMembers: Set<String>,
    candidates: List<CreatorProfile>,
    onLink: (CreatorProfile) -> Unit,
    onUnlink: (CreatorProfile) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = null,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            SheetHeader("Linked profiles", "Close linked profiles", onDismiss)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                items(members, key = { "member:${it.followKey()}" }) { member ->
                    ListItem(
                        headlineContent = { Text(member.displayName) },
                        supportingContent = {
                            Text(member.source.displayName())
                            if (member.followKey() in failedMembers) {
                                Text("Could not load", color = MaterialTheme.colorScheme.error)
                            }
                        },
                        trailingContent = {
                            if (members.size > 1) TextButton(onClick = { onUnlink(member) }) { Text("Unlink") }
                        },
                    )
                }
                if (candidates.isNotEmpty()) {
                    item(key = "link-another") {
                        Text("Link another", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
                    }
                    items(candidates, key = { "candidate:${it.followKey()}" }) { candidate ->
                        ListItem(
                            modifier = Modifier.clickable { onLink(candidate) },
                            headlineContent = { Text(candidate.displayName) },
                            supportingContent = { Text(candidate.source.displayName()) },
                        )
                    }
                }
            }
        }
    }
}
