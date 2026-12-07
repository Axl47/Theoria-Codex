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
import com.theoriacodex.domain.vision.PhraseRank
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import com.theoriacodex.app.ui.components.RetainedFrames
import com.theoriacodex.app.ui.components.rememberComputedOffMain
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
    internal val ranked: PhraseRank.Ranked? get() = (result as? PhraseRank.Ranked).takeIf { applied }
    internal val shown: Int? get() = ranked?.shown
    val notSearched: Int get() = ranked?.notSearched ?: 0

    internal val emptyMessage: String? get() = when (result.takeIf { applied }) {
        null -> null
        is PhraseRank.Ranked -> "No matching posts"
        PhraseRank.Failed -> "Search failed."
        PhraseRank.Unavailable -> "Description search isn't downloaded."
    }
}

private class RankedFor(val result: PhraseRank.Ranked?, val revision: Int, val posts: List<Post>) {
    fun keepingOnly(current: List<Post>): RankedFor {
        if (result == null) return this
        val ids = current.mapTo(HashSet()) { it.id }
        return RankedFor(result, revision, posts.filter { it.id in ids })
    }
}

private val RankedFrames = RetainedFrames<Post, RankedFor>()

@Composable
fun rememberRankedPosts(posts: List<Post>?, phraseSearch: PhraseSearch, retainKey: String): List<Post>? {
    if (posts == null) return null
    val ranked = phraseSearch.ranked
    val revision = phraseSearch.revision
    val frame = rememberComputedOffMain(posts, ranked, revision, retainKey = RankedFrames.at(retainKey), extend = { it.value.keepingOnly(posts) }) {
        RankedFor(ranked, revision, ranked?.let { result -> posts.filter { it.id in result.scores }.sortedByDescending { result.scores.getValue(it.id) } }.orEmpty())
    }
    return when {
        !phraseSearch.applied -> posts
        phraseSearch.result == null -> null
        ranked == null -> emptyList()
        else -> frame.posts.takeIf { frame.result == ranked && frame.revision == revision }
    }
}

@Composable
internal fun PhraseScrollEffect(revision: Int, ready: Boolean, grid: LazyStaggeredGridState) {
    var scrolledFor by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(revision, ready) {
        if (!ready || revision == scrolledFor) return@LaunchedEffect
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
