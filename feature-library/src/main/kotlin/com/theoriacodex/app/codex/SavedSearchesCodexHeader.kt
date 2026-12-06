package com.theoriacodex.app.codex

import com.theoriacodex.app.ui.components.ExpandedBottomSheet
import com.theoriacodex.app.ui.components.FeedView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.domain.model.Post

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedSearchesCodexHeader(
    owner: SavedSearchesCodexViewModel,
    entries: List<SavedSearchEntry>,
    feed: FeedView,
    posts: List<Post>,
    gridState: LazyStaggeredGridState,
    onBack: () -> Unit,
    onManage: () -> Unit,
    onMoreLike: (List<Post>) -> Unit,
) {
    LiveCodexHeader("Searches", SAVED_SEARCHES_CODEX_ID, owner,
        entries.associate { it.id to it.name }, feed, posts, gridState,
        onBack, branches = "Searches", manageLabel = "Edit", onManage = onManage, onMoreLike = onMoreLike)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedSearchesManagementSheet(
    entries: List<SavedSearchEntry>,
    restoreState: FeedFabRestoreState,
    onChange: (FeedFabRestoreState) -> Unit,
    actions: SavedSearchActions,
    onDismiss: () -> Unit,
    newCounts: Map<String, Int> = emptyMap(),
) {
    ExpandedBottomSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SavedSearchesCodexFilters(entries, restoreState, onChange, actions, newCounts)
        }
    }
}
