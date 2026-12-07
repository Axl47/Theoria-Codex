package com.theoriacodex.app.codex

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.vision.PhraseRank
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState

class PhraseSearch(
    val ready: Boolean,
    val phrase: String?,
    val result: PhraseRank?,
    val onApply: (String) -> Unit,
    val onClear: () -> Unit,
    val revision: Int = 0,
) {
    internal val applied: Boolean get() = phrase != null
    internal val ranking: Boolean get() = applied && result == null

    internal fun waiting(current: Boolean): Boolean = ranking || (applied && !current)
    val notSearched: Int get() = (result as? PhraseRank.Ranked)?.notSearched.takeIf { applied } ?: 0

    internal val emptyMessage: String? get() = when (result.takeIf { applied }) {
        null -> null
        is PhraseRank.Ranked -> "No matching posts"
        PhraseRank.Failed -> "Search failed."
        PhraseRank.Unavailable -> "Description search isn't downloaded."
    }

    internal val order: PhraseOrder? get() = if (!applied) null else (result as? PhraseRank.Ranked)
        ?.let { PhraseOrder(it.scores, it.shown) } ?: PhraseOrder(emptyMap(), 0)
}

internal data class PhraseOrder(val scores: Map<PostId, Float>, val shown: Int) {
    fun rank(posts: List<Post>): List<Post> = posts.filter { it.id in scores }.sortedByDescending { scores.getValue(it.id) }
}

@Composable
internal fun PhraseScrollEffect(revision: Int, current: Boolean, grid: LazyStaggeredGridState) {
    var scrolledFor by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(revision, current) {
        if (!current || revision == scrolledFor) return@LaunchedEffect
        grid.scrollToItem(0)
        scrolledFor = revision
    }
}

@Composable
internal fun PhraseChip(phrase: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(phrase, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp).clearAndSetSemantics {}) },
        leadingIcon = { Icon(Icons.Default.ImageSearch, contentDescription = null, Modifier.size(18.dp)) },
        trailingIcon = if (selected) ({ Icon(Icons.Default.Close, contentDescription = null, Modifier.size(18.dp)) }) else null,
        modifier = Modifier.semantics {
            contentDescription = if (selected) "Remove description search: $phrase" else "Search by description: $phrase"
        },
    )
}
