package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.UnsupportedStoreSchemaException
import com.theoriacodex.data.storage.AsynchronousStore
import com.theoriacodex.data.storage.FileStoreRecoveryRegistry
import com.theoriacodex.data.storage.JsonDataStore
import com.theoriacodex.data.storage.StateCell
import com.theoriacodex.data.storage.WriteBehind
import com.theoriacodex.data.storage.openDecodedJsonDataStore
import com.theoriacodex.data.storage.update
import com.theoriacodex.data.storage.writeBehind
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val DATASTORE_STATISTICS_FILE_NAME = "statistics_store_v1.json"
private const val MAX_CODEX_NAME_LENGTH = 160
internal const val STATISTICS_DATASTORE_SCHEMA_VERSION = 4
internal const val OLDEST_STATISTICS_DATASTORE_SCHEMA_VERSION = 2

@Serializable
internal data class StatisticsTagCountRecord(
    @SerialName("source") val source: String = "",
    @SerialName("tag") val tag: String = "",
    @SerialName("count") val count: Long = 0L,
)

@Serializable
internal data class StatisticsTypedTagCountRecord(
    @SerialName("source") val source: String = "",
    @SerialName("tag") val tag: String = "",
    @SerialName("facet") val facet: String = "",
    @SerialName("sourceNamespace") val sourceNamespace: String? = null,
    @SerialName("count") val count: Long = 0L,
)

@Serializable
internal data class StatisticsTagDateRecord(
    @SerialName("source") val source: String = "",
    @SerialName("tag") val tag: String = "",
    @SerialName("date") val date: String = "",
)

@Serializable
internal data class StatisticsTypedTagDateRecord(
    @SerialName("source") val source: String = "",
    @SerialName("tag") val tag: String = "",
    @SerialName("facet") val facet: String = "",
    @SerialName("sourceNamespace") val sourceNamespace: String? = null,
    @SerialName("date") val date: String = "",
)

