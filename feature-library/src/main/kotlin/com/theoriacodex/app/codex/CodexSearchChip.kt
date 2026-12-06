package com.theoriacodex.app.codex

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun CodexSearchChip(description: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    AssistChip(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        label = { Icon(Icons.Default.Search, contentDescription = description, modifier = Modifier.size(18.dp)) },
    )
}
