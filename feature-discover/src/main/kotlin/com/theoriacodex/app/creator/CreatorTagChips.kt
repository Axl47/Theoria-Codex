package com.theoriacodex.app.creator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.tags.TagPickerChip
import com.theoriacodex.app.tags.TagCount
import com.theoriacodex.app.tags.topTags
import com.theoriacodex.app.ui.navigation.LocalTrailOpener
import com.theoriacodex.app.ui.navigation.TrailOpener
import com.theoriacodex.app.ui.navigation.TrailOutcome
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.coroutines.SoleJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive

internal fun creatorTopTags(creator: CreatorProfile, posts: List<Post>): List<TagCount> {
    val ownTags = listOfNotNull(creator.uploadsQuery, creator.profileId, creator.displayName).mapTo(HashSet(), ::tagIdentity)
    return topTags(posts, CREATOR_TAG_LIMIT, counted = 2..Int.MAX_VALUE, includeTerm = { term ->
        term.isGeneralTag && tagIdentity(term.value) !in ownTags
    })
}

private fun tagIdentity(tag: String): String = tag.trim().lowercase().replace(' ', '_')

@Stable
internal class CreatorTrailStarts(scope: CoroutineScope) {
    var busy by mutableStateOf<String?>(null)
        private set
    val empty = mutableStateListOf<String>()
    private val job = SoleJob(scope)

    fun canStart(tag: String): Boolean = busy == null && tag !in empty

    fun start(opener: TrailOpener, request: TrailRequest.Tag) {
        if (!canStart(request.tag)) return
        busy = request.tag
        job.launchIfIdle {
            try {
                if (opener.openTrail(request) == TrailOutcome.Empty) empty += request.tag
            } finally {
                if (isActive) busy = null
            }
        }
    }

    fun cancel() = job.cancel()
}

@Composable
internal fun rememberCreatorTrailStarts(creator: CreatorProfile): CreatorTrailStarts {
    val scope = rememberCoroutineScope()
    val starts = remember(creator, scope) { CreatorTrailStarts(scope) }
    DisposableEffect(starts) { onDispose(starts::cancel) }
    return starts
}

@Composable
internal fun CreatorTagChips(creator: CreatorProfile, posts: List<Post>, starts: CreatorTrailStarts) {
    val opener = LocalTrailOpener.current
    val tags = remember(creator, posts) { creatorTopTags(creator, posts) }
    if (opener == TrailOpener.None || tags.isEmpty()) return
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(tags, key = TagCount::tag) { tag ->
            TagPickerChip(
                label = tag.tag,
                count = null,
                compact = true,
                tapLabel = "Start a trail from ${tag.tag}",
                enabled = starts.canStart(tag.tag),
                stateSuffix = "no posts".takeIf { tag.tag in starts.empty },
                onTap = { starts.start(opener, TrailRequest.Tag(tag.tag, creator.source, context = null, from = tag.from)) },
            )
        }
    }
}

private const val CREATOR_TAG_LIMIT = 8