@Serializable
internal data class StatisticsStoreRecord(
    @SerialName("history") val history: Map<String, DailyActivity> = emptyMap(),
    @SerialName("codexStatistics") val codexStatistics: Map<String, CodexStatistics> = emptyMap(),
    @SerialName("appOpenCount") val appOpenCount: Long = 0L,
    @SerialName("totalForegroundMs") val totalForegroundMs: Long = 0L,
    @SerialName("browsingMs") val browsingMs: Long = 0L,
    @SerialName("watchingMs") val watchingMs: Long = 0L,
    @SerialName("codexMs") val codexMs: Long = 0L,
    @SerialName("readingMs") val readingMs: Long = 0L,
    @SerialName("animeMs") val animeMs: Long = 0L,
    @SerialName("watchedPostCount") val watchedPostCount: Long = 0L,
    @SerialName("watchedBySource") val watchedBySource: Map<String, Long> = emptyMap(),
    @SerialName("watchedByTag") val watchedByTag: List<StatisticsTagCountRecord> = emptyList(),
    @SerialName("watchedTagFloors") val watchedTagFloors: Map<String, Long>? = null,
    @SerialName("searchCount") val searchCount: Long = 0L,
    @SerialName("searchesBySource") val searchesBySource: Map<String, Long> = emptyMap(),
    @SerialName("searchesByTag") val searchesByTag: List<StatisticsTagCountRecord> = emptyList(),
    @SerialName("searchesByTagSeeded") val searchesByTagSeeded: Boolean = false,
    @SerialName("searchesByTypedTag") val searchesByTypedTag: List<StatisticsTypedTagCountRecord> = emptyList(),
    @SerialName("searchesByTypedTagSeeded") val searchesByTypedTagSeeded: Boolean = false,
    @SerialName("searchedOn") val searchedOn: List<StatisticsTagDateRecord>? = null,
    @SerialName("typedSearchedOn") val typedSearchedOn: List<StatisticsTypedTagDateRecord>? = null,
    @SerialName("forYouSearchCount") val forYouSearchCount: Long = 0L,
    @SerialName("forYouSaveCount") val forYouSaveCount: Long = 0L,
    @SerialName("postUrlCopyCount") val postUrlCopyCount: Long = 0L,
    @SerialName("codexEntryCounts") val codexEntryCounts: Map<String, Long> = emptyMap(),
) {
    fun toDomain(): LifetimeStatistics {
        return StatisticsPolicies.normalize(
            LifetimeStatistics(
                history = history.mapKeys { (day, _) -> parseHistoryDay(day) },
                codexStatistics = codexStatistics,
                appOpenCount = appOpenCount,
                totalForegroundMs = totalForegroundMs,
                browsingMs = browsingMs,
                watchingMs = watchingMs,
                codexMs = codexMs,
                readingMs = readingMs,
                animeMs = animeMs,
                watchedPostCount = watchedPostCount,
                watchedBySource = watchedBySource.decodeSourceCounts(),
                watchedByTag = watchedByTag.decodeTagCounts(),
                watchedTagFloors = watchedTagFloors.orEmpty().decodeSourceCounts(),
                searchCount = searchCount,
                searchesBySource = searchesBySource.decodeSourceCounts(),
                searchesByTag = decodeSearchedTagCounts(searchesByTag, searchesByTypedTag),
                searchesByTagSeeded = searchesByTagSeeded,
                searchesByTypedTagSeeded = searchesByTypedTagSeeded,
                forYouSearchCount = forYouSearchCount,
                forYouSaveCount = forYouSaveCount,
                postUrlCopyCount = postUrlCopyCount,
                codexEntryCounts = codexEntryCounts,
            ).copy(searchedOn = decodeSearchedOn(searchedOn.orEmpty(), typedSearchedOn.orEmpty()))
        )
    }

    fun validate() {
        require(
            listOf(
                appOpenCount,
                totalForegroundMs,
                browsingMs,
                watchingMs,
                codexMs,
                readingMs,
                animeMs,
                watchedPostCount,
                searchCount,
                forYouSearchCount,
                forYouSaveCount,
                postUrlCopyCount,
            ).all { value -> value >= 0L }
        ) { "Statistics totals must be non-negative" }
        require(watchedBySource.values.all { value -> value >= 0L } && watchedTagFloors.orEmpty().values.all { value -> value >= 0L }) {
            "Watched source counts must be non-negative"
        }
        require(searchesBySource.values.all { value -> value >= 0L }) {
            "Search source counts must be non-negative"
        }
        require(watchedByTag.all { record -> record.count >= 0L }) {
            "Watched tag counts must be non-negative"
        }
        require(searchesByTag.all { record -> record.count >= 0L } && searchesByTypedTag.all { record -> record.count >= 0L }) {
            "Search tag counts must be non-negative"
        }
        require(codexEntryCounts.values.all { value -> value >= 0L }) {
            "Codex entry counts must be non-negative"
        }
        toDomain()
    }

    fun validateStrict() {
        validate()
        require(history.values.all { it.isNonNegative() }) { "Statistics history must be non-negative" }
        require(codexStatistics.values.all { codex ->
            codex.browsingMs >= 0L && codex.watchingMs >= 0L &&
                codex.posts.values.all { it.opens >= 0L && it.videoMs >= 0L && it.imageMs >= 0L }
        }) { "Codex statistics must be non-negative" }
    }

    companion object {
        fun fromDomain(statistics: LifetimeStatistics): StatisticsStoreRecord {
            val normalized = StatisticsPolicies.normalize(statistics)
            return StatisticsStoreRecord(
                history = normalized.history.toSortedMap().entries.associate { it.key.toString() to it.value },
                codexStatistics = normalized.codexStatistics.toSortedMap()
                    .mapValues { (_, codex) -> codex.copy(posts = codex.posts.toSortedMap()) },
                appOpenCount = normalized.appOpenCount,
                totalForegroundMs = normalized.totalForegroundMs,
                browsingMs = normalized.browsingMs,
                watchingMs = normalized.watchingMs,
                codexMs = normalized.codexMs,
                readingMs = normalized.readingMs,
                animeMs = normalized.animeMs,
                watchedPostCount = normalized.watchedPostCount,
                watchedBySource = normalized.watchedBySource.encodeSourceCounts(),
                watchedByTag = normalized.watchedByTag.encodeTagCounts(),
                watchedTagFloors = normalized.watchedTagFloors.encodeSourceCounts().takeIf(Map<String, Long>::isNotEmpty),
                searchCount = normalized.searchCount,
                searchesBySource = normalized.searchesBySource.encodeSourceCounts(),
                searchesByTag = normalized.searchesByTag.filterKeys { it.term.isPortableGeneralTag }
                    .mapKeys { (key, _) -> StatisticsTagKey(key.source, key.term.value) }.encodeTagCounts(),
                searchesByTagSeeded = normalized.searchesByTagSeeded,
                searchesByTypedTag = normalized.searchesByTag.filterKeys { !it.term.isPortableGeneralTag }.encodeTypedTagCounts(),
                searchesByTypedTagSeeded = normalized.searchesByTypedTagSeeded,
                searchedOn = normalized.searchedOn.filterKeys { it.term.isPortableGeneralTag }.encodeSearchedOn()
                    .takeIf(List<StatisticsTagDateRecord>::isNotEmpty),
                typedSearchedOn = normalized.searchedOn.filterKeys { !it.term.isPortableGeneralTag }.encodeTypedSearchedOn()
                    .takeIf(List<StatisticsTypedTagDateRecord>::isNotEmpty),
                forYouSearchCount = normalized.forYouSearchCount,
                forYouSaveCount = normalized.forYouSaveCount,
                postUrlCopyCount = normalized.postUrlCopyCount,
                codexEntryCounts = normalized.codexEntryCounts.toSortedMap(),
            )
        }
    }
}

