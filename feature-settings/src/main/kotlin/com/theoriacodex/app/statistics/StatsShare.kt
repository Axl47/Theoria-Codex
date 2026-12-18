package com.theoriacodex.app.statistics

import com.theoriacodex.app.viewer.decodeViewerPostId
import com.theoriacodex.data.repository.CodexPostStatistics
import com.theoriacodex.data.repository.checkDocumentDepth
import com.theoriacodex.data.repository.rankedStatisticsPosts
import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.domain.model.SourceKey
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer

private const val STATS_SHARE_FORMAT = "theoria-codex-stats"
private const val STATS_SHARE_VERSION = 1
const val STATS_SHARE_MAX_BYTES = 4 * 1024 * 1024
private const val MAX_CODICES = 500
private const val MAX_POSTS_PER_CODEX = 64
private const val MAX_NAME_CHARS = 120
private const val MAX_LABEL_CHARS = 300
private const val MAX_POST_KEY_CHARS = 256
private const val MAX_STAT_VALUE = 1_000_000_000_000_000L
private const val MAX_COMPARED_POSTS = 20
private val STATS_SHARE_YEARS = 2020..2100

@Serializable
data class StatsShareFile(
    @SerialName("format") val format: String? = null,
    @SerialName("version") val version: Int? = null,
    @SerialName("name") val name: String? = null,
    @SerialName("codices") val codices: List<StatsShareCodex?>? = null,
    @SerialName("overall") val overall: StatsShareOverall? = null,
    @SerialName("year") val year: Int? = null,
    @SerialName("recap") val recap: StatsShareRecap? = null,
)

@Serializable
data class StatsShareOverall(
    @SerialName("timeInAppMs") val timeInAppMs: Long = 0L,
    @SerialName("browsingMs") val browsingMs: Long = 0L,
    @SerialName("watchingMs") val watchingMs: Long = 0L,
    @SerialName("codexMs") val codexMs: Long = 0L,
    @SerialName("readingMs") val readingMs: Long = 0L,
    @SerialName("animeMs") val animeMs: Long = 0L,
    @SerialName("appOpens") val appOpens: Long = 0L,
    @SerialName("postsWatched") val postsWatched: Long = 0L,
    @SerialName("postsSaved") val postsSaved: Long = 0L,
    @SerialName("searches") val searches: Long = 0L,
)

@Serializable
data class StatsShareCodex(
    @SerialName("name") val name: String? = null,
    @SerialName("entries") val entries: Long = 0L,
    @SerialName("browsingMs") val browsingMs: Long = 0L,
    @SerialName("watchingMs") val watchingMs: Long = 0L,
    @SerialName("postOpens") val postOpens: Long = 0L,
    @SerialName("posts") val posts: List<StatsSharePost?>? = null,
)

@Serializable
data class StatsSharePost(
    @SerialName("key") val key: String? = null,
    @SerialName("label") val label: String? = null,
    @SerialName("opens") val opens: Long = 0L,
    @SerialName("videoMs") val videoMs: Long = 0L,
    @SerialName("imageMs") val imageMs: Long = 0L,
)

internal data class StatsShareSelection(
    val excludedCodexIds: Set<String> = emptySet(),
    val excludedPostKeys: Set<String> = emptySet(),
)

fun StatisticsSummary.shareOverall() = StatsShareOverall(
    timeInAppMs = totalForegroundMs,
    browsingMs = browsingMs,
    watchingMs = watchingMs,
    codexMs = codexMs,
    readingMs = readingMs,
    animeMs = animeMs,
    appOpens = appOpenCount,
    postsWatched = watchedPostCount,
    postsSaved = savedPostCount,
    searches = searchCount,
)

fun profileCodexShareKey(profileId: String, codexId: String): String = "$profileId\u0000$codexId"

internal fun Long.saturatingPlus(delta: Long): Long =
    if (delta > 0L && this > Long.MAX_VALUE - delta) Long.MAX_VALUE else this + delta

