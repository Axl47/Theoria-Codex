package com.theoriacodex.app.imagelookup

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.search.omnibox.OmniboxEntry
import com.theoriacodex.app.search.omnibox.OmniboxKind
import com.theoriacodex.app.settings.SettingsPage
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.ui.TheoriaShell
import com.theoriacodex.app.ui.components.PostThumbnail
import com.theoriacodex.app.ui.openSettings
import com.theoriacodex.app.ui.openViewerSession
import com.theoriacodex.app.vision.PictureResult
import com.theoriacodex.app.ui.yieldToImageDelivery
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchTermGroup
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.PredictedTag
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal fun imageLookupOmniboxEntry(): OmniboxEntry =
    OmniboxEntry.Action(OmniboxKind.IMAGE_SEARCH, "Search by image", keywords = listOf("image", "picture", "photo")) { IncomingImages.requestPick() }

@Composable
internal fun ImageLookupHost(shell: TheoriaShell) {
    val pictures = shell.container.pictures
    val owner = viewModel(key = "image-lookup") {
        ImageLookupViewModel(
            read = { uri -> readIncomingPicture(shell.appContext, uri) },
            analyse = { picture -> pictures?.tagger?.analyzePicture(picture) ?: PictureResult.Unavailable },
            copies = { hash, embedding, modelId -> pictures?.likeness?.copies(hash, embedding, modelId).orEmpty() },
            resolve = { id -> shell.features.offlineMedia.store.find(id) ?: shell.data.codexRepository.getPost(id) },
            baseRates = { pictures?.tagger?.baseRates().orEmpty() },
            modelId = { pictures?.tagger?.modelId },
        )
    }
    val offered by IncomingImages.offered.collectAsStateWithLifecycle()
    LaunchedEffect(offered) {
        val request = offered?.takeIf(IncomingImages::take) ?: return@LaunchedEffect
        when (request) {
            is ImageLookupRequest.Open -> {
                shell.yieldToImageDelivery()
                owner.start(request.uri)
            }
            is ImageLookupRequest.Close -> owner.dismiss()
        }
    }
    val profileId = shell.owners.settings.state.collectAsStateWithLifecycle().value.activeProfile.profileId
    var lookedUpFor by remember { mutableStateOf(profileId) }
    LaunchedEffect(profileId) {
        if (profileId != lookedUpFor) owner.refresh()
        lookedUpFor = profileId
    }
    val enabled by remember { shell.data.settingsRepository.observeSettings().map { it.runtime.enabledSources } }
        .collectAsStateWithLifecycle(emptySet())
    val activity = LocalActivity.current
    DisposableEffect(owner) {
        onDispose { if (activity?.isChangingConfigurations != true) owner.dismiss() }
    }
    val state by owner.state.collectAsStateWithLifecycle()
    val registry = shell.sources.registry
    ImageLookupSheet(
        state = state,
        sources = { count ->
            sourcesFitting(count, registry.availableSources().filter(enabled::contains).sortedBy { it.displayName() }) { registry.adapterFor(it)?.capabilities?.searchTermLimit }
        },
        onDismiss = owner::dismiss,
        onToggle = owner::toggle,
        onSearch = { groups, source ->
            owner.dismiss()
            shell.searchTags(groups, emptyList(), source?.let(QueryMode::Source) ?: QueryMode.Unified)
        },
        onOpen = { matches, index ->
            owner.dismiss()
            shell.scope.launch {
                val first = matches[index].id
                shell.openViewerSession("image-lookup:${first.source.id}:${first.sourcePostId}", matches, startIndex = index)
            }
        },
        onPictureTags = {
            owner.dismiss()
            shell.openSettings(SettingsPage.PICTURE_TAGS)
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ImageLookupSheet(
    state: ImageLookupState,
    sources: (Int) -> List<SourceKey>,
    onDismiss: () -> Unit,
    onToggle: (PredictedTag) -> Unit,
    onSearch: (List<SearchTermGroup>, SourceKey?) -> Unit,
    onOpen: (List<Post>, Int) -> Unit,
    onPictureTags: () -> Unit,
) {
    if (state == ImageLookupState.Idle) return
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (state) {
                ImageLookupState.Idle -> Unit
                ImageLookupState.Reading -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                ImageLookupState.Unreadable -> Text("This image could not be opened.")
                is ImageLookupState.Found -> FoundContent(state, sources, onToggle, onSearch, onOpen, onPictureTags)
            }
        }
    }
}

@Composable
private fun FoundContent(
    state: ImageLookupState.Found,
    sources: (Int) -> List<SourceKey>,
    onToggle: (PredictedTag) -> Unit,
    onSearch: (List<SearchTermGroup>, SourceKey?) -> Unit,
    onOpen: (List<Post>, Int) -> Unit,
    onPictureTags: () -> Unit,
) {
    Image(
        bitmap = remember(state.picture) { state.picture.asImageBitmap() },
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.size(THUMBNAIL).clip(RoundedCornerShape(8.dp)),
    )
    if (state.matches.isNotEmpty()) {
        Text("In your Library", style = MaterialTheme.typography.titleSmall)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(state.matches, key = { _, post -> post.id.toString() }) { index, post ->
                Box(
                    modifier = Modifier.size(THUMBNAIL).clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .semantics { contentDescription = "Saved match ${index + 1}" }
                        .clickable { onOpen(state.matches, index) },
                ) { PostThumbnail(post, Modifier.size(THUMBNAIL), cachedOnly = true) }
            }
        }
    }
    when {
        state.tagsNeedModel -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Tags need Picture tags", modifier = Modifier.weight(1f))
            TextButton(onClick = onPictureTags) { Text("Open") }
        }
        state.tags.isNotEmpty() -> TagSearch(state, sources, onToggle, onSearch)
        state.matches.isEmpty() -> Text("Nothing found")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagSearch(
    state: ImageLookupState.Found,
    sources: (Int) -> List<SourceKey>,
    onToggle: (PredictedTag) -> Unit,
    onSearch: (List<SearchTermGroup>, SourceKey?) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        state.tags.forEach { tag ->
            FilterChip(selected = tag.selected, onClick = { onToggle(tag.tag) }, label = { Text(tag.label) })
        }
    }
    val groups = state.tags.searchGroups()
    val fitting = sources(groups.size)
    var choosing by remember { mutableStateOf(false) }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        Box {
            IconButton(enabled = groups.isNotEmpty() && fitting.isNotEmpty(), onClick = { choosing = true }) {
                Icon(Icons.Default.ArrowDropDown, contentDescription = "Search one site")
            }
            DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                fitting.forEach { source ->
                    DropdownMenuItem(text = { Text(source.displayName()) }, onClick = {
                        choosing = false
                        onSearch(groups, source)
                    })
                }
            }
        }
        Button(enabled = groups.isNotEmpty(), onClick = { onSearch(groups, null) }) { Text("Search") }
    }
}

private val THUMBNAIL = 72.dp