internal object StatisticsPolicies {
    fun mergeRestored(current: LifetimeStatistics, imported: LifetimeStatistics) = combine(current, imported, ::maxOf)

    fun sum(current: LifetimeStatistics, other: LifetimeStatistics) = combine(current, other, Long::saturatingAdd)

    private fun combine(current: LifetimeStatistics, other: LifetimeStatistics, op: (Long, Long) -> Long) = current.copy(
        history = current.history.mergeWith(other.history) { a, b ->
            DailyActivity(
                appOpenCount = op(a.appOpenCount, b.appOpenCount),
                totalForegroundMs = op(a.totalForegroundMs, b.totalForegroundMs),
                browsingMs = op(a.browsingMs, b.browsingMs),
                watchingMs = op(a.watchingMs, b.watchingMs),
                codexMs = op(a.codexMs, b.codexMs),
                readingMs = op(a.readingMs, b.readingMs),
                animeMs = op(a.animeMs, b.animeMs),
                watchedPostCount = op(a.watchedPostCount, b.watchedPostCount),
                searchCount = op(a.searchCount, b.searchCount),
            )
        },
        codexStatistics = current.codexStatistics.mergeWith(other.codexStatistics) { a, b ->
            CodexStatistics(
                browsingMs = op(a.browsingMs, b.browsingMs),
                watchingMs = op(a.watchingMs, b.watchingMs),
                posts = a.posts.mergeWith(b.posts) { first, second ->
                    CodexPostStatistics(
                        label = first.label.ifBlank { second.label },
                        opens = op(first.opens, second.opens),
                        videoMs = op(first.videoMs, second.videoMs),
                        imageMs = op(first.imageMs, second.imageMs),
                    )
                },
                name = a.name ?: b.name,
            )
        },
        appOpenCount = op(current.appOpenCount, other.appOpenCount),
        totalForegroundMs = op(current.totalForegroundMs, other.totalForegroundMs),
        browsingMs = op(current.browsingMs, other.browsingMs),
        watchingMs = op(current.watchingMs, other.watchingMs),
        codexMs = op(current.codexMs, other.codexMs),
        readingMs = op(current.readingMs, other.readingMs),
        animeMs = op(current.animeMs, other.animeMs),
        watchedPostCount = op(current.watchedPostCount, other.watchedPostCount),
        watchedBySource = current.watchedBySource.mergeWith(other.watchedBySource, op),
        watchedByTag = current.watchedByTag.mergeWatchedTags(other.watchedByTag, op),
        watchedTagFloors = current.watchedTagFloors.mergeWith(other.watchedTagFloors, ::maxOf),
        searchCount = op(current.searchCount, other.searchCount),
        searchesBySource = current.searchesBySource.mergeWith(other.searchesBySource, op),
        searchesByTag = current.searchesByTag.mergeWith(other.searchesByTag, op),
        searchedOn = current.searchedOn.mergeWith(other.searchedOn, ::maxOf),
        searchesByTagSeeded = current.searchesByTagSeeded || other.searchesByTagSeeded,
        searchesByTypedTagSeeded = current.searchesByTypedTagSeeded || other.searchesByTypedTagSeeded,
        forYouSearchCount = op(current.forYouSearchCount, other.forYouSearchCount),
        forYouSaveCount = op(current.forYouSaveCount, other.forYouSaveCount),
        postUrlCopyCount = op(current.postUrlCopyCount, other.postUrlCopyCount),
        codexEntryCounts = current.codexEntryCounts.mergeWith(other.codexEntryCounts, op),
        hasUndatedLegacyActivity = current.hasUndatedLegacyActivity || other.hasUndatedLegacyActivity,
    )

    private fun <K, V> Map<K, V>.mergeWith(other: Map<K, V>, combine: (V, V) -> V): Map<K, V> =
        (keys + other.keys).associateWith { key ->
            val mine = this[key]
            val theirs = other[key]
            if (mine != null && theirs != null) combine(mine, theirs) else mine ?: requireNotNull(theirs)
        }