fun shareOverallForProfiles(profiles: List<ProfileStatistics>, includedProfileIds: Set<String>): StatsShareOverall? {
    val selected = profiles.filter { it.profileId in includedProfileIds }
    if (selected.isEmpty()) return null
    fun sum(value: (ProfileOverallStatistics) -> Long) = selected.fold(0L) { total, profile -> total.saturatingPlus(value(profile.overall)) }
    return StatsShareOverall(
        timeInAppMs = sum { it.totalForegroundMs },
        browsingMs = sum { it.browsingMs },
        watchingMs = sum { it.watchingMs },
        codexMs = sum { it.codexMs },
        readingMs = sum { it.readingMs },
        animeMs = sum { it.animeMs },
        appOpens = sum { it.appOpenCount },
        postsWatched = sum { it.watchedPostCount },
        postsSaved = selected.flatMapTo(HashSet()) { it.overall.savedPostIds }.size.toLong(),
        searches = sum { it.searchCount },
    )
}

internal val CodexStatisticsSummary.hasShareableActivity: Boolean
    get() = entries > 0L || browsingMs > 0L || watchingMs > 0L || posts.isNotEmpty()

internal fun isBuiltInSourcePostKey(key: String): Boolean = decodeViewerPostId(key)?.source in SourceKey.builtIns

internal fun shareCodex(codex: CodexStatisticsSummary, excludedPostKeys: Set<String>, builtInPostsOnly: Boolean = false): StatsShareCodex {
    val (removed, kept) = codex.posts.entries.partition { (key, _) ->
        key in excludedPostKeys || (builtInPostsOnly && !isBuiltInSourcePostKey(key))
    }
    val keptPosts = kept.associate { it.toPair() }
    val top = listOf<(CodexPostStatistics) -> Long>({ it.opens }, { it.videoMs }, { it.imageMs })
        .flatMap { value -> rankedStatisticsPosts(keptPosts, value) }
        .distinctBy { it.key }
    return StatsShareCodex(
        name = codex.name,
        entries = codex.entries,
        browsingMs = codex.browsingMs,
        watchingMs = (codex.watchingMs - removed.sumOf { it.value.videoMs + it.value.imageMs }).coerceAtLeast(0L),
        postOpens = keptPosts.values.sumOf { it.opens },
        posts = top.map { (key, post) -> StatsSharePost(key, post.label.ifBlank { key }, post.opens, post.videoMs, post.imageMs) },
    )
}

internal fun buildStatsShare(
    codices: List<CodexStatisticsSummary>,
    selection: StatsShareSelection = StatsShareSelection(),
    name: String? = null,
    overall: StatsShareOverall? = null,
): StatsShareFile = StatsShareFile(
    format = STATS_SHARE_FORMAT,
    version = STATS_SHARE_VERSION,
    name = name?.trim()?.takeIf(String::isNotEmpty),
    codices = codices.filter { it.hasShareableActivity && it.codexId !in selection.excludedCodexIds }
        .map { shareCodex(it, selection.excludedPostKeys) },
    overall = overall,
)

internal fun buildStatsShareForProfiles(
    profiles: List<ProfileStatistics>,
    includedProfileIds: Set<String>,
    excludedCodexKeys: Set<String> = emptySet(),
    excludedPostKeys: Set<String> = emptySet(),
    name: String? = null,
    includeOverall: Boolean = true,
    year: Int? = null,
    recap: StatsShareRecap? = null,
): StatsShareFile = StatsShareFile(
    format = STATS_SHARE_FORMAT,
    version = STATS_SHARE_VERSION,
    name = name?.trim()?.takeIf(String::isNotEmpty),
    codices = profiles.filter { it.profileId in includedProfileIds }.flatMap { profile ->
        profile.codices.filter { codex ->
            codex.hasShareableActivity && profileCodexShareKey(profile.profileId, codex.codexId) !in excludedCodexKeys
        }.map { shareCodex(it, excludedPostKeys, builtInPostsOnly = year != null) }
    },
    overall = if (includeOverall) shareOverallForProfiles(profiles, includedProfileIds) else null,
    year = year,
    recap = recap,
)

