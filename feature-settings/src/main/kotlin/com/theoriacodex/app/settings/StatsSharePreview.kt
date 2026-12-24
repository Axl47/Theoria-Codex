package com.theoriacodex.app.settings

import com.theoriacodex.data.repository.CodexPostStatistics
import com.theoriacodex.data.repository.SettingDestinations
import com.theoriacodex.app.ui.ScreenBackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.statistics.CodexStatisticsSummary
import com.theoriacodex.app.statistics.ProfileStatistics
import com.theoriacodex.app.statistics.StatsShareFile
import com.theoriacodex.app.statistics.StatsShareOverall
import com.theoriacodex.app.statistics.StatsShareRecap
import com.theoriacodex.app.statistics.StatsShareRecapInputs
import com.theoriacodex.app.statistics.buildStatsShareRecap
import com.theoriacodex.app.statistics.isBuiltInSourcePostKey
import com.theoriacodex.app.statistics.recapSavedPostLabels
import com.theoriacodex.app.statistics.recapSaveCounts
import com.theoriacodex.app.source.displayName
import com.theoriacodex.domain.model.SourceKey
import androidx.compose.ui.platform.LocalConfiguration
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale
import com.theoriacodex.app.statistics.StatsShareTotals
import com.theoriacodex.app.statistics.buildStatsShareForProfiles
import com.theoriacodex.app.statistics.compareStats
import com.theoriacodex.app.statistics.hasShareableActivity
import com.theoriacodex.app.statistics.profileCodexShareKey
import com.theoriacodex.app.statistics.shareCodex
import com.theoriacodex.app.statistics.shareOverallForProfiles
import com.theoriacodex.app.ui.components.rememberComputedOffMain
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.theoriacodex.app.ui.components.SettingsHeader
import com.theoriacodex.app.ui.components.SettingsGroup
import com.theoriacodex.app.ui.components.SettingsRowDivider
import com.theoriacodex.app.ui.components.SettingsRow
import com.theoriacodex.app.ui.components.SettingsPageColumn

private val StringSetSaver = listSaver<Set<String>, String>({ it.toList() }, { it.toSet() })

private fun Set<String>.withMember(key: String, present: Boolean): Set<String> = if (present) this + key else this - key

@Composable
fun StatsSharePreview(
    profiles: List<ProfileStatistics>,
    activeProfileId: String,
    actions: StatsActions,
    onOpenPost: (PostId) -> Unit,
    onBack: () -> Unit,
    year: Int? = null,
    recapInputs: Map<String, StatsShareRecapInputs> = emptyMap(),
) {
    var name by rememberSaveable { mutableStateOf("") }
    var includeRecap by rememberSaveable(year) { mutableStateOf(year != null) }
    var includedProfiles by rememberSaveable(activeProfileId, year, stateSaver = StringSetSaver) { mutableStateOf(setOf(activeProfileId)) }
    var includeOverall by rememberSaveable { mutableStateOf(true) }
    var excludedCodices by rememberSaveable(activeProfileId, year, stateSaver = StringSetSaver) { mutableStateOf(emptySet<String>()) }
    var excludedPosts by rememberSaveable(activeProfileId, year, stateSaver = StringSetSaver) { mutableStateOf(emptySet<String>()) }
    var openCodexKey by rememberSaveable(activeProfileId, year) { mutableStateOf<String?>(null) }
    var selectedProfileId by rememberSaveable(activeProfileId, year) { mutableStateOf(activeProfileId) }
    val openCodex = remember(profiles, openCodexKey) {
        profiles.firstNotNullOfOrNull { profile ->
            profile.codices.firstOrNull { profileCodexShareKey(profile.profileId, it.codexId) == openCodexKey }?.let { profile.profileId to it }
        }
    }
    val recapYear = year?.takeIf { includeRecap }
    if (openCodex != null) {
        val (profileId, codex) = openCodex
        ScreenBackHandler { openCodexKey = null }
        ShareCodexPosts(
            codex, excludedPosts, year != null, recapInputs[profileId].takeIf { recapYear != null }, actions.previewPost, onOpenPost,
            onIncludedChange = { key, included -> excludedPosts = excludedPosts.withMember(key, !included) },
            onBack = { openCodexKey = null },
        )
        return
    }
    val overall = remember(profiles, includedProfiles) { shareOverallForProfiles(profiles, includedProfiles) }
    val buildFile = {
        val recap = recapYear?.let { buildStatsShareRecap(it, recapInputs, includedProfiles, excludedCodices, excludedPosts) }
        buildStatsShareForProfiles(profiles, includedProfiles, excludedCodices, excludedPosts, name, includeOverall, year, recap)
    }
    val file = rememberComputedOffMain(profiles, includedProfiles, excludedCodices, excludedPosts, name, includeOverall, recapYear, recapInputs) {
        buildFile()
    }
    val totals = remember(file) { compareStats(file, StatsShareFile()).yours }
    val selected = profiles.firstOrNull { it.profileId == selectedProfileId } ?: profiles.firstOrNull()
    SettingsPageColumn {
        SettingsHeader(year?.let { "Share $it stats" } ?: SettingDestinations.ShareStats.title, onBack, SETTINGS_PATH)
        StatsCaption(shareDisclosure(year, includeRecap))
        if (profiles.size > 1 && selected != null) {
            ShareProfileTabs(profiles, selected.profileId, includedProfiles) { selectedProfileId = it }
            ShareProfileToggle(selected, selected.profileId in includedProfiles) { included ->
                includedProfiles = includedProfiles.withMember(selected.profileId, included)
            }
        }
        ShareNameCard(name) { name = it.take(60) }
        if (overall != null) ShareOverall(overall, includeOverall) { includeOverall = it }
        if (year != null) ShareRecapToggle(file.recap, includeRecap) { includeRecap = it }
        ShareTotalsCard(totals, codexCount = file.codices.orEmpty().size, profileCount = includedProfiles.size)
        StatTiles("Codex opens" to totals.entries, "Post opens" to totals.postOpens)
        if (selected != null) {
            ShareCodices(
                selected, selected.profileId in includedProfiles, excludedCodices, excludedPosts, builtInPostsOnly = year != null,
                recapInputs[selected.profileId].takeIf { recapYear != null },
                onIncludedChange = { key, included -> excludedCodices = excludedCodices.withMember(key, !included) },
                onOpen = { openCodexKey = it },
            )
        }
        ShareButtons(file, buildFile, actions)
    }
}