    fun normalize(statistics: LifetimeStatistics, tagLimit: Int = WATCHED_TAGS_PER_SOURCE): LifetimeStatistics {
        val searches = statistics.searchesByTag.normalizeSearchedTagCounts()
        return statistics.copy(
            history = statistics.history.mapValues { (_, day) -> day.normalizeNonNegative() },
            codexStatistics = statistics.codexStatistics.entries.mapNotNull { (codexId, codex) ->
                val normalizedId = codexId.trim().takeIf(String::isNotBlank) ?: return@mapNotNull null
                normalizedId to codex.normalizeNonNegative()
            }.toMap(),
            appOpenCount = statistics.appOpenCount.coerceAtLeast(0L),
            totalForegroundMs = statistics.totalForegroundMs.coerceAtLeast(0L),
            browsingMs = statistics.browsingMs.coerceAtLeast(0L),
            watchingMs = statistics.watchingMs.coerceAtLeast(0L),
            codexMs = statistics.codexMs.coerceAtLeast(0L),
            readingMs = statistics.readingMs.coerceAtLeast(0L),
            animeMs = statistics.animeMs.coerceAtLeast(0L),
            watchedPostCount = statistics.watchedPostCount.coerceAtLeast(0L),
            watchedBySource = statistics.watchedBySource.normalizeCounts(),
            watchedByTag = statistics.watchedByTag.normalizeTagCounts(),
            searchCount = statistics.searchCount.coerceAtLeast(0L),
            searchesBySource = statistics.searchesBySource.normalizeCounts(),
            searchesByTag = searches,
            searchedOn = statistics.searchedOn.normalizeSearchedOn(searches.keys),
            forYouSearchCount = statistics.forYouSearchCount.coerceAtLeast(0L),
            forYouSaveCount = statistics.forYouSaveCount.coerceAtLeast(0L),
            postUrlCopyCount = statistics.postUrlCopyCount.coerceAtLeast(0L),
            codexEntryCounts = statistics.codexEntryCounts.entries.mapNotNull { (codexId, count) ->
                val normalizedId = codexId.trim().takeIf(String::isNotBlank) ?: return@mapNotNull null
                val normalizedCount = count.coerceAtLeast(0L).takeIf { it > 0L } ?: return@mapNotNull null
                normalizedId to normalizedCount
            }.toMap(),
        ).capWatchedTags(tagLimit)
    }

    fun addCodexUsage(current: LifetimeStatistics, target: CodexUsageTarget, durationMs: Long): LifetimeStatistics {
        if (target.codexId.isBlank() || durationMs <= 0L) return current
        val previous = (current.codexStatistics[target.codexId] ?: CodexStatistics()).named(target.codexName)
        val next = if (target.postKey == null) previous.copy(browsingMs = previous.browsingMs.saturatingAdd(durationMs))
        else {
            val post = previous.posts[target.postKey] ?: CodexPostStatistics(label = target.postKey)
            previous.copy(
                watchingMs = previous.watchingMs.saturatingAdd(durationMs),
                posts = previous.posts + (target.postKey to post.copy(
                    videoMs = post.videoMs.saturatingAdd(if (target.video) durationMs else 0L),
                    imageMs = post.imageMs.saturatingAdd(if (target.video) 0L else durationMs),
                )),
            )
        }
        return current.copy(codexStatistics = current.codexStatistics + (target.codexId to next))
    }

    fun recordCodexPostOpen(
        current: LifetimeStatistics,
        codexId: String,
        postKey: String,
        label: String,
        codexName: String? = null,
    ): LifetimeStatistics {
        if (codexId.isBlank() || postKey.isBlank()) return current
        val previous = (current.codexStatistics[codexId] ?: CodexStatistics()).named(codexName)
        val post = previous.posts[postKey] ?: CodexPostStatistics()
        return current.copy(codexStatistics = current.codexStatistics + (codexId to previous.copy(
            posts = previous.posts + (postKey to post.copy(label = label.take(160), opens = post.opens.saturatingAdd(1L))),
        )))
    }

    fun recordAppOpen(current: LifetimeStatistics, date: LocalDate): LifetimeStatistics {
        return current.copy(
            appOpenCount = current.appOpenCount.saturatingAdd(1L),
            history = current.history.updateDay(date) { it.copy(appOpenCount = it.appOpenCount.saturatingAdd(1L)) },
        )
    }

    fun addUsage(current: LifetimeStatistics, slices: List<DailyUsageDuration>, target: CodexUsageTarget?): LifetimeStatistics {
        fun total(part: (UsageDurationDelta) -> Long) = slices.fold(0L) { sum, slice -> sum.saturatingAdd(part(slice.usage)) }
        val usage = current.copy(
            history = current.history.withDailyUsage(slices),
            totalForegroundMs = current.totalForegroundMs.saturatingAdd(total { it.totalMs }),
            browsingMs = current.browsingMs.saturatingAdd(total { it.browsingMs }),
            watchingMs = current.watchingMs.saturatingAdd(total { it.watchingMs }),
            codexMs = current.codexMs.saturatingAdd(total { it.codexMs }),
            readingMs = current.readingMs.saturatingAdd(total { it.readingMs }),
            animeMs = current.animeMs.saturatingAdd(total { it.animeMs }),
        )
        return target?.let { addCodexUsage(usage, it, total { slice -> slice.totalMs }) } ?: usage
    }

    fun recordWatched(
        current: LifetimeStatistics,
        source: SourceKey,
        tags: Set<String>,
        date: LocalDate,
        tagLimit: Int = WATCHED_TAGS_PER_SOURCE,
    ): LifetimeStatistics {
        return current.copy(
            history = current.history.updateDay(date) { it.copy(watchedPostCount = it.watchedPostCount.saturatingAdd(1L)) },
            watchedPostCount = current.watchedPostCount.saturatingAdd(1L),
            watchedBySource = current.watchedBySource.increment(source),
        ).recordWatchedTags(source, tags, tagLimit)
    }

