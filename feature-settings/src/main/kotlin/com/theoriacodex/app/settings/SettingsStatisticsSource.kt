package com.theoriacodex.app.settings

import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.app.statistics.codexStatistics
import com.theoriacodex.app.codex.codexBelongsToProfile
import com.theoriacodex.app.statistics.AppUsageTracker
import com.theoriacodex.app.statistics.ProfileOverallStatistics
import com.theoriacodex.app.statistics.ProfileStatistics
import com.theoriacodex.app.statistics.StatisticsProjection
import com.theoriacodex.app.statistics.StatisticsSummary
import com.theoriacodex.app.statistics.saturatingPlus
import com.theoriacodex.app.statistics.withLiveUsage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.LifetimeStatistics
import com.theoriacodex.data.repository.UsageDurationDelta
import com.theoriacodex.data.repository.RecommendationProfile
import com.theoriacodex.data.repository.StatisticsRepository
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.ExperimentalCoroutinesApi

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsStatisticsSource(
    private val statisticsRepository: StatisticsRepository,
    private val codexRepository: CodexRepository,
    private val appUsageTracker: AppUsageTracker,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    fun observe(
        activeProfileIds: Flow<String>,
        profiles: Flow<List<RecommendationProfile>> = flowOf(emptyList()),
    ): Flow<StatisticsSummary> {
        val active = activeProfileIds.map(String::trim).distinctUntilChanged().flatMapLatest { profileId ->
            val saved = observeProfileContent(profileId).distinctUntilChanged()
                .map { content -> StatisticsProjection.prepareContent(content.codices, content.posts) }
            combine(statisticsRepository.observeLifetime(profileId), saved) { lifetime, prepared -> Triple(profileId, lifetime, prepared) }
        }.flowOn(computationDispatcher)
        val settled = combine(active, observeProfiles(profiles)) { (profileId, lifetime, saved), rows ->
            StatisticsProjection.build(lifetime = lifetime, savedContent = saved, profileId = profileId).copy(
                codices = codexStatistics(lifetime, withSystemCodices(saved.codices)),
                profiles = rows,
            )
        }.flowOn(computationDispatcher)
        return combine(settled, appUsageTracker.liveUsage) { summary, usage ->
            summary.withLiveUsage(usage).copy(
                profiles = summary.profiles.map { profile ->
                    if (profile.profileId == usage.profileId) profile.copy(overall = profile.overall.withLiveUsage(usage.delta)) else profile
                },
            )
        }.flowOn(computationDispatcher)
    }

    private fun observeProfiles(profiles: Flow<List<RecommendationProfile>>): Flow<List<ProfileStatistics>> {
        val owned = combine(codexRepository.holdingCodices(), profiles, ::Pair).flatMapLatest { (codices, known) ->
            if (known.isEmpty()) return@flatMapLatest flowOf(emptyList())
            combine(known.map { profile ->
                val profileCodices = codices.filter { codexBelongsToProfile(it.codexId, profile.profileId) }
                codexRepository.observeSavedPostIds(profileCodices.mapTo(linkedSetOf(), Codex::codexId))
                    .map { savedPostIds -> OwnedProfileContent(profile, profileCodices, savedPostIds) }
            }) { it.toList() }
        }
        return combine(owned, statisticsRepository.observeAllProfiles()) { contents, snapshots ->
            contents.map { (profile, codices, savedPostIds) ->
                val lifetime = snapshots[profile.profileId]?.lifetime ?: LifetimeStatistics()
                ProfileStatistics(
                    profileId = profile.profileId,
                    name = profile.name,
                    codices = codexStatistics(lifetime, withSystemCodices(codices)),
                    overall = ProfileOverallStatistics(
                        totalForegroundMs = lifetime.totalForegroundMs,
                        browsingMs = lifetime.browsingMs,
                        watchingMs = lifetime.watchingMs,
                        codexMs = lifetime.codexMs,
                        readingMs = lifetime.readingMs,
                        animeMs = lifetime.animeMs,
                        appOpenCount = lifetime.appOpenCount,
                        watchedPostCount = lifetime.watchedPostCount,
                        savedPostIds = savedPostIds,
                        searchCount = lifetime.searchCount,
                    ),
                )
            }
        }
    }

    private fun withSystemCodices(codices: List<Codex>): List<Codex> = (codices + listOf(
        Codex(com.theoriacodex.app.codex.SAVED_CODEX_ID, "Saved", 0L),
        Codex(com.theoriacodex.app.codex.FOLLOWED_CODEX_ID, "Followed", 0L),
        Codex(com.theoriacodex.app.codex.SAVED_SEARCHES_CODEX_ID, "Saved Searches", 0L),
    )).distinctBy(Codex::codexId)

    private fun observeProfileContent(profileId: String): Flow<SettingsStatisticsContent> {
        return codexRepository.holdingCodices().flatMapLatest { allCodices ->
            val visibleCodices = allCodices.filter { codex ->
                codexBelongsToProfile(codex.codexId, profileId)
            }
            if (visibleCodices.isEmpty()) {
                flowOf(SettingsStatisticsContent())
            } else {
                codexRepository.observeLibraryPosts(visibleCodices.mapTo(linkedSetOf()) { it.codexId })
                    .map { SettingsStatisticsContent(visibleCodices, it) }
            }
        }
    }
}

private data class OwnedProfileContent(
    val profile: RecommendationProfile,
    val codices: List<Codex>,
    val savedPostIds: Set<PostId>,
)

private fun ProfileOverallStatistics.withLiveUsage(usage: UsageDurationDelta) = copy(
    totalForegroundMs = totalForegroundMs.saturatingPlus(usage.totalMs),
    browsingMs = browsingMs.saturatingPlus(usage.browsingMs),
    watchingMs = watchingMs.saturatingPlus(usage.watchingMs),
    codexMs = codexMs.saturatingPlus(usage.codexMs),
    readingMs = readingMs.saturatingPlus(usage.readingMs),
    animeMs = animeMs.saturatingPlus(usage.animeMs),
)

private data class SettingsStatisticsContent(
    val codices: List<Codex> = emptyList(),
    val posts: List<Post> = emptyList(),
)

private fun CodexRepository.holdingCodices(): Flow<List<Codex>> =
    observeCodices().map { codices -> codices.filter { ProfileLibraryIds.holdsItems(it.codexId) } }.distinctUntilChanged()
