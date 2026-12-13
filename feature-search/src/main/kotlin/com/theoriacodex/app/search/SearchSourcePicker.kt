package com.theoriacodex.app.search

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.ui.components.DropdownChip
import com.theoriacodex.app.ui.components.SourceScopeIndicator
import com.theoriacodex.app.ui.components.SourceSheetSelection
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SourceKey

@Composable
internal fun SearchSourcePicker(
    draftSourceScope: SearchSourceScope,
    sources: List<SourceKey>,
    unifiedSources: Set<SourceKey>,
    onOpen: () -> Unit = {},
    onModeSelected: (QueryMode) -> Unit,
    onSourcesSelected: (Set<SourceKey>) -> Unit,
    onTemporarySourceToggled: (SourceKey) -> Unit,
    onOpenSourceMix: (() -> Unit)? = null,
    outcome: SearchSourceOutcome? = null,
    recovery: SearchSourceRecovery = SearchSourceRecovery(),
) {
    var expanded by remember { mutableStateOf(false) }
    val scopeLabel = when (draftSourceScope) {
        SearchSourceScope.GlobalUnified -> "Unified, ${unifiedSources.size} sources"
        is SearchSourceScope.Single -> draftSourceScope.source.displayName()
        is SearchSourceScope.Temporary -> "Unified, ${draftSourceScope.sources.size} sources"
    }
    val outcomeLabel = outcome?.let { ", ${it.succeeded} of ${it.attempted} succeeded" }.orEmpty()
    Box {
        DropdownChip(
            onClick = {
                onOpen()
                expanded = true
            },
            onClickLabel = "Choose sources",
            modifier = Modifier.semantics { contentDescription = "Search source: $scopeLabel$outcomeLabel" },
        ) {
            Box(Modifier.clearAndSetSemantics {}) {
                SourceScopeIndicator(
                    (draftSourceScope as? SearchSourceScope.Single)?.source,
                    outcome?.attempted
                        ?: (draftSourceScope as? SearchSourceScope.Temporary)?.sources?.size
                        ?: unifiedSources.size,
                    outcome?.succeeded,
                )
            }
        }
        if (expanded) {
            SearchSourceSheet(
                selection = SourceSheetSelection(sources, draftSourceScope.explicitSources.toSet(), unifiedSources),
                failures = outcome?.failures.orEmpty(),
                recovery = recovery,
                onModeSelected = onModeSelected,
                onSourcesSelected = onSourcesSelected,
                onTemporarySourceToggled = onTemporarySourceToggled,
                onOpenSourceMix = onOpenSourceMix,
                onDismiss = { expanded = false },
            )
        }
    }
}