    fun recordSearch(
        current: LifetimeStatistics,
        sources: Set<SourceKey>,
        terms: Set<SearchTerm>,
        date: LocalDate,
    ): LifetimeStatistics {
        var sourceCounts = current.searchesBySource
        sources.forEach { source -> sourceCounts = sourceCounts.increment(source) }
        val tagCounts = current.searchesByTag.toMutableMap()
        val searchedOn = current.searchedOn.toMutableMap()
        for (key in searchedKeys(sources, terms)) {
            tagCounts[key] = (tagCounts[key] ?: 0L).saturatingAdd(1L)
            searchedOn[key] = maxOf(date, searchedOn[key] ?: date)
        }
        return current.copy(
            history = current.history.updateDay(date) { it.copy(searchCount = it.searchCount.saturatingAdd(1L)) },
            searchCount = current.searchCount.saturatingAdd(1L),
            searchesBySource = sourceCounts,
            searchesByTag = tagCounts,
            searchedOn = searchedOn,
        )
    }

    fun recordForYouSave(current: LifetimeStatistics): LifetimeStatistics {
        return current.copy(forYouSaveCount = current.forYouSaveCount.saturatingAdd(1L))
    }

    fun recordPostUrlCopy(current: LifetimeStatistics): LifetimeStatistics {
        return current.copy(postUrlCopyCount = current.postUrlCopyCount.saturatingAdd(1L))
    }

    fun recordCodexEntry(current: LifetimeStatistics, codexId: String, codexName: String? = null): LifetimeStatistics {
        val normalized = codexId.trim()
        if (normalized.isBlank()) return current
        val named = codexName?.let { (current.codexStatistics[normalized] ?: CodexStatistics()).named(it) }
        return current.copy(
            codexEntryCounts = current.codexEntryCounts.increment(normalized),
            codexStatistics = named?.let { current.codexStatistics + (normalized to it) } ?: current.codexStatistics,
        )
    }

    private fun CodexStatistics.named(codexName: String?): CodexStatistics =
        codexName?.trim()?.takeIf(String::isNotBlank)?.let { copy(name = it.take(MAX_CODEX_NAME_LENGTH)) } ?: this
}

internal val STATISTICS_WRITE_DELAY = 10.seconds

class DataStoreStatisticsRepository private constructor(
    store: JsonDataStore<Map<String, ProfileStatisticsSnapshot>>,
    clock: Clock,
    writeBehind: WriteBehind?,
    writeGuard: ProfileLibraryWriteGuard?,
) : StatisticsRepository by CellStatisticsRepository(store.writeBehind(writeBehind, STATISTICS_WRITE_DELAY), clock, writeGuard),
    AsynchronousStore by store {
    constructor(
        baseDirectory: File,
        scope: CoroutineScope,
        recoveryRegistry: FileStoreRecoveryRegistry = FileStoreRecoveryRegistry(),
        clock: Clock = Clock.systemDefaultZone(),
        writeBehind: WriteBehind? = null,
        writeGuard: ProfileLibraryWriteGuard? = null,
    ) : this(openStatisticsDataStore(baseDirectory, scope, recoveryRegistry), clock, writeBehind, writeGuard)
}

fun refuseNewerStatisticsFile(baseDirectory: File) {
    val stored = statisticsVersionAtHead(baseDirectory.resolve(DATASTORE_STATISTICS_FILE_NAME)) ?: return
    if (stored > STATISTICS_DATASTORE_SCHEMA_VERSION) {
        throw UnsupportedStoreSchemaException(DATASTORE_STATISTICS_FILE_NAME, stored, STATISTICS_DATASTORE_SCHEMA_VERSION)
    }
}

internal fun statisticsVersionAtHead(file: File): Int? {
    if (!file.isFile) return null
    val head = ByteArray(STATISTICS_HEAD_BYTES)
    val read = file.inputStream().use { it.read(head) }
    return STATISTICS_HEAD_VERSION.find(head.decodeToString(0, read.coerceAtLeast(0)))?.groupValues?.get(1)?.toIntOrNull()
}

private const val STATISTICS_HEAD_BYTES = 64
private val STATISTICS_HEAD_VERSION = Regex("^\\{\\s*\"schemaVersion\"\\s*:\\s*(\\d+)")

internal fun openStatisticsDataStore(
    baseDirectory: File,
    scope: CoroutineScope,
    recoveries: FileStoreRecoveryRegistry,
): JsonDataStore<Map<String, ProfileStatisticsSnapshot>> = openDecodedJsonDataStore(
    file = baseDirectory.resolve(DATASTORE_STATISTICS_FILE_NAME),
    logicalStore = "Statistics",
    schemaVersion = STATISTICS_DATASTORE_SCHEMA_VERSION,
    oldestSchemaVersion = OLDEST_STATISTICS_DATASTORE_SCHEMA_VERSION,
    defaultValue = StatisticsDataStoreFile(),
    serializer = StatisticsDataStoreFile.serializer(),
    scope = scope,
    validate = StatisticsDataStoreFile::validate,
    recoveries = recoveries,
    decode = StatisticsDataStoreFile::toDomain,
    encode = StatisticsDataStoreFile::fromDomain,
    canonical = { statistics -> statistics },
)

