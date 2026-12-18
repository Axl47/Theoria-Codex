package com.theoriacodex.app.viewer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.tags.LocalTagSuggestions
import com.theoriacodex.app.tags.compactTagCount
import com.theoriacodex.app.ui.components.ExpandedBottomSheet
import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.sourceAutocompletePrefix
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrailTagSheet(source: SourceKey, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val suggest = LocalTagSuggestions.current
    var input by remember { mutableStateOf("") }
    val asked = source to input
    val answered by produceState(asked to emptyList<TagSuggestion>(), asked) {
        val (askedSource, askedInput) = asked
        if (askedInput.isBlank()) return@produceState
        delay(SUGGEST_DEBOUNCE_MS)
        value = asked to suggest(askedSource, askedInput)
    }
    val suggestions = answered.second.takeIf { answered.first == asked }.orEmpty()
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    ExpandedBottomSheet(
        onDismiss,
        Modifier.feedsViewerActivity(),
        dragHandle = { if (shortOfHeight()) Spacer(Modifier.height(8.dp)) else BottomSheetDefaults.DragHandle() },
    ) {
        val compact = shortOfHeight()
        TrailTagField(input, compact, focus, { input = it }) { typedTag(source, input)?.let(onPick) }
        if (compact) {
            TrailTagSuggestionChips(suggestions, onPick)
        } else {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp).padding(bottom = 12.dp)) {
                items(suggestions, key = { it.text }) { suggestion -> TrailTagSuggestionRow(suggestion) { onPick(suggestion.text) } }
            }
        }
    }
}

@Composable
private fun shortOfHeight(): Boolean {
    val density = LocalDensity.current
    val left = LocalWindowInfo.current.containerSize.height - WindowInsets.ime.getBottom(density)
    return with(density) { left.toDp() } < SHORT_HEIGHT
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrailTagField(value: String, compact: Boolean, focus: FocusRequester, onChange: (String) -> Unit, onGo: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    BasicTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            .heightIn(min = if (compact) 40.dp else OutlinedTextFieldDefaults.MinHeight)
            .focusRequester(focus)
            .testTag("trail-tag-field"),
        textStyle = LocalTextStyle.current.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { onGo() }),
        singleLine = true,
        interactionSource = interaction,
        decorationBox = { field ->
            OutlinedTextFieldDefaults.DecorationBox(
                value = value,
                innerTextField = field,
                enabled = true,
                singleLine = true,
                visualTransformation = VisualTransformation.None,
                interactionSource = interaction,
                placeholder = { Text("Tag") },
                leadingIcon = if (compact) null else ({ Icon(Icons.Default.Search, contentDescription = null) }),
                contentPadding = if (compact) PaddingValues(horizontal = 16.dp) else OutlinedTextFieldDefaults.contentPadding(),
            )
        },
    )
}

@Composable
private fun ColumnScope.TrailTagSuggestionChips(suggestions: List<TagSuggestion>, onPick: (String) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = TWO_CHIP_ROWS)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        suggestions.forEach { suggestion ->
            val label = listOfNotNull(suggestion.text.replace('_', ' '), suggestion.count?.let(::compactTagCount)).joinToString(" · ")
            SuggestionChip(
                onClick = { onPick(suggestion.text) },
                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.testTag("trail-tag-suggestion-${suggestion.text}"),
            )
        }
    }
}

@Composable
private fun TrailTagSuggestionRow(suggestion: TagSuggestion, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(horizontal = 24.dp).testTag("trail-tag-suggestion-${suggestion.text}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(suggestion.text.replace('_', ' '), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        suggestion.count?.let { count ->
            Text(compactTagCount(count), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun typedTag(source: SourceKey, input: String): String? = sourceAutocompletePrefix(source, input.trim()).takeIf(String::isNotBlank)

private val SHORT_HEIGHT = 480.dp
private val TWO_CHIP_ROWS = 96.dp
private const val SUGGEST_DEBOUNCE_MS = 200L