fun encodeStatsShare(file: StatsShareFile): String = DurableJson.encodeToString(serializer<StatsShareFile>(), file)

@Suppress("ImplicitDefaultLocale")
fun parseStatsShare(raw: String): StatsShareFile? {
    val file = runCatching {
        require(raw.toByteArray(Charsets.UTF_8).size <= STATS_SHARE_MAX_BYTES)
        checkDocumentDepth(raw)
        DurableJson.decodeFromString(serializer<StatsShareFile>(), raw)
    }.getOrNull() ?: return null
    if (file.format != STATS_SHARE_FORMAT || file.version != STATS_SHARE_VERSION) return null
    return file.copy(
        name = file.name?.cleanText(MAX_NAME_CHARS)?.takeIf(String::isNotEmpty),
        codices = file.codices.orEmpty().take(MAX_CODICES).mapNotNull(::sanitizedCodex),
        overall = file.overall?.let(::sanitizedOverall),
        year = file.year?.takeIf { it in STATS_SHARE_YEARS },
        recap = file.recap?.let(::sanitizedRecap),
    )
}

private fun sanitizedOverall(overall: StatsShareOverall) = StatsShareOverall(
    timeInAppMs = overall.timeInAppMs.boundedStat(),
    browsingMs = overall.browsingMs.boundedStat(),
    watchingMs = overall.watchingMs.boundedStat(),
    codexMs = overall.codexMs.boundedStat(),
    readingMs = overall.readingMs.boundedStat(),
    animeMs = overall.animeMs.boundedStat(),
    appOpens = overall.appOpens.boundedStat(),
    postsWatched = overall.postsWatched.boundedStat(),
    postsSaved = overall.postsSaved.boundedStat(),
    searches = overall.searches.boundedStat(),
)

private fun sanitizedCodex(codex: StatsShareCodex?): StatsShareCodex? {
    val name = codex?.name?.cleanText(MAX_NAME_CHARS)?.takeIf(String::isNotEmpty) ?: return null
    return StatsShareCodex(
        name = name,
        entries = codex.entries.boundedStat(),
        browsingMs = codex.browsingMs.boundedStat(),
        watchingMs = codex.watchingMs.boundedStat(),
        postOpens = codex.postOpens.boundedStat(),
        posts = codex.posts.orEmpty().take(MAX_POSTS_PER_CODEX).mapNotNull(::sanitizedPost),
    )
}

private fun sanitizedPost(post: StatsSharePost?): StatsSharePost? {
    val key = post?.key?.takeIf { it.length <= MAX_POST_KEY_CHARS && decodeViewerPostId(it) != null } ?: return null
    return StatsSharePost(
        key = key,
        label = post.label?.cleanText(MAX_LABEL_CHARS)?.takeIf(String::isNotEmpty) ?: key,
        opens = post.opens.boundedStat(),
        videoMs = post.videoMs.boundedStat(),
        imageMs = post.imageMs.boundedStat(),
    )
}

internal fun String.cleanText(maxChars: Int): String = filterNot(Char::isISOControl).trim().take(maxChars)

private fun Long.boundedStat(): Long = coerceIn(0L, MAX_STAT_VALUE)

internal data class StatsShareTotals(val watchingMs: Long, val browsingMs: Long, val entries: Long, val postOpens: Long)

internal data class ComparedCodex(val name: String, val yourWatchingMs: Long, val theirWatchingMs: Long)

internal data class ComparedPost(
    val key: String,
    val label: String,
    val yourOpens: Long,
    val theirOpens: Long,
    val yourViewingMs: Long,
    val theirViewingMs: Long,
)