internal class CellStatisticsRepository(
    private val cell: StateCell<Map<String, ProfileStatisticsSnapshot>>,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val writeGuard: ProfileLibraryWriteGuard? = null,
) : StatisticsRepository {
    override fun observeLifetime(profileId: String): Flow<LifetimeStatistics> = cell.data.map { profiles ->
        profiles[profileId]?.let { it.lifetime.copy(history = deriveLifetimeHistory(it.years, LocalDate.now(clock))) }
            ?: LifetimeStatistics()
    }.distinctUntilChanged()

    override fun observeAvailableYears(profileId: String): Flow<List<Int>> = cell.data.map { profiles ->
        profiles[profileId]?.years.orEmpty().filterValues { it.hasActivity() }.keys.sortedDescending()
    }.distinctUntilChanged()

    override fun observeYear(profileId: String, year: Int): Flow<YearlyStatistics?> =
        cell.data.map { it[profileId]?.years?.get(year) }.distinctUntilChanged()

    override fun observeAllProfiles(): Flow<Map<String, ProfileStatisticsSnapshot>> = cell.data.distinctUntilChanged()

    override suspend fun addUsage(profileId: String, dailyUsage: List<DailyUsageDuration>, codexTarget: CodexUsageTarget?) {
        if (dailyUsage.isEmpty() || profileId.isBlank()) return
        val codexOwner = codexTarget?.let { ProfileLibraryIds.statisticsOwner(it.codexId, profileId) }
        if (codexTarget == null || codexOwner == profileId) {
            mutateProfile(profileId) { snapshot, _ -> snapshot.addUsage(profileId, dailyUsage, codexTarget) }
            return
        }
        cell.update { profiles ->
            var next = profiles
            if (writeGuard?.isRetired(profileId) != true) {
                next = next + (profileId to (next[profileId] ?: ProfileStatisticsSnapshot()).addUsage(profileId, dailyUsage, null))
            }
            val owner = requireNotNull(codexOwner)
            if (owner.isNotBlank() && writeGuard?.isRetired(owner) != true) {
                next = next + (owner to (next[owner] ?: ProfileStatisticsSnapshot()).addCodexOnlyUsage(owner, dailyUsage, codexTarget))
            }
            next
        }
    }

    override suspend fun recordCodexPostOpen(profileId: String, codexId: String, postKey: String, label: String, codexName: String?) =
        record(profileId) { current, _, _ -> StatisticsPolicies.recordCodexPostOpen(current, codexId, postKey, label, codexName) }

    override suspend fun recordAppOpen(profileId: String) =
        record(profileId) { current, date, _ -> StatisticsPolicies.recordAppOpen(current, date) }

    override suspend fun recordWatchedPost(profileId: String, source: SourceKey, tags: Set<String>, codexOpen: CodexPostOpen?) =
        record(profileId) { current, date, tagLimit ->
            val watched = StatisticsPolicies.recordWatched(current, source, tags, date, tagLimit)
            codexOpen?.let { StatisticsPolicies.recordCodexPostOpen(watched, it.codexId, it.postKey, it.label, it.codexName) } ?: watched
        }

    override suspend fun recordSearch(profileId: String, sources: Set<SourceKey>, terms: Set<SearchTerm>) =
        record(profileId) { current, date, _ -> StatisticsPolicies.recordSearch(current, sources, terms, date) }

    override suspend fun recordForYouSave(profileId: String) =
        record(profileId) { current, _, _ -> StatisticsPolicies.recordForYouSave(current) }

    override suspend fun recordPostUrlCopy(profileId: String) =
        record(profileId) { current, _, _ -> StatisticsPolicies.recordPostUrlCopy(current) }

    override suspend fun recordCodexEntry(profileId: String, codexId: String, codexName: String?) =
        record(profileId) { current, _, _ -> StatisticsPolicies.recordCodexEntry(current, codexId, codexName) }

    override suspend fun deleteProfileStatistics(profileId: String) {
        cell.update { profiles -> profiles - profileId }
        cell.flush()
    }

    override suspend fun mergeRestored(imported: Map<String, ProfileStatisticsSnapshot>) {
        cell.update { profiles -> mergeRestoredProfiles(profiles, imported) }
        cell.flush()
    }

    override suspend fun mergeRestoredLegacy(imported: LifetimeStatistics, allowedProfileIds: Set<String>?) =
        mergeRestored(migrateLegacyStatistics(imported, allowedProfileIds))

    override suspend fun claimOrphanedMainLegacyStatistics(primaryProfileId: String, existingProfileIds: Set<String>) {
        if (writeGuard?.isRetired(DEFAULT_MAIN_PROFILE_ID) == true || writeGuard?.isRetired(primaryProfileId) == true) return
        var changed = false
        cell.update { profiles ->
            claimOrphanedMainProfile(profiles, primaryProfileId, existingProfileIds)?.also { changed = true } ?: profiles
        }
        if (changed) cell.flush()
    }


    private suspend fun record(profileId: String, transform: (LifetimeStatistics, LocalDate, Int) -> LifetimeStatistics) =
        mutateProfile(profileId) { snapshot, today -> snapshot.record(profileId, today, transform) }

    private suspend fun mutateProfile(
        profileId: String,
        transform: (ProfileStatisticsSnapshot, LocalDate) -> ProfileStatisticsSnapshot,
    ) {
        val today = LocalDate.now(clock)
        cell.update { profiles ->
            if (profileId.isBlank() || writeGuard?.isRetired(profileId) == true) profiles
            else profiles + (profileId to transform(profiles[profileId] ?: ProfileStatisticsSnapshot(), today))
        }
    }
}

