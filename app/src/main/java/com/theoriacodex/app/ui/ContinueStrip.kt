package com.theoriacodex.app.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.recents.recentSearchPresentation
import com.theoriacodex.app.resume.CONTINUE_WINDOW_MS
import com.theoriacodex.app.resume.ContinueItem
import com.theoriacodex.app.source.displayName
import com.theoriacodex.domain.series.title
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf

@Composable
internal fun ContinueStrip(shell: TheoriaShell) {
    val owner = viewModel<ContinueViewModel>(key = "continue-strip") {
        ContinueViewModel(shell.data.recentsRepository, shell.data.readingPositions, shell.container.series?.repository, { id -> shell.container.series?.downloads?.onDevice(id) ?: flowOf(emptySet()) })
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(owner, lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { owner.refresh() } }
    val item by owner.item.collectAsStateWithLifecycle()
    val shown = item ?: return
    LaunchedEffect(shown) {
        delay((shown.atEpochMs + CONTINUE_WINDOW_MS - System.currentTimeMillis() + 1L).coerceAtLeast(0L))
        owner.refresh()
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(CONTINUE_STRIP_TAG)
            .clickable { shell.resume(shown) }.padding(horizontal = 4.dp),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(shown.icon(), contentDescription = null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Text(shown.title(), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun ContinueItem.icon() = when (this) {
    is ContinueItem.Gallery -> Icons.Default.PhotoLibrary
    is ContinueItem.Chapter -> Icons.Default.AutoStories
    is ContinueItem.Search -> Icons.Default.Search
}

private fun ContinueItem.title(): String = when (this) {
    is ContinueItem.Gallery -> entry.post.let { it.title?.takeIf(String::isNotBlank) ?: it.authorName ?: it.id.source.displayName() }
    is ContinueItem.Chapter -> "${resumable.series.title} · ${resumable.entry.entry.title}"
    is ContinueItem.Search -> recentSearchPresentation(entry).title
}

private fun TheoriaShell.resume(item: ContinueItem) {
    when (item) {
        is ContinueItem.Gallery -> openRecentSection(listOf(item.entry), 0, item.entry.section)
        is ContinueItem.Chapter -> navController.navigate(AppRoute.series(item.resumable.series.id, item.resumable.entry.entry.address))
        is ContinueItem.Search -> openHistoricalSearch(item.entry)
    }
}

const val CONTINUE_STRIP_TAG = "continue-strip"
