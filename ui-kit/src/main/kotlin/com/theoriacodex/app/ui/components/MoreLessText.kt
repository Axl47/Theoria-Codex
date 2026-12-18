package com.theoriacodex.app.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun MoreLessText(
    text: String?,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    top: @Composable () -> Unit = {},
    hidden: (@Composable () -> Unit)? = null,
) {
    val hasHiddenContent = hidden != null
    var overflowed by remember(text) { mutableStateOf(false) }
    val expandable = overflowed || hasHiddenContent || expanded
    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize()
            .clickable(enabled = expandable, role = Role.Button, onClick = onToggle)
            .padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        top()
        if (text != null) {
            CollapsibleText(
                text = text,
                expanded = expanded,
                showMore = !expanded && (overflowed || hasHiddenContent),
                onOverflow = { overflowed = it },
            )
        }
        if (expanded) hidden?.invoke()
        if (expanded || (text == null && hasHiddenContent)) {
            MoreLessToggle(expanded = expanded, modifier = Modifier.align(Alignment.End))
        }
    }
}

@Composable
private fun CollapsibleText(text: String, expanded: Boolean, showMore: Boolean, onOverflow: (Boolean) -> Unit) {
    val background = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxWidth()) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else COLLAPSED_LINES,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) onOverflow(it.hasVisualOverflow) },
        )
        if (showMore) {
            val fade = remember(background) {
                Brush.horizontalGradient(0f to Color.Transparent, 0.35f to background, 1f to background)
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .background(fade)
                    .padding(start = 28.dp),
            ) {
                MoreLessToggle(expanded = false)
            }
        }
    }
}

@Composable
private fun MoreLessToggle(expanded: Boolean, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = if (expanded) "Less" else "More",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Icon(
            imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(18.dp),
        )
    }
}

private const val COLLAPSED_LINES = 3