internal fun Long.saturatingAdd(delta: Long): Long {
    val normalizedDelta = delta.coerceAtLeast(0L)
    return if (this > Long.MAX_VALUE - normalizedDelta) Long.MAX_VALUE else this + normalizedDelta
}

private fun DailyActivity.normalizeNonNegative(): DailyActivity = DailyActivity(
    appOpenCount = appOpenCount.coerceAtLeast(0L),
    totalForegroundMs = totalForegroundMs.coerceAtLeast(0L),
    browsingMs = browsingMs.coerceAtLeast(0L),
    watchingMs = watchingMs.coerceAtLeast(0L),
    codexMs = codexMs.coerceAtLeast(0L),
    readingMs = readingMs.coerceAtLeast(0L),
    animeMs = animeMs.coerceAtLeast(0L),
    watchedPostCount = watchedPostCount.coerceAtLeast(0L),
    searchCount = searchCount.coerceAtLeast(0L),
)

private fun CodexStatistics.normalizeNonNegative(): CodexStatistics = copy(
    browsingMs = browsingMs.coerceAtLeast(0L),
    watchingMs = watchingMs.coerceAtLeast(0L),
    posts = posts.mapValues { (_, post) ->
        post.copy(
            opens = post.opens.coerceAtLeast(0L),
            videoMs = post.videoMs.coerceAtLeast(0L),
            imageMs = post.imageMs.coerceAtLeast(0L),
        )
    },
)

internal fun parseHistoryDay(day: String): LocalDate = try {
    LocalDate.parse(day)
} catch (invalid: DateTimeParseException) {
    throw IllegalArgumentException("Statistics history key is not a date", invalid)
}

private fun Map<String, Long>.decodeSourceCounts(): Map<SourceKey, Long> {
    return entries.mapNotNull { (name, count) ->
        val source = SourceKey.parse(name) ?: return@mapNotNull null
        val normalizedCount = count.takeIf { it > 0L } ?: return@mapNotNull null
        source to normalizedCount
    }.toMap()
}

private fun Map<SourceKey, Long>.encodeSourceCounts(): Map<String, Long> {
    return entries.sortedBy { it.key.id }.associate { (source, count) -> source.id to count }
}

private fun Map<SourceKey, Long>.normalizeCounts(): Map<SourceKey, Long> {
    return mapValues { (_, count) -> count.coerceAtLeast(0L) }.filterValues { count -> count > 0L }
}

private fun <K> Map<K, Long>.increment(key: K): Map<K, Long> {
    return toMutableMap().apply { this[key] = (this[key] ?: 0L).saturatingAdd(1L) }
}

fun Query.searchedTerms(): Set<SearchTerm> = portableTermsForUnified().includeTerms.toSet()

private fun searchedKeys(sources: Set<SourceKey>, terms: Set<SearchTerm>): List<SearchedTagKey> {
    val normalizedTerms = terms.mapNotNullTo(linkedSetOf(), SearchTerm::normalizedForCountOrNull)
    return sources.flatMap { source -> normalizedTerms.map { term -> SearchedTagKey(source, term) } }
}

private fun SearchTerm.normalizedForCountOrNull(): SearchTerm? {
    val normalizedValue = value.trim().takeIf(String::isNotBlank) ?: return null
    return copy(value = normalizedValue, sourceNamespace = sourceNamespace?.trim()?.lowercase()?.takeIf(String::isNotBlank))
}

private fun decodeSearchedTagCounts(
    general: List<StatisticsTagCountRecord>,
    typed: List<StatisticsTypedTagCountRecord>,
): Map<SearchedTagKey, Long> {
    val counts = general.decodeTagCounts().mapKeysTo(linkedMapOf()) { (key, _) -> SearchedTagKey(key.source, SearchTerm(key.tag)) }
    typed.forEach { record ->
        val source = SourceKey.parse(record.source) ?: return@forEach
        val facet = SearchFacet.entries.firstOrNull { it.name == record.facet } ?: return@forEach
        val term = SearchTerm(record.tag, facet, record.sourceNamespace).normalizedForCountOrNull() ?: return@forEach
        if (record.count <= 0L) return@forEach
        val key = SearchedTagKey(source, term)
        counts[key] = (counts[key] ?: 0L).saturatingAdd(record.count)
    }
    return counts
}

