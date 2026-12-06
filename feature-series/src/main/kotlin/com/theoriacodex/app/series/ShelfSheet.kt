package com.theoriacodex.app.series

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.ui.components.ActionMenuSheet
import com.theoriacodex.app.ui.components.SheetHeader
import com.theoriacodex.data.repository.MAX_SHELF_NAME_LENGTH
import com.theoriacodex.data.repository.RemovedShelf
import com.theoriacodex.data.repository.SeriesShelf
import com.theoriacodex.data.repository.SeriesShelfRepository
import com.theoriacodex.data.repository.shelfName
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

object NoSeriesShelves : SeriesShelfRepository {
    override fun observeShelves(): Flow<List<SeriesShelf>> = flowOf(emptyList())
    override fun observeMembers(): Flow<Map<SeriesId, Set<Long>>> = flowOf(emptyMap())
    override suspend fun create(name: String, member: SeriesId?): SeriesShelf? = null
    override suspend fun rename(id: Long, name: String): Boolean = false
    override suspend fun remove(id: Long): RemovedShelf? = null
    override suspend fun restore(removed: RemovedShelf) = Unit
    override suspend fun setMember(id: Long, series: SeriesId, member: Boolean) = Unit
}

@Composable
internal fun ShelfSheet(series: SeriesId, shelves: SeriesShelfRepository, onDismiss: () -> Unit) {
    val all by remember(shelves) { shelves.observeShelves() }.collectAsStateWithLifecycle(emptyList())
    val member by remember(shelves, series) { shelves.observeMembers().map { it[series].orEmpty() } }.collectAsStateWithLifecycle(emptySet())
    val scope = rememberCoroutineScope()
    ActionMenuSheet(onDismiss) {
        SheetHeader("Shelves", closeDescription = "Close", onDismiss = onDismiss)
        all.forEach { shelf ->
            val checked = shelf.id in member
            Row(
                Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) { scope.launch { shelves.setMember(shelf.id, series, it) } },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked, onCheckedChange = null, Modifier.padding(12.dp))
                Text(shelf.name)
            }
        }
        NewShelfField(series, shelves)
    }
}

@Composable
private fun NewShelfField(series: SeriesId, shelves: SeriesShelfRepository) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var taken by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    val create = {
        val named = shelfName(name)
        if (named != null && !creating) {
            creating = true
            val submitted = name
            scope.launch {
                val made = shelves.create(named, member = series)
                if (name == submitted) {
                    taken = made == null
                    if (made != null) name = ""
                }
                creating = false
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.replace('\n', ' ').take(MAX_SHELF_NAME_LENGTH); taken = false },
            label = { Text("New shelf") },
            supportingText = if (taken) ({ Text(NAME_IN_USE) }) else null,
            isError = taken,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { create() }),
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = { create() }, enabled = shelfName(name) != null) {
            Icon(Icons.Default.Add, contentDescription = "Add shelf")
        }
    }
}

internal const val NAME_IN_USE = "Name in use"
