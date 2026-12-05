package com.theoriacodex.app.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.statistics.CodexStatisticsSummary
import com.theoriacodex.app.statistics.ComparedPost
import com.theoriacodex.app.statistics.ComparedRecap
import com.theoriacodex.app.statistics.StatsShareRecap
import com.theoriacodex.app.source.displayName
import androidx.compose.ui.platform.LocalConfiguration
import java.time.Month
import java.time.format.TextStyle
import com.theoriacodex.app.statistics.StatsShareFile
import com.theoriacodex.app.statistics.StatsShareOverall
import com.theoriacodex.app.statistics.buildStatsShare
import com.theoriacodex.app.statistics.compareStats
import com.theoriacodex.app.viewer.decodeViewerPostId
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.app.ui.components.SettingsHeader
import com.theoriacodex.app.ui.components.SettingsPageColumn

private enum class ComparedPostView(val label: String) { BOTH("Both"), THEIRS("Theirs"), YOURS("Yours") }

@Composable
fun StatsComparisonScreen(
    codices: List<CodexStatisticsSummary>,
    yourOverall: StatsShareOverall,
    theirs: StatsShareFile,
    availableSources: Collection<SourceKey>,
    previewPost: suspend (PostId) -> Post?,
    onOpenPost: (PostId) -> Unit,
    onBack: () -> Unit,
    yourRecap: StatsShareRecap? = null,
    hasYourYear: Boolean = true,
) {
    val comparison = remember(codices, theirs, yourRecap) { compareStats(buildStatsShare(codices).copy(recap = yourRecap), theirs) }
    val theirName = theirs.name ?: "Them"
    var view by rememberSaveable { mutableStateOf(ComparedPostView.BOTH) }
    val thumbnails = remember(codices) { codices.firstOrNull { it.thumbnails.isNotEmpty() }?.thumbnails.orEmpty() }
    val loadPost = remember(previewPost) { memoizedPostLoader(previewPost) }
    SettingsPageColumn {
        ComparisonIntro(theirs, comparison.recap, theirName, hasYourYear, onBack)
        StatsSectionTitle("Overall")
        ComparedOverall(yourOverall, theirs.overall, theirName)
        StatsSectionTitle("In Codices")
        StatsCard {
            ComparedValue("Time watching", comparison.yours.watchingMs, comparison.theirs.watchingMs, theirName, ::formatStatsDuration)
            ComparedValue("Time browsing", comparison.yours.browsingMs, comparison.theirs.browsingMs, theirName, ::formatStatsDuration)
            ComparedValue("Codex opens", comparison.yours.entries, comparison.theirs.entries, theirName, Long::toString)
            ComparedValue("Post opens", comparison.yours.postOpens, comparison.theirs.postOpens, theirName, Long::toString)
        }
        StatsSectionTitle("Codices")
        StatsCard {
            if (comparison.codices.isEmpty()) StatsCaption("No Codex activity on either side yet.")
            comparison.codices.forEach { codex ->
                ComparedValue(codex.name, codex.yourWatchingMs, codex.theirWatchingMs, theirName, ::formatStatsDuration)
            }
        }
        StatsSectionTitle("Top posts")
        StatsCard {
            StatsSegments(ComparedPostView.entries, view, { it.label }) { view = it }
            val posts = when (view) {
                ComparedPostView.BOTH -> comparison.postsInCommon
                ComparedPostView.THEIRS -> comparison.theirTopPosts
                ComparedPostView.YOURS -> comparison.yourTopPosts
            }
            if (posts.isEmpty()) StatsCaption(if (view == ComparedPostView.BOTH) "No top posts in common yet." else "No top posts yet.")
            posts.forEach { post ->
                ComparedPostRow(post, theirName, availableSources, thumbnails[post.key], loadPost, onOpenPost)
            }
        }
    }
}

private fun memoizedPostLoader(load: suspend (PostId) -> Post?): suspend (PostId) -> Post? {
    val loaded = HashMap<PostId, Post?>()
    return { id -> if (id in loaded) loaded[id] else load(id).also { loaded[id] = it } }
}

