package com.theoriacodex.app.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.ui.components.ConfirmDialog
import com.theoriacodex.app.ui.components.SettingsGroup
import com.theoriacodex.app.ui.components.SettingsHeader
import com.theoriacodex.app.ui.components.SettingsPageColumn
import com.theoriacodex.app.vision.AppPictures
import com.theoriacodex.app.vision.ModelFailure
import com.theoriacodex.app.vision.ModelState
import com.theoriacodex.app.vision.VisualModelStore
import com.theoriacodex.data.repository.DescriptionProgress
import com.theoriacodex.data.repository.SettingDestinations
import com.theoriacodex.data.repository.VisionProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun rememberPictureTagsEntry(pictures: AppPictures, scope: CoroutineScope): SettingsPicturesEntry {
    val tagger by pictures.model.states.collectAsStateWithLifecycle()
    val description by pictures.descriptionModel.states.collectAsStateWithLifecycle()
    val summary = modelsSummary(tagger, description)
    return remember(pictures, summary) {
        SettingsPicturesEntry(summary) { onBack -> PictureTagsPage(pictures, scope, onBack) }
    }
}

internal fun modelsSummary(vararg states: ModelState): String {
    val downloading = states.filterIsInstance<ModelState.Downloading>().firstOrNull()
    return when {
        downloading != null -> "Downloading ${percent(downloading.bytes, downloading.total)}%"
        ModelState.Ready in states -> "On"
        states.any { it is ModelState.Failed && it.reason != ModelFailure.MISSING } -> "Download failed"
        else -> "Off"
    }
}

@Composable
internal fun PictureTagsPage(pictures: AppPictures, scope: CoroutineScope, onBack: () -> Unit) {
    val tagged by pictures.progress.collectAsStateWithLifecycle(VisionProgress(0, 0, 0))
    val described by pictures.descriptionProgress.collectAsStateWithLifecycle(DescriptionProgress(0, 0, 0))
    SettingsPageColumn {
        SettingsHeader(SettingDestinations.PictureTags.title, onBack, SETTINGS_PATH)
        ModelGroup(
            ModelCopy(
                title = null,
                pitch = "Tags pictures on this phone, for hidden tags, For You and save suggestions.",
                attribution = "WD ViT Tagger v3 by SmilingWolf, Apache License 2.0",
                deleteTitle = "Delete picture tags?",
                deleted = "the Library's picture tags",
            ),
            pictures.model, scope,
        ) {
            libraryProgress(tagged)?.let { summary ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(summary.count)
                    summary.frames?.let { Text(it) }
                    summary.pending?.let { Pending(it) }
                }
            }
        }
        ModelGroup(
            ModelCopy(
                title = "Search by description",
                pitch = "Finds Library posts from a description, like \u201Cumbrella in the rain\u201D.",
                attribution = "OpenCLIP ViT-B/32 (LAION-2B), MIT License",
                deleteTitle = "Delete description search?",
                deleted = "the Library's description index",
            ),
            pictures.descriptionModel, scope,
        ) {
            descriptionProgress(described)?.let { summary ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(summary.count)
                    summary.pending?.let { Pending(it) }
                }
            }
        }
    }
}

internal class ModelCopy(val title: String?, val pitch: String, val attribution: String, val deleteTitle: String, val deleted: String)

@Composable
internal fun ModelGroup(copy: ModelCopy, model: VisualModelStore, scope: CoroutineScope, ready: @Composable () -> Unit) {
    val context = LocalContext.current
    val state by model.states.collectAsStateWithLifecycle()
    var confirmDelete by rememberSaveable(model.id) { mutableStateOf(false) }
    val size = Formatter.formatShortFileSize(context, model.totalBytes)
    SettingsGroup(copy.title) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (state != ModelState.Ready) Text(copy.pitch)
            when (val download = state) {
                ModelState.Absent -> Button(onClick = model::download) { Text("Download ($size)") }
                is ModelState.Downloading -> {
                    LinearProgressIndicator(progress = { download.bytes.toFloat() / download.total }, Modifier.fillMaxWidth())
                    Text("${Formatter.formatShortFileSize(context, download.bytes)} of $size", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { scope.launch { model.delete() } }) { Text("Cancel") }
                }
                is ModelState.Failed -> if (download.reason == ModelFailure.MISSING) {
                    Text("Not available yet.")
                    OutlinedButton(onClick = model::download) { Text("Check again") }
                } else {
                    Text("Download failed.", color = MaterialTheme.colorScheme.error)
                    Button(onClick = model::download) { Text("Try again") }
                }
                ModelState.Ready -> {
                    ready()
                    OutlinedButton(onClick = { confirmDelete = true }) { Text("Delete") }
                }
            }
        }
    }
    Text(
        copy.attribution,
        Modifier.padding(horizontal = 4.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (confirmDelete) {
        ConfirmDialog(
            title = copy.deleteTitle,
            text = "Frees $size and removes ${copy.deleted}.",
            confirmLabel = "Delete",
            onConfirm = {
                confirmDelete = false
                scope.launch { model.delete() }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun Pending(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

internal data class LibraryProgress(val count: String, val frames: String?, val pending: String?)

internal fun libraryProgress(progress: VisionProgress): LibraryProgress? {
    if (progress.total == 0) return null
    val waiting = progress.awaitingFrames
    val frames = when (waiting) {
        0 -> null
        1 -> "1 video waiting on its frames"
        else -> "$waiting videos waiting on their frames"
    }
    val pending = when {
        waiting > 0 -> "Finishes while the phone is charging and idle on Wi-Fi"
        progress.tagged < progress.total -> CHARGING
        else -> null
    }
    return LibraryProgress("${progress.tagged} of ${progress.total} Library posts tagged", frames, pending)
}

internal fun descriptionProgress(progress: DescriptionProgress): LibraryProgress? {
    val searchable = progress.total - progress.unanalysable
    if (searchable <= 0) return null
    val pending = CHARGING.takeIf { progress.searchable < searchable }
    return LibraryProgress("${progress.searchable} of $searchable Library posts searchable", null, pending)
}

private const val CHARGING = "Finishes while the phone is charging on Wi-Fi"

private fun percent(bytes: Long, total: Long): Long = if (total <= 0) 0 else bytes * 100 / total
