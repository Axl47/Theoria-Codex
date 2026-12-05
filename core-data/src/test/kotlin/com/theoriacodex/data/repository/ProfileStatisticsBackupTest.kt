package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProfileStatisticsBackupTest {
    @get:Rule val temporary = TemporaryFolder()
    private val codec = ProfileBackupCodec()

    @Test fun `profile statistics are written as version 6 with years and lifetime tags only (ADR 0024)`() {
        val backup = backup(mapOf(MAIN to snapshot(MAIN, 2025 to activity(MAIN, 2L, 2025)), ALT to snapshot(ALT, 2026 to activity(ALT, 3L, 2026))))

        val tree = tree(backup)

        assertEquals(6, tree.getValue("version").jsonPrimitive.int)
        assertFalse("statistics" in tree)
        val main = tree.getValue("profileStatistics").jsonObject.getValue(MAIN).jsonObject
        assertEquals(setOf("years", "lifetimeWatchedByTag", "lifetimeWatchedTagFloors"), main.keys)
        assertEquals(backup.profileStatistics, codec.decode(codec.encode(backup)).profileStatistics)
        assertEquals(2L, codec.decode(codec.encode(backup)).profileStatistics!!.getValue(MAIN).lifetime.appOpenCount)
    }

    @Test fun `version 6 statistics are refused in older versions, beside legacy statistics, or for unknown profiles (ADR 0024)`() {
        val raw = tree(backup(mapOf(MAIN to snapshot(MAIN, 2026 to activity(MAIN, 1L, 2026))))).toString()
        val legacy = DurableJson.encodeToString(StatisticsStoreRecord.serializer(), StatisticsStoreRecord(appOpenCount = 1L))

        listOf(
            raw.replace("\"version\":6", "\"version\":5"),
            raw.replace("\"profileStatistics\":", "\"statistics\":$legacy,\"profileStatistics\":"),
            raw.replace("\"profileStatistics\":{\"$MAIN\"", "\"profileStatistics\":{\"ghost\""),
            raw.replace("\"years\":{\"2026\"", "\"years\":{\"26\""),
            raw.replace(ProfileLibraryIds.likes(MAIN), ProfileLibraryIds.likes(ALT)),
        ).forEach { invalid ->
            assertTrue(invalid, runCatching { codec.decode(invalid.toByteArray()) }.isFailure)
        }
        assertTrue(runCatching { codec.decode(raw.toByteArray()) }.isSuccess)
    }

    @Test fun `restoring onto another year adds the years, revives a removed profile, and is idempotent (ADR 0030)`() = runTest {
        val guard = ProfileLibraryWriteGuard()
        val target = InMemoryStatisticsRepository(clock = Clock.fixed(LocalDate.of(2027, 2, 1).atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC), writeGuard = guard)
        target.recordAppOpen(MAIN)
        target.recordAppOpen(ALT)
        guard.retire(ALT)
        target.deleteProfileStatistics(ALT)
        val service = ProfileBackupService(
            InMemorySettingsRepository(), FakeBackupStore(), InMemorySavedSearchRepository(), InMemoryReadingPositionRepository(),
            temporary.newFolder().resolve("restore.json"), statistics = target, writeGuard = guard,
        )
        val bytes = codec.encode(backup(mapOf(MAIN to snapshot(MAIN, 2026 to activity(MAIN, 3L, 2026)), ALT to snapshot(ALT, 2026 to activity(ALT, 2L, 2026)))))

        service.restore(bytes)
        val first = target.observeAllProfiles().first()
        service.restore(bytes)

        assertEquals(4L, target.observeLifetime(MAIN).first().appOpenCount)
        assertEquals(listOf(2027, 2026), target.observeAvailableYears(MAIN).first())
        assertEquals(3L, target.observeLifetime(MAIN).first().watchedByTag[StatisticsTagKey(SourceKey.PIXIV, "cat")])
        assertEquals(2L, target.observeLifetime(ALT).first().appOpenCount)
        assertFalse(guard.isRetired(ALT))
        assertEquals(first, target.observeAllProfiles().first())
    }

    @Test fun `a legacy backup restores into the legacy year with each codex under its profile (ADR 0030)`() = runTest {
        val target = InMemoryStatisticsRepository()
        val legacy = LifetimeStatistics(
            appOpenCount = 5L,
            codexStatistics = mapOf("system_likes_codex_$ALT" to CodexStatistics(browsingMs = 7L), "system:saved" to CodexStatistics(browsingMs = 1L)),
        )

        target.mergeRestoredLegacy(legacy)
        target.mergeRestoredLegacy(legacy)

        val profiles = target.observeAllProfiles().first()
        val year = { profile: String -> profiles.getValue(profile).years.getValue(LEGACY_STATISTICS_YEAR).statistics }
        assertEquals(5L, year(MAIN).appOpenCount)
        assertEquals(setOf("system:saved"), year(MAIN).codexStatistics.keys)
        assertEquals(7L, year(ALT).codexStatistics.getValue("system_likes_codex_$ALT").browsingMs)
        assertEquals(5L, target.observeLifetime(MAIN).first().appOpenCount)
    }

    @Test fun `a legacy backup without Main does not merge global counters into destination Main`() = runTest {
        val target = InMemoryStatisticsRepository()
        val settings = InMemorySettingsRepository()
        val service = ProfileBackupService(
            settings, FakeBackupStore(), InMemorySavedSearchRepository(), InMemoryReadingPositionRepository(),
            temporary.newFolder().resolve("restore.json"), statistics = target,
        )
        val altOnlyBackup = ProfileBackup(
            createdAtEpochMs = 1L,
            settings = RepositoryPolicies.normalizeSettings(
                AppSettings(recommendationProfiles = listOf(RecommendationProfile("work_alt", "Work")), activeProfileId = "work_alt"),
            ),
            library = BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList()),
            statistics = LifetimeStatistics(
                appOpenCount = 9L,
                watchedPostCount = 20L,
                codexStatistics = mapOf(ProfileLibraryIds.codex("work_alt", "1") to CodexStatistics(browsingMs = 77L)),
            ),
        )

        service.restore(codec.encode(altOnlyBackup))

        assertEquals(0L, target.observeLifetime(MAIN).first().appOpenCount)
        assertEquals(0L, target.observeLifetime(MAIN).first().watchedPostCount)
        assertEquals(
            77L,
            target.observeYear("work_alt", LEGACY_STATISTICS_YEAR).first()
                ?.statistics?.codexStatistics?.get(ProfileLibraryIds.codex("work_alt", "1"))?.browsingMs,
        )
    }

    @Test fun `five aged years of two profiles stay well inside the store and backup budgets`() {
        val profiles = listOf(MAIN, ALT).associateWith { profile ->
            profileSnapshotFromYears(profile, (2022..2026).associateWith { agedYear(profile, it) },
                LifetimeStatistics(watchedByTag = tags(WATCHED_TAGS_PER_SOURCE, "lifetime")))
        }

        val file = StatisticsDataStoreFile.fromDomain(profiles)
        val store = DurableJson.encodeToString(StatisticsDataStoreFile.serializer(), file).toByteArray().size
        val backup = codec.encode(backup(profiles)).size
        System.out.println("aged statistics store=$store backup=$backup")

        assertEquals(profiles, file.toDomain())
        assertTrue("store is $store bytes", store < 5_000_000)
        assertTrue("backup is $backup bytes", backup < PROFILE_BACKUP_MAX_BYTES / 4)
    }

    @Test fun `v6 backup rejects underscore-profile Codex keys placed under a prefix profile`() {
        val foreignCodex = ProfileLibraryIds.codex("work_alt", "cats")
        val year = LifetimeStatistics(codexStatistics = mapOf(foreignCodex to CodexStatistics(browsingMs = 5L)))
        val withBoth = ProfileBackup(
            createdAtEpochMs = 1L,
            settings = RepositoryPolicies.normalizeSettings(
                AppSettings(
                    recommendationProfiles = listOf(RecommendationProfile("work", "Work"), RecommendationProfile("work_alt", "Work Alt")),
                    activeProfileId = "work",
                ),
            ),
            library = BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList()),
            profileStatistics = mapOf("work" to snapshot("work", 2026 to year)),
        )
        val onlyWork = withBoth.copy(
            settings = RepositoryPolicies.normalizeSettings(
                AppSettings(recommendationProfiles = listOf(RecommendationProfile("work", "Work")), activeProfileId = "work"),
            ),
        )
        assertTrue(runCatching { codec.encode(withBoth) }.isFailure)
        assertTrue(runCatching { codec.encode(onlyWork) }.isFailure)
    }

    @Test fun `legacy restore journal preserves Main totals and remaps Codex statistics to restored profile IDs`() {
        val mainCodex = ProfileLibraryIds.codex(MAIN, "home")
        val altCodex = ProfileLibraryIds.codex(ALT, "fav")
        val legacy = ProfileBackup(
            createdAtEpochMs = 1L,
            settings = RepositoryPolicies.normalizeSettings(
                AppSettings(
                    recommendationProfiles = listOf(RecommendationProfile(MAIN, "Main"), RecommendationProfile(ALT, "Alt")),
                    activeProfileId = MAIN,
                ),
            ),
            library = BackupLibrary(
                listOf(Codex(mainCodex, "Home", 1L), Codex(altCodex, "Fav", 2L)),
                emptyList(),
                emptyList(),
                emptyList(),
            ),
            statistics = LifetimeStatistics(
                appOpenCount = 7L,
                codexStatistics = mapOf(
                    mainCodex to CodexStatistics(browsingMs = 4L, name = "Home"),
                    "deleted-unprefixed" to CodexStatistics(browsingMs = 3L, name = "Deleted"),
                    altCodex to CodexStatistics(browsingMs = 9L, name = "Fav"),
                ),
                codexEntryCounts = mapOf(altCodex to 2L, "deleted-unprefixed" to 1L),
            ),
        )
        val remapped = legacy.forLegacyRestore("op1")
        val newMainId = remapped.settings.recommendationProfiles[0].profileId
        val newAltId = remapped.settings.recommendationProfiles[1].profileId
        val newMainCodex = remapped.library.codices[0].codexId
        val newAltCodex = remapped.library.codices[1].codexId
        val restored = requireNotNull(remapped.profileStatistics)
        assertEquals(null, remapped.statistics)
        assertEquals(7L, restored.getValue(newMainId).lifetime.appOpenCount)
        assertEquals(4L, restored.getValue(newMainId).lifetime.codexStatistics.getValue(newMainCodex).browsingMs)
        assertEquals(2, restored.getValue(newMainId).lifetime.codexStatistics.size)
        assertTrue(restored.getValue(newMainId).lifetime.codexStatistics.keys.all { ProfileLibraryIds.belongsTo(it, newMainId) })
        assertEquals(9L, restored.getValue(newAltId).lifetime.codexStatistics.getValue(newAltCodex).browsingMs)
        assertEquals(2L, restored.getValue(newAltId).lifetime.codexEntryCounts.getValue(newAltCodex))
        assertEquals(restored, codec.decode(codec.encode(remapped)).profileStatistics)
    }

    @Test fun `v5 legacy backup without profile-main remaps legacy codices and keeps app-wide statistics on the first profile`() = runTest {
        val importedMain = "restored-old-0"
        val backup = ProfileBackup(
            createdAtEpochMs = 1L,
            settings = RepositoryPolicies.normalizeSettings(
                AppSettings(recommendationProfiles = listOf(RecommendationProfile(importedMain, "Main")), activeProfileId = importedMain),
            ),
            library = BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList()),
            statistics = LifetimeStatistics(
                appOpenCount = 12L,
                totalForegroundMs = 5_000L,
                codexStatistics = mapOf(
                    ProfileLibraryIds.LIKES_PREFIX to CodexStatistics(browsingMs = 7L),
                    "legacy-orphan" to CodexStatistics(browsingMs = 3L),
                ),
            ),
        )

        val remapped = backup.forLegacyRestore("op-no-main")
        val targetId = remapped.settings.recommendationProfiles.single().profileId
        val restored = requireNotNull(remapped.profileStatistics).getValue(targetId)

        assertEquals(12L, restored.lifetime.appOpenCount)
        assertEquals(5_000L, restored.lifetime.totalForegroundMs)
        assertEquals(7L, restored.lifetime.codexStatistics.getValue(ProfileLibraryIds.likes(targetId)).browsingMs)
        assertEquals(remapped.profileStatistics, codec.decode(codec.encode(remapped)).profileStatistics)

        val direct = InMemoryStatisticsRepository()
        direct.mergeRestoredLegacy(requireNotNull(backup.statistics), linkedSetOf(importedMain))
        val directSnapshot = direct.observeAllProfiles().first().getValue(importedMain)
        assertEquals(7L, directSnapshot.lifetime.codexStatistics.getValue(ProfileLibraryIds.likes(importedMain)).browsingMs)
        assertEquals(
            mapOf(importedMain to directSnapshot),
            codec.decode(codec.encode(backup.copy(statistics = null, profileStatistics = mapOf(importedMain to directSnapshot)))).profileStatistics,
        )
    }

    @Test fun `v5 legacy backup with profile-main listed second still attributes app-wide counters to profile-main`() {
        val backup = ProfileBackup(
            createdAtEpochMs = 1L,
            settings = RepositoryPolicies.normalizeSettings(
                AppSettings(
                    recommendationProfiles = listOf(RecommendationProfile(ALT, "Alt"), RecommendationProfile(MAIN, "Main")),
                    activeProfileId = ALT,
                ),
            ),
            library = BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList()),
            statistics = LifetimeStatistics(appOpenCount = 9L, totalForegroundMs = 4_000L),
        )

        val remapped = backup.forLegacyRestore("op-reordered")
        val altId = remapped.settings.recommendationProfiles[0].profileId
        val mainId = remapped.settings.recommendationProfiles[1].profileId
        val restored = requireNotNull(remapped.profileStatistics)

        assertEquals(0L, restored[altId]?.lifetime?.appOpenCount ?: 0L)
        assertEquals(9L, restored.getValue(mainId).lifetime.appOpenCount)
        assertEquals(4_000L, restored.getValue(mainId).lifetime.totalForegroundMs)
    }

    private fun agedYear(profile: String, year: Int) = LifetimeStatistics(
        history = (0L until 365L).associate { day ->
            LocalDate.of(year, 1, 1).plusDays(day) to DailyActivity(2L, 3_600_000L, 1_800_000L, 900_000L, 600_000L, 200_000L, 100_000L, 120L, 6L)
        },
        codexStatistics = (0 until 20).associate { codex ->
            ProfileLibraryIds.codex(profile, "c$codex") to CodexStatistics(9_000_000L, 9_000_000L, (0 until 15).associate { post ->
                "PIXIV:$codex$post" to CodexPostStatistics("Post $post in codex $codex", 30L, 400_000L, 500_000L)
            }, "Codex $codex")
        },
        appOpenCount = 730L,
        watchedPostCount = 43_800L,
        watchedBySource = SOURCES.associateWith { 10_950L },
        watchedByTag = tags(YEARLY_WATCHED_TAGS_PER_SOURCE, "y$year"),
        searchCount = 2_190L,
        searchesBySource = SOURCES.associateWith { 547L },
        searchesByTag = SOURCES.flatMap { source -> (0 until 100).map { SearchedTagKey(source, SearchTerm("search_term_$it")) to 5L } }.toMap(),
        forYouSaveCount = 300L,
        postUrlCopyCount = 120L,
        codexEntryCounts = (0 until 20).associate { ProfileLibraryIds.codex(profile, "c$it") to 50L },
    )

    private fun tags(perSource: Int, salt: String): Map<StatisticsTagKey, Long> = SOURCES.flatMap { source ->
        (0 until perSource).map { StatisticsTagKey(source, "${salt}_character_tag_$it") to (perSource - it).toLong() }
    }.toMap()

    private fun activity(profile: String, appOpens: Long, year: Int) = LifetimeStatistics(
        history = mapOf(LocalDate.of(year, 5, 1) to DailyActivity(appOpenCount = appOpens)),
        appOpenCount = appOpens,
        codexStatistics = mapOf(ProfileLibraryIds.likes(profile) to CodexStatistics(browsingMs = appOpens, name = "Likes")),
        watchedByTag = mapOf(StatisticsTagKey(SourceKey.PIXIV, "cat") to appOpens),
    )

    private fun snapshot(profile: String, vararg years: Pair<Int, LifetimeStatistics>) =
        profileSnapshotFromYears(profile, years.toMap(), years.fold(LifetimeStatistics()) { tags, (_, year) -> StatisticsPolicies.sum(tags, year) })

    private fun backup(statistics: Map<String, ProfileStatisticsSnapshot>) = ProfileBackup(
        createdAtEpochMs = 1L,
        settings = RepositoryPolicies.normalizeSettings(
            AppSettings(recommendationProfiles = listOf(RecommendationProfile(MAIN, "Main"), RecommendationProfile(ALT, "Alt")), activeProfileId = MAIN),
        ),
        library = BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList()),
        profileStatistics = statistics,
    )

    private fun tree(backup: ProfileBackup): JsonObject = DurableJson.parseToJsonElement(codec.encode(backup).decodeToString()).jsonObject

    private companion object {
        const val MAIN = DEFAULT_MAIN_PROFILE_ID
        const val ALT = "alt"
        val SOURCES = listOf(SourceKey.PIXIV, SourceKey.GELBOORU, SourceKey.HITOMI, SourceKey.NHENTAI)
    }
}