@Composable
private fun ComparedOverall(yours: StatsShareOverall, theirs: StatsShareOverall?, theirName: String) {
    StatsCard {
        if (theirs == null) {
            StatsCaption("$theirName didn't share overall stats.")
            return@StatsCard
        }
        listOf<Triple<String, (StatsShareOverall) -> Long, (Long) -> String>>(
            Triple("Time in the app", { it.timeInAppMs }, ::formatStatsDuration),
            Triple("Time browsing", { it.browsingMs }, ::formatStatsDuration),
            Triple("Time watching", { it.watchingMs }, ::formatStatsDuration),
            Triple("Time in Codices", { it.codexMs }, ::formatStatsDuration),
            Triple("Time reading", { it.readingMs }, ::formatStatsDuration),
            Triple("Time on anime", { it.animeMs }, ::formatStatsDuration),
            Triple("App opens", { it.appOpens }, Long::toString),
            Triple("Posts watched", { it.postsWatched }, Long::toString),
            Triple("Posts saved", { it.postsSaved }, Long::toString),
            Triple("Searches", { it.searches }, Long::toString),
        ).forEach { (label, value, format) -> ComparedValue(label, value(yours), value(theirs), theirName, format) }
    }
}

@Composable
private fun ComparisonIntro(theirs: StatsShareFile, recap: ComparedRecap?, theirName: String, hasYourYear: Boolean, onBack: () -> Unit) {
    SettingsHeader(theirs.year?.let { "$it: You vs $theirName" } ?: "You vs $theirName", onBack, SETTINGS_PATH)
    if (theirs.year != null && !hasYourYear) StatsCaption("You have no stats recorded for ${theirs.year} yet.")
    if (recap != null) {
        StatsSectionTitle("Recap")
        ComparedRecapCard(recap, theirName)
    }
}

@Composable
private fun ComparedRecapCard(recap: ComparedRecap, theirName: String) {
    val locale = LocalConfiguration.current.locales[0]
    fun month(value: Int?) = value?.let { Month.of(it).getDisplayName(TextStyle.FULL, locale) }
    StatsCard {
        if (recap.sharedTags.isNotEmpty()) ComparedText("Top tags you share", recap.sharedTags.joinToString())
        ComparedPair("Peak month", month(recap.yourPeakMonth), month(recap.theirPeakMonth), theirName)
        ComparedPair("Top creator", recap.yourTopCreator, recap.theirTopCreator, theirName)
        ComparedPair("Top source", recap.yourTopSource?.displayName(), recap.theirTopSource?.displayName(), theirName)
    }
}

@Composable
private fun ComparedPair(label: String, yours: String?, theirs: String?, theirName: String) {
    if (yours == null && theirs == null) return
    ComparedText(label, "You ${yours ?: "—"} · $theirName ${theirs ?: "—"}")
}

@Composable
private fun ComparedText(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        StatsCaption(value)
    }
}

@Composable
private fun ComparedValue(label: String, yours: Long, theirs: Long, theirName: String, format: (Long) -> String) {
    val peak = maxOf(yours, theirs).coerceAtLeast(1L).toFloat()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        ComparedBar("You", format(yours), yours / peak, MaterialTheme.colorScheme.primary)
        ComparedBar(theirName, format(theirs), theirs / peak, MaterialTheme.colorScheme.tertiary)
    }
}

@Composable
private fun ComparedBar(owner: String, value: String, fraction: Float, color: androidx.compose.ui.graphics.Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            owner, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        StatsCaption(value)
    }
    LinearProgressIndicator(
        progress = { fraction.coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth().height(6.dp),
        color = color,
        drawStopIndicator = {},
    )
}

@Composable
private fun ComparedPostRow(
    post: ComparedPost,
    theirName: String,
    availableSources: Collection<SourceKey>,
    retainedThumbnail: String?,
    loadPost: suspend (PostId) -> Post?,
    onOpenPost: (PostId) -> Unit,
) {
    val postId = remember(post.key) { decodeViewerPostId(post.key) }
    val openable = postId != null && postId.source in availableSources
    val thumbnail = rememberStatsPostThumbnail(post.key, retainedThumbnail) { id -> if (openable) loadPost(id) else null }
    Row(
        Modifier.fillMaxWidth().sizeIn(minHeight = 48.dp).clip(RoundedCornerShape(10.dp))
            .clickable(enabled = openable, role = Role.Button, onClickLabel = "Open post") { postId?.let(onOpenPost) },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatsPostThumbnail(post.key, thumbnail)
        Column(Modifier.weight(1f)) {
            Text(post.label, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            StatsCaption("You ${post.yourOpens} · $theirName ${post.theirOpens} opens")
            if (!openable) StatsCaption("This site isn't set up here")
        }
    }
}