@Composable
private fun ShareProfileTabs(
    profiles: List<ProfileStatistics>,
    selectedProfileId: String,
    includedProfiles: Set<String>,
    onSelect: (String) -> Unit,
) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        profiles.forEach { profile ->
            FilterChip(
                selected = profile.profileId == selectedProfileId,
                onClick = { onSelect(profile.profileId) },
                label = { Text(profile.name) },
                leadingIcon = if (profile.profileId in includedProfiles) {
                    { Icon(Icons.Default.Check, "Included", Modifier.size(FilterChipDefaults.IconSize)) }
                } else null,
            )
        }
    }
}

@Composable
private fun ShareProfileToggle(profile: ProfileStatistics, included: Boolean, onIncludedChange: (Boolean) -> Unit) {
    val count = profile.codices.count { it.hasShareableActivity }
    SettingsGroup(null) {
        SettingsRow(
            "Include ${profile.name}",
            if (count == 1) "1 Codex with activity" else "$count Codices with activity",
            onClick = { onIncludedChange(!included) },
            trailing = {
                Checkbox(
                    checked = included,
                    onCheckedChange = onIncludedChange,
                    modifier = Modifier.semantics { contentDescription = "Include profile ${profile.name}" },
                )
            },
        )
    }
}

@Composable
private fun ShareButtons(file: StatsShareFile, buildFile: () -> StatsShareFile, actions: StatsActions) {
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val enabled = !busy && (file.codices.orEmpty().isNotEmpty() || file.overall != null || file.recap != null)
    val run = { action: suspend (StatsShareFile) -> Unit ->
        busy = true
        scope.launch { try { action(withContext(Dispatchers.Default) { buildFile() }) } finally { busy = false } }
        Unit
    }
    Button(enabled = enabled, onClick = { run(actions.share) }, modifier = Modifier.fillMaxWidth()) { Text("Share file") }
    OutlinedButton(enabled = enabled, onClick = { run(actions.download) }, modifier = Modifier.fillMaxWidth()) { Text("Download") }
}