private fun decodeSearchedOn(
    general: List<StatisticsTagDateRecord>,
    typed: List<StatisticsTypedTagDateRecord>,
): Map<SearchedTagKey, LocalDate> {
    val dates = linkedMapOf<SearchedTagKey, LocalDate>()
    fun put(source: String, term: SearchTerm?, date: String) {
        val key = SourceKey.parse(source)?.let { parsed -> term?.normalizedForCountOrNull()?.let { SearchedTagKey(parsed, it) } } ?: return
        val day = parseHistoryDay(date)
        dates[key] = maxOf(day, dates[key] ?: day)
    }
    general.forEach { record -> put(record.source, SearchTerm(record.tag), record.date) }
    typed.forEach { record ->
        val facet = SearchFacet.entries.firstOrNull { it.name == record.facet }
        put(record.source, facet?.let { SearchTerm(record.tag, it, record.sourceNamespace) }, record.date)
    }
    return dates
}

private fun Map<SearchedTagKey, LocalDate>.encodeSearchedOn(): List<StatisticsTagDateRecord> =
    entries.sortedWith(compareBy({ it.key.source.id }, { it.key.term.value }))
        .map { (key, date) -> StatisticsTagDateRecord(key.source.id, key.term.value, date.toString()) }

private fun Map<SearchedTagKey, LocalDate>.encodeTypedSearchedOn(): List<StatisticsTypedTagDateRecord> =
    entries.sortedWith(compareBy({ it.key.source.id }, { it.key.term.facet }, { it.key.term.sourceNamespace }, { it.key.term.value }))
        .map { (key, date) ->
            StatisticsTypedTagDateRecord(key.source.id, key.term.value, key.term.facet.name, key.term.sourceNamespace, date.toString())
        }

private fun Map<SearchedTagKey, LocalDate>.normalizeSearchedOn(counted: Set<SearchedTagKey>): Map<SearchedTagKey, LocalDate> {
    val dates = linkedMapOf<SearchedTagKey, LocalDate>()
    forEach { (key, date) ->
        val normalized = key.term.normalizedForCountOrNull()?.let { SearchedTagKey(key.source, it) }?.takeIf { it in counted } ?: return@forEach
        dates[normalized] = maxOf(date, dates[normalized] ?: date)
    }
    return dates
}

private fun Map<SearchedTagKey, Long>.encodeTypedTagCounts(): List<StatisticsTypedTagCountRecord> =
    entries.sortedWith(compareBy({ it.key.source.id }, { it.key.term.facet }, { it.key.term.sourceNamespace }, { it.key.term.value }))
        .map { (key, count) ->
            StatisticsTypedTagCountRecord(key.source.id, key.term.value, key.term.facet.name, key.term.sourceNamespace, count)
        }

private fun Map<SearchedTagKey, Long>.normalizeSearchedTagCounts(): Map<SearchedTagKey, Long> =
    entries.mapNotNull { (key, count) ->
        val term = key.term.normalizedForCountOrNull() ?: return@mapNotNull null
        val normalizedCount = count.coerceAtLeast(0L).takeIf { it > 0L } ?: return@mapNotNull null
        SearchedTagKey(key.source, term) to normalizedCount
    }.toMap()

private fun List<StatisticsTagCountRecord>.decodeTagCounts(): Map<StatisticsTagKey, Long> {
    val tags = linkedMapOf<StatisticsTagKey, Long>()
    forEach { record ->
        val source = SourceKey.parse(record.source) ?: return@forEach
        val tag = record.tag.trim().takeIf(String::isNotBlank) ?: return@forEach
        if (record.count <= 0L) return@forEach
        val key = StatisticsTagKey(source, tag)
        tags[key] = (tags[key] ?: 0L).saturatingAdd(record.count)
    }
    return tags
}

private fun Map<StatisticsTagKey, Long>.encodeTagCounts(): List<StatisticsTagCountRecord> =
    entries.sortedWith(compareBy({ it.key.source.id }, { it.key.tag }))
        .map { (key, count) -> StatisticsTagCountRecord(key.source.id, key.tag, count) }

private fun Map<StatisticsTagKey, Long>.normalizeTagCounts(): Map<StatisticsTagKey, Long> =
    entries.mapNotNull { (key, count) ->
        val tag = key.tag.trim().takeIf(String::isNotBlank) ?: return@mapNotNull null
        val normalizedCount = count.coerceAtLeast(0L).takeIf { it > 0L } ?: return@mapNotNull null
        StatisticsTagKey(key.source, tag) to normalizedCount
    }.toMap()
