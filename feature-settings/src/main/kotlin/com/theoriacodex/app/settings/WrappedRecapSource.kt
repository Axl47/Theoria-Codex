package com.theoriacodex.app.settings

import com.theoriacodex.app.codex.codexBelongsToProfile
import com.theoriacodex.app.media.PostFormat
import com.theoriacodex.app.media.postFormat
import com.theoriacodex.app.recommend.SharedTagAffinity
import com.theoriacodex.app.recommend.TagAffinityInputs
import com.theoriacodex.app.statistics.AppUsageTracker
import com.theoriacodex.app.statistics.ProfileOverallStatistics
import com.theoriacodex.app.statistics.ProfileStatistics
import com.theoriacodex.app.statistics.StatisticsProjection
import com.theoriacodex.app.statistics.StatsShareRecapInputs
import com.theoriacodex.app.statistics.WrappedEntryPlacement
import com.theoriacodex.app.statistics.WrappedRecap
import com.theoriacodex.app.statistics.WrappedRecapProjection
import com.theoriacodex.app.statistics.codexStatistics
import com.theoriacodex.app.statistics.withLiveUsage
import com.theoriacodex.app.statistics.wrappedAvailableYears
import com.theoriacodex.app.statistics.wrappedEntryPlacement
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.LikedPost
import com.theoriacodex.data.repository.LikesRepository
import com.theoriacodex.data.repository.RecommendationProfile
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.StatisticsRepository
import com.theoriacodex.data.repository.YearlyStatistics
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class WrappedYearPreview(val year: Int, val coverPosts: List<Post>, val subtitle: String)

data class WrappedStatsEntryState(
    val availableYears: List<Int> = emptyList(),
    val preview: WrappedYearPreview? = null,
    val profileId: String = DEFAULT_MAIN_PROFILE_ID,
)

data class YearShareBundle(
    val year: Int,
    val profiles: List<ProfileStatistics>,
    val recapInputs: Map<String, StatsShareRecapInputs>,
)

