package com.theoriacodex.app.recommend

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.ui.components.FilterChoiceChip
import kotlinx.coroutines.launch

internal class MoodCallbacks(
    val onDeal: suspend (sentence: String, without: Set<String>) -> MoodLookup,
    val onEdit: () -> Unit,
    val onRemove: () -> Unit,
)

@Composable
internal fun MoodChip(sentence: String?, callbacks: MoodCallbacks) {
    val colors = MaterialTheme.colorScheme
    if (sentence == null) {
        return ForYouLaneChip(
            "Mood", Icons.Default.Add, colors.surfaceContainerHigh, colors.primary, callbacks.onEdit, emptyList(),
            Modifier.testTag(FOR_YOU_MOOD_TAG), onClickLabel = "Type a mood",
        )
    }
    InputChip(
        selected = true, onClick = callbacks.onEdit, shape = CircleShape, modifier = Modifier.testTag(FOR_YOU_MOOD_TAG),
        colors = InputChipDefaults.inputChipColors(
            selectedContainerColor = colors.primaryContainer, selectedLabelColor = colors.onPrimaryContainer, selectedTrailingIconColor = colors.onPrimaryContainer,
        ),
        label = { Text(sentence, Modifier.widthIn(max = 240.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingIcon = {
            Icon(Icons.Default.Close, "Remove mood", Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = callbacks.onRemove).padding(4.dp).size(18.dp))
        },
    )
}

@Composable
internal fun MoodField(mood: ForYouMood, onDeal: suspend (String, Set<String>) -> MoodLookup, onDone: () -> Unit) {
    val draft = remember { MoodDraft(mood) }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(focus) { focus.requestFocus() }
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
        OutlinedTextField(
            draft.text,
            onValueChange = draft::type,
            modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag(FOR_YOU_MOOD_FIELD_TAG),
            label = { Text("Mood") },
            trailingIcon = if (draft.looking) ({ CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }) else null,
            supportingText = draft.problem?.let { { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) } },
            isError = draft.problem != null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { scope.launch { if (draft.deal(onDeal)) onDone() } }),
        )
        if (draft.unchanged) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (mood.tags + mood.without).forEach { tag ->
                    FilterChoiceChip(tag.replace('_', ' '), tag !in draft.without) {
                        draft.toggle(tag)
                        keyboard?.show()
                    }
                }
            }
        }
    }
}

@Stable
private class MoodDraft(private val mood: ForYouMood) {
    var text by mutableStateOf(mood.sentence.orEmpty().let { TextFieldValue(it, TextRange(it.length)) })
        private set
    var without by mutableStateOf(mood.without)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    var looking by mutableStateOf(false)
        private set

    private val sentence get() = text.text.trim()
    val unchanged get() = sentence == mood.sentence

    fun type(value: TextFieldValue) {
        if (value.text != text.text) problem = null
        text = value
    }

    fun toggle(tag: String) {
        without = if (tag in without) without - tag else without + tag
        problem = null
    }

    suspend fun deal(onDeal: suspend (String, Set<String>) -> MoodLookup): Boolean {
        if (looking || sentence.isEmpty()) return false
        looking = true
        try {
            val found = onDeal(sentence, if (unchanged) without else emptySet())
            problem = when (found) {
                is MoodLookup.Found -> null
                MoodLookup.NoTags -> "No matching tags. Name things you’d see, like rain or a train."
                MoodLookup.Unreachable -> "Couldn’t reach your sources"
            }
            return found is MoodLookup.Found
        } finally {
            looking = false
        }
    }
}

const val FOR_YOU_MOOD_TAG = "for-you-mood"
const val FOR_YOU_MOOD_FIELD_TAG = "for-you-mood-field"