@Composable
private fun ShareNameCard(name: String, onNameChange: (String) -> Unit) {
    val textStyle = MaterialTheme.typography.titleLarge
    StatsCard {
        StatsCaption("Name they'll see")
        BasicTextField(
            value = name,
            onValueChange = onNameChange,
            singleLine = true,
            textStyle = textStyle.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Name they'll see" },
            decorationBox = { field ->
                if (name.isEmpty()) Text("Optional", style = textStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                field()
            },
        )
    }
}

@Composable
private fun ShareOverall(overall: StatsShareOverall, included: Boolean, onIncludedChange: (Boolean) -> Unit) {
    if (included) {
        OverallTimeCard("They'll see overall", overall)
        StatTiles("Watched" to overall.postsWatched, "Saved" to overall.postsSaved, "Searches" to overall.searches)
    }
    SettingsGroup(null) {
        SettingsRow(
            "Include overall stats",
            "Time in the app, app opens, posts watched and saved, and searches",
            onClick = { onIncludedChange(!included) },
            trailing = {
                Checkbox(
                    checked = included,
                    onCheckedChange = onIncludedChange,
                    modifier = Modifier.semantics { contentDescription = "Include overall stats" },
                )
            },
        )
    }
}

private fun shareDisclosure(year: Int?, includeRecap: Boolean): String {
    val scope = year?.let { "your $it" } ?: "your overall"
    val recap = if (year != null && includeRecap) ", plus your peak month, top tags, top creator and top built-in source" else ""
    return "The file holds $scope time and counts, Codex names, time, open counts and your top posts$recap. " +
        "Uncheck anything you'd rather keep private."
}

@Composable
private fun ShareRecapToggle(recap: StatsShareRecap?, included: Boolean, onIncludedChange: (Boolean) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val summary = recap?.let { recapSummary(it, locale) }?.takeIf(String::isNotEmpty)
    SettingsGroup(null) {
        SettingsRow(
            "Include recap highlights",
            if (included) summary ?: "Nothing to highlight yet" else null,
            onClick = { onIncludedChange(!included) },
            trailing = {
                Checkbox(
                    checked = included,
                    onCheckedChange = onIncludedChange,
                    modifier = Modifier.semantics { contentDescription = "Include recap highlights" },
                )
            },
        )
    }
}

internal fun recapSummary(recap: StatsShareRecap, locale: Locale): String = listOfNotNull(
    recap.peakMonth?.let { Month.of(it).getDisplayName(TextStyle.FULL, locale) },
    recap.topTags?.joinToString(),
    recap.topCreator,
    recap.topSource?.let(SourceKey::parse)?.displayName(),
).joinToString(" · ")

@Composable
private fun ShareTotalsCard(totals: StatsShareTotals, codexCount: Int, profileCount: Int) {
    val codexText = if (codexCount == 1) "1 Codex" else "$codexCount Codices"
    StatsCard {
        StatsCaption("Codex time they'll see")
        StatsHeadline(formatStatsDuration(totals.browsingMs + totals.watchingMs))
        StatsCaption(if (profileCount > 1) "across $codexText from $profileCount profiles" else "across $codexText")
        TimeSplit(
            listOf(
                TimeSegment("Browsing", totals.browsingMs, StatsPalette.Browsing),
                TimeSegment("Watching", totals.watchingMs, StatsPalette.Watching),
            ),
        )
    }
}

@Composable
private fun ShareCodices(
    profile: ProfileStatistics,
    available: Boolean,
    excludedCodices: Set<String>,
    excludedPosts: Set<String>,
    builtInPostsOnly: Boolean,
    recapInputs: StatsShareRecapInputs?,
    onIncludedChange: (String, Boolean) -> Unit,
    onOpen: (String) -> Unit,
) {
    val allRecapSaves = remember(recapInputs) { recapSaveCounts(recapInputs, emptySet()) }
    val recapSaves = remember(recapInputs, excludedPosts) { recapSaveCounts(recapInputs, excludedPosts) }
    val shareable = remember(profile, allRecapSaves) { profile.codices.filter { it.hasShareableActivity || it.codexId in allRecapSaves } }
    StatsSectionTitle("Codices")
    if (shareable.isEmpty()) {
        StatsCaption("No Codex activity to share yet.")
        return
    }
    SettingsGroup(null) {
        shareable.forEachIndexed { index, codex ->
            if (index > 0) SettingsRowDivider()
            val key = profileCodexShareKey(profile.profileId, codex.codexId)
            val included = available && key !in excludedCodices
            val shared = remember(codex, excludedPosts, builtInPostsOnly) { shareCodex(codex, excludedPosts, builtInPostsOnly) }
            val activity = if (codex.hasShareableActivity) {
                "${shared.entries} opens · ${formatStatsDuration(shared.watchingMs)} watched"
            } else {
                "${recapSaves[codex.codexId] ?: 0} saved"
            }
            SettingsRow(
                codex.name,
                if (included) activity else "Left out",
                enabled = included,
                onClick = { onOpen(key) },
                trailing = {
                    Checkbox(
                        checked = included,
                        enabled = available,
                        onCheckedChange = { onIncludedChange(key, it) },
                        modifier = Modifier.semantics { contentDescription = "Include ${codex.name}" },
                    )
                },
            )
        }
    }
}

@Composable
private fun ShareCodexPosts(
    codex: CodexStatisticsSummary,
    excludedPosts: Set<String>,
    builtInPostsOnly: Boolean,
    recapInputs: StatsShareRecapInputs?,
    previewPost: suspend (PostId) -> Post?,
    onOpenPost: (PostId) -> Unit,
    onIncludedChange: (String, Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val initialRanked = remember(codex, builtInPostsOnly) {
        shareCodex(codex, emptySet(), builtInPostsOnly).posts.orEmpty().filterNotNull().mapNotNull { it.key }
    }
    val shared = remember(codex, excludedPosts, builtInPostsOnly) { shareCodex(codex, excludedPosts, builtInPostsOnly) }
    val savedLabels = remember(codex, recapInputs) { recapSavedPostLabels(codex.codexId, recapInputs) }
    val sharedStats = remember(codex, builtInPostsOnly) { codex.posts.filterKeys { !builtInPostsOnly || isBuiltInSourcePostKey(it) } }
    val rows = remember(initialRanked, shared, sharedStats, excludedPosts, savedLabels) {
        (initialRanked + shared.posts.orEmpty().filterNotNull().mapNotNull { it.key } + sharedStats.keys.filter(excludedPosts::contains) + savedLabels.keys)
            .distinct()
    }
    val totalOpens = remember(codex) { codex.posts.values.sumOf { it.opens }.coerceAtLeast(1L) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 800.dp).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        ) {
            item(key = "header") {
                Box(Modifier.padding(bottom = 8.dp)) {
                    SettingsHeader(codex.name, onBack, SETTINGS_PATH + SettingDestinations.ShareStats.title)
                }
            }
            item(key = "caption") {
                Box(Modifier.padding(bottom = 8.dp)) { StatsCaption("Tap a post to look at it. Uncheck it to leave it out.") }
            }
            if (rows.isEmpty()) {
                item(key = "empty") { StatsCard { StatsCaption("No posts recorded here.") } }
            } else {
                itemsIndexed(rows, key = { _, key -> key }) { index, key ->
                    ShareCodexPostItem(
                        key = key,
                        first = index == 0,
                        last = index == rows.lastIndex,
                        codex = codex,
                        post = sharedStats[key],
                        savedLabel = savedLabels[key],
                        totalOpens = totalOpens,
                        excluded = key in excludedPosts,
                        previewPost = previewPost,
                        onOpenPost = onOpenPost,
                        onIncludedChange = { onIncludedChange(key, it) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ShareCodexPostItem(
    key: String,
    first: Boolean,
    last: Boolean,
    codex: CodexStatisticsSummary,
    post: CodexPostStatistics?,
    savedLabel: String?,
    totalOpens: Long,
    excluded: Boolean,
    previewPost: suspend (PostId) -> Post?,
    onOpenPost: (PostId) -> Unit,
    onIncludedChange: (Boolean) -> Unit,
) {
    val label = post?.label?.takeIf(String::isNotBlank) ?: savedLabel ?: key
    val percentage = post?.let { (it.opens * 100 / totalOpens).toInt() } ?: 0
    val topPadding = if (first) 12.dp else 4.dp
    val bottomPadding = if (last) 12.dp else 4.dp
    Surface(Modifier.fillMaxWidth(), shape = cardRowShape(first, last), color = CardDefaults.cardColors().containerColor) {
        Box(Modifier.padding(start = 12.dp, end = 12.dp, top = topPadding, bottom = bottomPadding)) {
            StatsPostRow(
                postKey = key,
                label = label,
                value = sharePostValue(post, percentage),
                percentage = percentage,
                thumbnail = rememberStatsPostThumbnail(key, codex.thumbnails[key], previewPost),
                reserveThumbnail = true,
                onOpen = onOpenPost,
            ) {
                Checkbox(
                    checked = !excluded,
                    onCheckedChange = onIncludedChange,
                    modifier = Modifier.padding(start = 2.dp).semantics { contentDescription = "Include $label" },
                )
            }
        }
    }
}

private fun cardRowShape(first: Boolean, last: Boolean): RoundedCornerShape {
    val top = if (first) 16.dp else 0.dp
    val bottom = if (last) 16.dp else 0.dp
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

private fun sharePostValue(post: CodexPostStatistics?, percentage: Int): String = when {
    post == null -> "Saved"
    post.opens > 0L -> "$percentage% · ${post.opens}"
    else -> formatStatsDuration(post.videoMs + post.imageMs)
}
