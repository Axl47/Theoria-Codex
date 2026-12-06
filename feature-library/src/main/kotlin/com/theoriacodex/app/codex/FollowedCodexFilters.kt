package com.theoriacodex.app.codex

import com.theoriacodex.app.ui.components.FilterChoiceChip
import com.theoriacodex.app.ui.components.FilterSection
import com.theoriacodex.app.ui.components.SourceFilterChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import com.theoriacodex.app.source.displayName
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.creatorGroupKey
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.data.repository.membersOf
import com.theoriacodex.domain.model.CreatorProfile

@Composable
fun FollowedCodexFilters(
    follows: List<FollowedCreator>,
    aliases: List<List<CreatorProfile>>,
    state: FeedFabRestoreState,
    onChange: (FeedFabRestoreState) -> Unit,
    onManage: () -> Unit,
) {
    val groups = remember(follows, aliases) { follows.groupBy { creatorGroupKey(aliases.membersOf(it.creator)) }.values.toList() }
    FilterSection("Source") {
        FilterChoiceChip("All", state.followedSources.isEmpty()) { onChange(state.copy(followedSources = emptyList())) }
        follows.map { it.creator.source }.distinct().forEach { source ->
            SourceFilterChip(source, source.id in state.followedSources) {
                onChange(state.copy(followedSources = state.followedSources.toggled(source.id)))
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Text("Authors", style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = onManage) { Text("Manage") }
    }
    var query by remember { mutableStateOf("") }
    OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
        label = { Text("Find author") }, modifier = Modifier.fillMaxWidth())
    TextButton(onClick = { onChange(state.copy(followedAuthors = emptyList())) }) {
        val chosen = groups.count { group -> group.any { it.creator.followKey() in state.followedAuthors } }
        Text(if (chosen == 0) "All authors" else "All authors ($chosen selected)")
    }
    val options = remember(groups, aliases, state.followedSources, query) {
        groups.filter { group ->
            group.any { state.followedSources.isEmpty() || it.creator.source.id in state.followedSources } &&
                aliases.membersOf(group.first().creator).any { it.displayName.contains(query.trim(), ignoreCase = true) }
        }
    }
    if (options.isEmpty()) Text("No matching authors")
    FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = 2,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { group ->
            val keys = group.map { it.creator.followKey() }
            val selected = keys.any { it in state.followedAuthors }
            Row(Modifier.weight(1f).testTag("followed-author:${keys.first()}")
                .toggleable(value = selected, role = Role.Checkbox,
                    onValueChange = { onChange(state.copy(followedAuthors = state.followedAuthors.toggledAll(keys))) }),
                verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = selected, onCheckedChange = null)
                Text(aliases.membersOf(group.first().creator).first().displayName, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (options.size % 2 != 0) androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
    }
}

private fun List<String>.toggled(value: String): List<String> = if (value in this) this - value else this + value

private fun List<String>.toggledAll(values: List<String>): List<String> =
    if (values.any { it in this }) this - values.toSet() else this + values