internal data class StatsComparison(
    val yours: StatsShareTotals,
    val theirs: StatsShareTotals,
    val codices: List<ComparedCodex>,
    val postsInCommon: List<ComparedPost>,
    val yourTopPosts: List<ComparedPost>,
    val theirTopPosts: List<ComparedPost>,
    val recap: ComparedRecap? = null,
)

internal fun compareStats(yours: StatsShareFile, theirs: StatsShareFile): StatsComparison {
    val yourCodices = yours.codices.orEmpty().filterNotNull()
    val theirCodices = theirs.codices.orEmpty().filterNotNull()
    val yourPosts = mergedPosts(yourCodices)
    val theirPosts = mergedPosts(theirCodices)
    val compared = (yourPosts.keys + theirPosts.keys).associateWith { key ->
        val mine = yourPosts[key]
        val other = theirPosts[key]
        ComparedPost(
            key = key,
            label = (mine ?: other)?.label ?: key,
            yourOpens = mine?.opens ?: 0L,
            theirOpens = other?.opens ?: 0L,
            yourViewingMs = mine?.viewingMs ?: 0L,
            theirViewingMs = other?.viewingMs ?: 0L,
        )
    }
    fun ranked(keys: Set<String>, score: (ComparedPost) -> Long) = keys.mapNotNull(compared::get)
        .sortedWith(compareByDescending(score).thenBy(ComparedPost::key)).take(MAX_COMPARED_POSTS)
    return StatsComparison(
        yours = totals(yourCodices),
        theirs = totals(theirCodices),
        codices = comparedCodices(yourCodices, theirCodices),
        postsInCommon = ranked(yourPosts.keys intersect theirPosts.keys) { minOf(it.yourOpens, it.theirOpens) },
        yourTopPosts = ranked(yourPosts.keys) { it.yourOpens },
        theirTopPosts = ranked(theirPosts.keys) { it.theirOpens },
        recap = compareRecaps(yours.recap, theirs.recap),
    )
}

private data class MergedPost(val label: String, val opens: Long, val viewingMs: Long)

private fun mergedPosts(codices: List<StatsShareCodex>): Map<String, MergedPost> {
    val merged = linkedMapOf<String, MergedPost>()
    codices.flatMap { it.posts.orEmpty().filterNotNull() }.forEach { post ->
        val key = post.key ?: return@forEach
        val previous = merged[key]
        merged[key] = MergedPost(
            label = previous?.label ?: post.label ?: key,
            opens = ((previous?.opens ?: 0L) + post.opens).boundedStat(),
            viewingMs = ((previous?.viewingMs ?: 0L) + post.videoMs + post.imageMs).boundedStat(),
        )
    }
    return merged
}

private fun totals(codices: List<StatsShareCodex>) = StatsShareTotals(
    watchingMs = codices.sumOf { it.watchingMs },
    browsingMs = codices.sumOf { it.browsingMs },
    entries = codices.sumOf { it.entries },
    postOpens = codices.sumOf { it.postOpens },
)

private fun comparedCodices(yours: List<StatsShareCodex>, theirs: List<StatsShareCodex>): List<ComparedCodex> {
    fun byName(codices: List<StatsShareCodex>) = codices.groupBy { it.name.orEmpty().trim().lowercase() }
    val yourNames = byName(yours)
    val theirNames = byName(theirs)
    return (yourNames.keys + theirNames.keys).map { key ->
        ComparedCodex(
            name = (yourNames[key] ?: theirNames[key]).orEmpty().first().name.orEmpty(),
            yourWatchingMs = yourNames[key].orEmpty().sumOf { it.watchingMs },
            theirWatchingMs = theirNames[key].orEmpty().sumOf { it.watchingMs },
        )
    }.sortedWith(compareByDescending<ComparedCodex> { maxOf(it.yourWatchingMs, it.theirWatchingMs) }.thenBy { it.name })
}