@OptIn(ExperimentalCoroutinesApi::class)
class WrappedRecapSource(
    private val statisticsRepository: StatisticsRepository,
    private val codexRepository: CodexRepository,
    private val likesRepository: LikesRepository,
    private val appUsageTracker: AppUsageTracker,
    private val seriesRepository: SeriesRepository? = null,
    private val sharedTagAffinity: SharedTagAffinity? = null,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    fun observeEntryState(
        activeProfile: Flow<RecommendationProfile>,
        primaryProfileId: Flow<String>,
        zoneId: ZoneId = ZoneId.systemDefault(),
        today: () -> LocalDate = { LocalDate.now(zoneId) },
    ): Flow<WrappedStatsEntryState> {
        val owners = combine(activeProfile.map { it.profileId }, primaryProfileId) { active, primary -> active to (active == primary) }
        return owners.distinctUntilChanged().flatMapLatest { (profileId, primary) ->
            val seriesReads = seriesRepository?.takeIf { primary }?.observeReadActivityTimestamps() ?: flowOf(emptyList())
            profileCodexIds(profileId).flatMapLatest { codexIds ->
                combine(
                    statisticsRepository.observeAvailableYears(profileId),
                    likesRepository.observeLikes(profileId),
                    codexRepository.observeCodexSummaries(codexIds, coverLimit = 1),
                    seriesReads,
                ) { statsYears, likes, _, reads -> EntryInputs(statsYears, likes, reads) }
                    .mapLatest { inputs ->
                        entryState(profileId, primary, codexIds, inputs.statsYears, inputs.likes, inputs.seriesReads, zoneId, today())
                    }
            }
        }.distinctUntilChanged().flowOn(computationDispatcher)
    }

    suspend fun loadRecapSnapshot(
        profile: RecommendationProfile,
        isPrimaryProfile: Boolean,
        year: Int,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): WrappedRecap = withContext(computationDispatcher) {
        val yearly = yearStatistics(profile.profileId, year)
        val library = library(profile.profileId)
        val likes = likesRepository.observeLikes(profile.profileId).first().filter { yearOf(it.likedAtEpochMs, zoneId) == year }
        val start = LocalDate.of(year, 1, 1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val end = LocalDate.of(year + 1, 1, 1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        WrappedRecapProjection.build(
            profileId = profile.profileId,
            profileName = profile.name,
            isPrimaryProfile = isPrimaryProfile,
            year = year,
            statistics = yearly.statistics,
            firstDatedActivity = yearly.coverage.firstDatedActivity,
            hasUndatedLegacyActivity = yearly.coverage.hasUndatedLegacyActivity,
            codices = library.codices,
            codexItems = library.items,
            postsById = library.postsById,
            likesInYear = likes,
            seriesActivityInYear = seriesRepository?.seriesActivityInRange(start, end).orEmpty(),
            lifetimeTagAffinity = tagAffinity(profile.profileId),
            zoneId = zoneId,
        )
    }

    suspend fun loadYearShareBundle(
        year: Int,
        profiles: List<RecommendationProfile>,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): YearShareBundle = withContext(computationDispatcher) {
        val loaded = profiles.map { profile -> yearShare(profile, year, zoneId) }
        YearShareBundle(year, loaded.map { it.first }, loaded.associate { it.first.profileId to it.second })
    }

    private suspend fun yearShare(
        profile: RecommendationProfile,
        year: Int,
        zoneId: ZoneId,
    ): Pair<ProfileStatistics, StatsShareRecapInputs> {
        val yearly = yearStatistics(profile.profileId, year)
        val library = library(profile.profileId)
        val savedInYear = library.items.filter { yearOf(it.savedAtEpochMs, zoneId) == year }
        val likedInYear = likesRepository.observeLikes(profile.profileId).first().filter { yearOf(it.likedAtEpochMs, zoneId) == year }
        val withActivity = StatisticsProjection.buildYear(yearly, library.codices).codices
        val shown = withActivity.mapTo(HashSet()) { it.codexId }
        val savedOnly = library.codices.filter { codex -> codex.codexId !in shown && savedInYear.any { it.codexId == codex.codexId } }
        val statistics = yearly.statistics
        val overall = ProfileOverallStatistics(
            totalForegroundMs = statistics.totalForegroundMs,
            browsingMs = statistics.browsingMs,
            watchingMs = statistics.watchingMs,
            codexMs = statistics.codexMs,
            readingMs = statistics.readingMs,
            animeMs = statistics.animeMs,
            appOpenCount = statistics.appOpenCount,
            watchedPostCount = statistics.watchedPostCount,
            savedPostIds = savedInYear.mapTo(HashSet(), CodexItem::postId) + likedInYear.map(LikedPost::postId),
            searchCount = statistics.searchCount,
        )
        val savedIds = savedInYear.mapTo(HashSet(), CodexItem::postId)
        val inputs = StatsShareRecapInputs(
            codexItems = savedInYear,
            postsById = library.postsById.filterKeys { it in savedIds },
        )
        val codices = withActivity + codexStatistics(statistics, savedOnly)
        return ProfileStatistics(profile.profileId, profile.name, codices, overall) to inputs
    }

    private suspend fun entryState(
        profileId: String,
        primary: Boolean,
        codexIds: Set<String>,
        statsYears: List<Int>,
        likes: List<LikedPost>,
        seriesReads: List<Long>,
        zoneId: ZoneId,
        today: LocalDate,
    ): WrappedStatsEntryState {
        val items = codexRepository.codexItems(codexIds)
        val years = wrappedAvailableYears(
            statsYears, items.map(CodexItem::savedAtEpochMs), likes.map(LikedPost::likedAtEpochMs), seriesReads, primary, zoneId,
        )
        val featured = (wrappedEntryPlacement(today, years) as? WrappedEntryPlacement.SeasonalTop)?.featuredYear
        return WrappedStatsEntryState(years, featured?.let { preview(profileId, it, items, likes, zoneId) }, profileId)
    }

    private suspend fun preview(profileId: String, year: Int, items: List<CodexItem>, likes: List<LikedPost>, zoneId: ZoneId): WrappedYearPreview {
        val inYear = items.filter { yearOf(it.savedAtEpochMs, zoneId) == year }
        val saved = (inYear.map(CodexItem::postId) + likes.filter { yearOf(it.likedAtEpochMs, zoneId) == year }.map(LikedPost::postId)).toSet()
        val foregroundMs = statisticsRepository.observeYear(profileId, year).first()?.statistics?.totalForegroundMs ?: 0L
        val covers = inYear.sortedByDescending(CodexItem::savedAtEpochMs).map(CodexItem::postId).distinct()
            .take(PREVIEW_CANDIDATES).mapNotNull { codexRepository.getPost(it) }
            .filter { postFormat(it) == PostFormat.STILL }.take(PREVIEW_COVERS)
        val subtitle = listOfNotNull(
            foregroundMs.takeIf { it > 0L }?.let { "${formatStatsDuration(it)} in app" },
            saved.size.takeIf { it > 0 }?.let { "$it saved" },
        ).joinToString(" · ")
        return WrappedYearPreview(year, covers, subtitle)
    }

    private fun profileCodexIds(profileId: String): Flow<Set<String>> = codexRepository.observeCodices()
        .map { codices -> codices.filter { codexBelongsToProfile(it.codexId, profileId) }.mapTo(linkedSetOf(), Codex::codexId) }
        .distinctUntilChanged()

    private suspend fun yearStatistics(profileId: String, year: Int): YearlyStatistics =
        (statisticsRepository.observeYear(profileId, year).first() ?: YearlyStatistics(profileId, year))
            .withLiveUsage(appUsageTracker.liveUsage.value)

    private suspend fun library(profileId: String): ProfileLibrary {
        val codices = codexRepository.observeCodices().first().filter { codexBelongsToProfile(it.codexId, profileId) }
        val codexIds = codices.mapTo(linkedSetOf(), Codex::codexId)
        if (codexIds.isEmpty()) return ProfileLibrary(codices, emptyList(), emptyMap())
        val posts = codexRepository.observeLibraryPosts(codexIds).first().associateBy(Post::id)
        return ProfileLibrary(codices, codexRepository.codexItems(codexIds), posts)
    }

    private suspend fun tagAffinity(profileId: String): TagAffinityInputs =
        sharedTagAffinity?.let { shared -> withTimeoutOrNull(TAG_AFFINITY_WAIT_MS) { shared.forProfile(profileId) } } ?: TagAffinityInputs.Empty

    private fun yearOf(epochMs: Long, zoneId: ZoneId): Int = Instant.ofEpochMilli(epochMs).atZone(zoneId).year
}

private data class EntryInputs(val statsYears: List<Int>, val likes: List<LikedPost>, val seriesReads: List<Long>)

private data class ProfileLibrary(val codices: List<Codex>, val items: List<CodexItem>, val postsById: Map<PostId, Post>)

private const val PREVIEW_CANDIDATES = 24
private const val PREVIEW_COVERS = 4
private const val TAG_AFFINITY_WAIT_MS = 3_000L
