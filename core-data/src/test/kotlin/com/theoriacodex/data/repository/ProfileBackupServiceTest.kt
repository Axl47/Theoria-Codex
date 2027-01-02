package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.series.MAX_MEMO_LENGTH
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesStatus
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.CodexAutomaticTag
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.series.ExtensionRepo
import com.theoriacodex.domain.series.ExtensionRepos
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SearchTermGroup
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoVariant
import com.theoriacodex.domain.source.SiteAddress
import com.theoriacodex.domain.source.SiteAddressParse
import com.theoriacodex.domain.source.SiteProfile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProfileBackupServiceTest {
    @get:Rule val temporary = TemporaryFolder()
    private val codec = ProfileBackupCodec()

    @Test fun `developer copy selects the imported active profile and repeats without duplicate identities (ADR 0025)`() = runTest {
        val harness = harness()
        val bytes = codec.encode(backup())
        harness.service.restore(bytes, applyPreferences = true, selectImportedProfile = true)
        val first = harness.settings.observeSettings().first()
        assertEquals("profile-main", first.activeProfileId)
        harness.service.restore(bytes, applyPreferences = true, selectImportedProfile = true)
        assertEquals(first, harness.settings.observeSettings().first())
        assertEquals(1, harness.pins.observeSavedSearches().first().size)
    }

    @Test fun `restoring the same backup twice adds nothing the second time (ADR 0025)`() = runTest {
        val directory = temporary.newFolder()
        val settings = InMemorySettingsRepository()
        val pins = InMemorySavedSearchRepository()
        val service = ProfileBackupService(settings, FakeBackupStore(), pins,
            FileBackedReadingPositionRepository(directory), directory.resolve("restore.json"))
        val bytes = codec.encode(backup())

        service.restore(bytes)
        val afterFirst = settings.observeSettings().first()
        service.restore(bytes)

        assertEquals(afterFirst.recommendationProfiles, settings.observeSettings().first().recommendationProfiles)
        assertEquals(1, pins.observeSavedSearches().first().size)
    }

    @Test fun `a backup is written at the highest version any of its contents needs and restores them (ADR 0024)`() {
        val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), "/title/1")
        val series = listOf(BackupSeries(StoredSeries(Series(id, "Title")), emptyList()))
        val repos = listOf(ExtensionRepo("https://a.example/repo", "A", "aa11"), ExtensionRepo("https://b.example/repo", "B", "bb22"))
        val statistics = LifetimeStatistics(
            watchedByTag = mapOf(StatisticsTagKey(SourceKey.GELBOORU, "fern") to 9L),
            watchedTagFloors = mapOf(SourceKey.GELBOORU to 4L),
        )
        val floors = LifetimeStatistics(watchedTagFloors = mapOf(SourceKey.GELBOORU to 4L))
        val plain = backup()

        listOf(
            plain to 2,
            plain.copy(statistics = LifetimeStatistics()) to 2,
            plain.copy(extensionRepos = repos) to 4,
            plain.copy(statistics = statistics) to 5,
            plain.copy(extensionRepos = repos, library = plain.library.copy(series = series)) to 4,
            plain.copy(extensionRepos = repos, statistics = floors) to 5,
            plain.copy(statistics = floors, library = plain.library.copy(series = series)) to 5,
        ).forEachIndexed { index, (written, version) ->
            assertEquals("case $index", version, encodedTree(written)["version"]?.toString()?.toInt())
        }
        assertFalse("extensionRepos" in encodedTree(plain))
        assertEquals(emptyList<ExtensionRepo>(), codec.decode(codec.encode(plain)).extensionRepos)
        assertEquals(repos, codec.decode(codec.encode(plain.copy(extensionRepos = repos))).extensionRepos)
        assertEquals(statistics.watchedTagFloors, codec.decode(codec.encode(plain.copy(statistics = statistics))).statistics?.watchedTagFloors)
    }

    @Test fun `a follow's baseline posts survive a backup without raising its version, and an older backup restores none (ADR 0019, 0024)`() {
        val plain = backup()
        val follow = plain.settings.followedCreators.single()
            .copy(marks = NewPostMarks(listOf("1", "2"), listOf("3", "2", "1"), baselinePostIds = listOf("1")))
        val written = plain.copy(settings = plain.settings.copy(followedCreators = listOf(follow)))

        val restored = codec.decode(codec.encode(written)).settings.followedCreators.single()
        assertEquals(listOf("1"), restored.marks.baselinePostIds)
        assertEquals(follow.marks, restored.marks)
        assertEquals(encodedTree(plain)["version"], encodedTree(written)["version"])
        assertEquals(emptyList<String>(), codec.decode(codec.encode(plain)).settings.followedCreators.single().marks.baselinePostIds)
    }

    @Test fun `a chapter's place inside its page is backed up with its page without raising the version (ADR 0024, 0192)`() {
        val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), "/title/1")
        val inside = StoredSeriesEntry(SeriesEntry("/chapter/2", "Ch.2"), sourceOrder = 0, firstSeenAtEpochMs = 6L, position = 3, length = 20, pageFraction = PageFraction(3, 0.4f))
        val moved = StoredSeriesEntry(SeriesEntry("/chapter/1", "Ch.1"), sourceOrder = 1, firstSeenAtEpochMs = 4L, position = 5, length = 18, pageFraction = PageFraction(4, 0.7f))
        val plain = backup()
        fun withEntries(vararg entries: StoredSeriesEntry) = plain.copy(library = plain.library.copy(series = listOf(BackupSeries(StoredSeries(Series(id, "Title")), entries.toList()))))

        val restored = codec.decode(codec.encode(withEntries(inside, moved))).library.series.single().entries

        assertEquals("An advisory field never raises the version", 3, encodedTree(withEntries(inside))["version"]?.toString()?.toInt())
        assertEquals(0.4f, restored.single { it.entry.address == "/chapter/2" }.pageOffset)
        assertNull("An offset left on another page is not backed up", restored.single { it.entry.address == "/chapter/1" }.pageOffset)
    }

    @Test fun `each episode keeps its season through a backup, and an entry written without one restores with none (ADR 0256)`() {
        val id = SeriesId(SourceKey.parseOrThrow("custom_aniyomi_7"), "/a/1")
        val episodes = listOf("Season 2", "Season 1").mapIndexed { order, season ->
            StoredSeriesEntry(SeriesEntry("/s/$order\n/e/1", "Episode 1", 1f, season = season), sourceOrder = order, firstSeenAtEpochMs = 1L, position = 30)
        }
        val plain = backup()
        val seasonal = plain.copy(library = plain.library.copy(series = listOf(BackupSeries(StoredSeries(Series(id, "Show")), episodes))))

        assertEquals(episodes, codec.decode(codec.encode(seasonal)).library.series.single().entries)
        val written = DurableJson.encodeToJsonElement(BackupSeriesEntryRecord.serializer(), BackupSeriesEntryRecord.fromDomain(episodes.first())).jsonObject
        assertNull(DurableJson.decodeFromJsonElement(BackupSeriesEntryRecord.serializer(), JsonObject(written - "season")).toDomain().entry.season)
    }

    @Test fun `a chapter key this build does not know is ignored, as the previous release ignores pageOffset (ADR 0024)`() {
        val record = BackupSeriesEntryRecord.fromDomain(
            StoredSeriesEntry(SeriesEntry("/chapter/2", "Ch.2"), sourceOrder = 0, firstSeenAtEpochMs = 6L, position = 3, length = 20),
        )
        val written = DurableJson.encodeToJsonElement(BackupSeriesEntryRecord.serializer(), record).jsonObject
        val fromLaterBuild = JsonObject(written + ("readerHint" to JsonPrimitive("later build")))

        assertEquals(record, DurableJson.decodeFromJsonElement(BackupSeriesEntryRecord.serializer(), fromLaterBuild))
    }

    @Test fun `exporting writes the device's repos, previewing names the new ones, and restoring stores them`() = runTest {
        val held = listOf(ExtensionRepo("https://present.example/repo", "Present", "aa11"))
        val source = object : ExtensionRepos by RecordingRepos(refuse = "", added = "") {
            override suspend fun repos() = held
        }
        val directory = temporary.newFolder()
        val exporting = ProfileBackupService(InMemorySettingsRepository(), FakeBackupStore(), InMemorySavedSearchRepository(),
            FileBackedReadingPositionRepository(directory), directory.resolve("restore.json"), extensionRepos = source)
        val exported = codec.decode(exporting.export())
        assertEquals(held, exported.extensionRepos)
        val bytes = codec.encode(exported.copy(extensionRepos = held + listOf(
            ExtensionRepo("https://new.example/repo", "New", "bb22"),
            ExtensionRepo("https://unnamed.example/repo", "https://unnamed.example/repo", "dd44"),
            ExtensionRepo("https://bad.example/repo", "Bad", "cc33"),
        )))

        val repos = RecordingRepos(refuse = "https://bad.example/repo", added = "https://present.example/repo")
        val restoreDirectory = temporary.newFolder()
        val restoring = ProfileBackupService(InMemorySettingsRepository(), FakeBackupStore(), InMemorySavedSearchRepository(),
            FileBackedReadingPositionRepository(restoreDirectory), restoreDirectory.resolve("restore.json"), extensionRepos = repos)
        val preview = (restoring.preview(bytes) as BackupPreview.Profiles).preview
        assertEquals(listOf("New", "https://unnamed.example/repo", "Bad"), preview.newRepos)
        val result = restoring.restore(bytes)

        assertEquals(listOf("https://new.example/repo", "https://unnamed.example/repo", "https://bad.example/repo"), repos.given.drop(1).map { it.url })
        assertEquals(2, result.reposAdded)
        assertEquals(mapOf("https://bad.example/repo" to "Names no signing key"), result.repoProblems)
    }

    @Test fun `startup recovery of an interrupted restore stores the backup's repos`() = runTest {
        var fail = true
        val base = harness()
        val store = object : ProfileBackupStore by base.store {
            override suspend fun merge(library: BackupLibrary): Int {
                if (fail) error("Simulated storage failure")
                return base.store.merge(library)
            }
        }
        val repos = RecordingRepos(refuse = "", added = "https://present.example/repo")
        val service = ProfileBackupService(base.settings, store, base.pins, base.positions, base.journal, extensionRepos = repos)
        val bytes = codec.encode(backup().copy(extensionRepos = listOf(ExtensionRepo("https://new.example/repo", "New", "bb22"))))

        assertTrue(runCatching { service.restore(bytes) }.exceptionOrNull() is ProfileRestorePendingException)
        assertEquals(listOf("https://present.example/repo"), repos.repos().map { it.url })
        fail = false
        assertTrue(service.recoverPendingRestore())

        assertEquals(listOf("https://present.example/repo", "https://new.example/repo"), repos.repos().map { it.url })
        assertFalse(base.journal.exists())
    }

    @Test fun `portable round trip preserves profile libraries rules settings and exact search replay`() {
        val backup = backup()
        val bytes = codec.encode(backup)
        val restored = codec.decode(bytes)
        assertEquals(backup, restored)
        assertEquals(listOf("Main", "Alt"), restored.preview().profileNames)
        assertEquals(1, restored.preview().collectionCount)
        assertEquals(1, restored.preview().savedPostCount)
        assertEquals(1, restored.preview().likeCount)
        assertEquals(1, restored.preview().followedCreatorCount)
        assertEquals(2, restored.preview().recentCount)
        assertEquals(1, restored.preview().savedSearchCount)
    }

    @Test fun `export strips device paths signed URLs and transient settings (ADR 0023)`() {
        val backup = backup()
        val localPost = backup.library.posts.single().copy(
            preview = ImageRef("https://example.test/p?token=secret", "/private/photo", "image/jpeg"),
            full = ImageRef("https://user:secret@example.test/full", "/private/full", "image/jpeg"),
            media = listOf(ImageRef("file:///private/photo", "/private/photo", "image/jpeg")),
            pageUrl = "https://example.test/page?auth=secret",
        )
        val source = backup.copy(library = backup.library.copy(posts = listOf(localPost)))
        val bytes = codec.encode(source)
        val json = bytes.toString(Charsets.UTF_8)
        assertFalse(json.contains("secret"))
        assertFalse(json.contains("/private/"))
        val restored = codec.decode(bytes)
        assertNull(restored.library.posts.single().preview.url)
        assertNull(restored.library.posts.single().full)
        assertNull(restored.library.posts.single().media.single().localPath)
    }

    @Test fun `restore merges into matching profiles and preserves current preferences and content (ADR 0025)`() = runTest {
        val harness = harness()
        val existing = harness.settings.observeSettings().first()
        harness.settings.updateSettings {
            it.copy(favoriteTagsByProfile = mapOf("profile-main" to listOf(FavoriteTagEntry(SourceKey.PIXIV, "mine"))))
        }
        harness.pins.save("Existing", search())
        val result = harness.service.restore(codec.encode(backup()))
        val settings = harness.settings.observeSettings().first()
        assertEquals(0, result.profilesAdded)
        assertEquals(1, result.collectionsAdded)
        assertEquals(existing.activeProfileId, settings.activeProfileId)
        assertEquals(existing.cache, settings.cache)
        assertEquals(existing.recommendationProfiles, settings.recommendationProfiles)
        val imported = harness.store.library
        assertEquals("legacy-codex", imported.codices.single().codexId)
        assertEquals("profile-main", imported.likes.single().profileId)
        assertEquals(listOf("mine", "cat"), settings.favoriteTagsByProfile.getValue("profile-main").map { it.tags.single() })
        assertEquals(2, harness.pins.observeSavedSearches().first().size)
        assertEquals(4, harness.positions.snapshot().single().mediaNumber)
        assertFalse(harness.journal.exists())
    }

    @Test fun `a profile this device lacks comes back under its own name`() = runTest {
        val harness = harness()
        val extra = RecommendationProfile("profile-extra", "Extra")
        val withExtra = backup().let { it.copy(settings = it.settings.copy(
            recommendationProfiles = it.settings.recommendationProfiles + extra,
        )) }
        val result = harness.service.restore(codec.encode(withExtra))
        assertEquals(1, result.profilesAdded)
        assertTrue(extra in harness.settings.observeSettings().first().recommendationProfiles)
    }

    @Test fun `a profile deleted this session is usable again once restored, and others stay retired (ADR 0025, 0026)`() = runTest {
        val directory = temporary.newFolder()
        val guard = ProfileLibraryWriteGuard().apply {
            retire("profile-alt")
            retire("profile-gone")
        }
        val service = ProfileBackupService(InMemorySettingsRepository(), FakeBackupStore(), InMemorySavedSearchRepository(),
            FileBackedReadingPositionRepository(directory), directory.resolve("restore.json"), writeGuard = guard)

        service.restore(codec.encode(backup()))

        assertFalse(guard.isRetired("profile-alt"))
        assertTrue(guard.isRetired("profile-gone"))
    }

    @Test fun `statistics travel per profile and year and restoring them twice changes nothing (ADR 0030)`() = runTest {
        val directory = temporary.newFolder()
        val settings = InMemorySettingsRepository()
        val source = InMemoryStatisticsRepository()
        source.recordAppOpen(DEFAULT_MAIN_PROFILE_ID)
        source.recordWatchedPost(DEFAULT_MAIN_PROFILE_ID, SourceKey.PIXIV, setOf("cat"))
        source.recordAppOpen("profile-unlisted")
        val service = ProfileBackupService(settings, FakeBackupStore(), InMemorySavedSearchRepository(),
            FileBackedReadingPositionRepository(directory), directory.resolve("restore.json"), source)

        val exported = service.export(includeRecents = true)
        assertEquals(setOf(DEFAULT_MAIN_PROFILE_ID), codec.decode(exported).profileStatistics?.keys)
        assertNull(codec.decode(exported).statistics)
        val withoutRecents = codec.decode(service.export(includeRecents = false))
        assertNull(withoutRecents.statistics ?: withoutRecents.profileStatistics)

        val target = InMemoryStatisticsRepository()
        target.recordAppOpen(DEFAULT_MAIN_PROFILE_ID)
        target.recordAppOpen(DEFAULT_MAIN_PROFILE_ID)
        val restoring = ProfileBackupService(settings, FakeBackupStore(), InMemorySavedSearchRepository(),
            FileBackedReadingPositionRepository(temporary.newFolder()), directory.resolve("target.json"), target)
        restoring.restore(exported)
        val first = target.observeLifetime(DEFAULT_MAIN_PROFILE_ID).first()
        assertEquals(2L, first.activity.appOpenCount)
        assertEquals(1L, first.activity.watchedPostCount)
        assertEquals(1L, first.watchedByTag[StatisticsTagKey(SourceKey.PIXIV, "cat")])
        restoring.restore(exported)
        assertEquals(first, target.observeLifetime(DEFAULT_MAIN_PROFILE_ID).first())
    }

    @Test fun `canonical booru post links survive while arbitrary credential queries do not (ADR 0023)`() {
        val original = backup().library.posts.single()
        listOf(SourceKey.GELBOORU to "gelbooru.com", SourceKey.RULE34XXX to "rule34.xxx").forEach { (source, host) ->
            val restored = portablePostSnapshot(original.copy(id = PostId(source, "42"),
                pageUrl = "https://$host/index.php?page=post&s=view&id=42&api_key=secret"))
            assertEquals("https://$host/index.php?page=post&s=view&id=42", restored.pageUrl)
        }
        assertNull(portablePostSnapshot(original.copy(pageUrl = "https://example.test/post?token=secret")).pageUrl)
        assertEquals("https://gelbooru.com/index.php?page=account&s=profile&id=3", portableBackupCreator(
            CreatorProfile(SourceKey.GELBOORU, "Artist", "3", profileUrl = "https://gelbooru.com/index.php?page=account&s=profile&id=3&api_key=secret"),
        ).profileUrl)
    }

    @Test fun `failure after database commit resumes idempotently from durable journal (ADR 0025)`() = runTest {
        val realSettings = InMemorySettingsRepository()
        var fail = true
        val settings = object : SettingsRepository by realSettings {
            override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
                if (fail) error("Simulated storage failure")
                realSettings.updateSettings(transform)
            }
        }
        val harness = harness(settings)
        val bytes = codec.encode(backup())
        assertTrue(runCatching { harness.service.restore(bytes) }.exceptionOrNull() is ProfileRestorePendingException)
        assertTrue(harness.journal.isFile)
        assertEquals(2, settings.observeSettings().first().recommendationProfiles.size)
        assertEquals(1, harness.store.library.codices.size)
        fail = false
        val restarted = ProfileBackupService(settings, harness.store, harness.pins, harness.positions, harness.journal)
        assertTrue(restarted.recoverPendingRestore())
        assertFalse(restarted.recoverPendingRestore())
        assertEquals(1, harness.store.library.codices.size)
        assertEquals(1, harness.pins.observeSavedSearches().first().size)
        assertEquals(backup().settings.favoriteTagsByProfile, settings.observeSettings().first().favoriteTagsByProfile)
    }

    @Test fun `a journal from before identity merges is refused and kept without changing anything (ADR 0025)`() = runTest {
        val harness = harness()
        val journal = JsonObject(
            mapOf(
                "operationId" to JsonPrimitive("legacy"),
                "applyPreferences" to JsonPrimitive(false),
                "backup" to encodedTree(backup()),
            ),
        ).toString()
        harness.journal.writeText(journal)
        val profiles = harness.settings.observeSettings().first().recommendationProfiles

        assertTrue(runCatching { harness.service.recoverPendingRestore() }.isFailure)
        assertTrue(runCatching { harness.service.restore(codec.encode(backup())) }.isFailure)

        assertEquals(journal, harness.journal.readText())
        assertEquals(profiles, harness.settings.observeSettings().first().recommendationProfiles)
        assertTrue(harness.store.library.codices.isEmpty())
        assertTrue(harness.pins.observeSavedSearches().first().isEmpty())
    }

    @Test fun `a backup whose For You pins convert to fit the limit restores, and restores again (ADR 0024, 0025)`() = runTest {
        val harness = harness()
        val ordinary = List(MAX_SAVED_SEARCHES - 2) { SavedSearchEntry("pin-$it", "Pin $it", search().copy(queryHash = "hash-$it"), 5L) }
        val mix = forYouPin("mix", listOf(SourceKey.PIXIV, SourceKey.GELBOORU, SourceKey.DANBOORU).associateWith { listOf("cat") })
        val tagless = forYouPin("tagless", mapOf(SourceKey.PIXIV to listOf(" ")))
        val bytes = codec.encode(backup().copy(savedSearches = ordinary + mix + tagless))

        harness.service.restore(bytes)
        val restored = harness.pins.observeSavedSearches().first()
        assertEquals(MAX_SAVED_SEARCHES, restored.size)
        assertFalse(restored.any { it.id == "tagless" })

        harness.service.restore(bytes)
        assertEquals(restored, harness.pins.observeSavedSearches().first())
    }

    @Test fun `invalid backup and capacity overflow fail before any durable restore mutation (ADR 0025)`() = runTest {
        val harness = harness()
        val tree = encodedTree(backup())
        val library = tree.getValue("library").jsonObject
        val posts = JsonArray(library.getValue("posts").jsonArray.drop(1))
        val corrupt = JsonObject(tree + ("library" to JsonObject(library + ("posts" to posts))))
        assertTrue(runCatching { harness.service.restore(corrupt.toString().toByteArray()) }.isFailure)
        assertFalse(harness.journal.exists())
        assertEquals(0, harness.store.merges)
        repeat(MAX_SAVED_SEARCHES) { harness.pins.save("Pin $it", search().let { base -> base.copy(query = base.query.withIncludeTermsAsRequired(listOf(SearchTerm("pin-$it")))) }) }
        assertTrue(runCatching { harness.service.restore(codec.encode(backup())) }.isFailure)
        assertFalse(harness.journal.exists())
        assertEquals(0, harness.store.merges)
    }

    @Test fun `series round trip as version 3 and a backup without them is written and read as before (ADR 0024)`() {
        val plain = backup()
        val written = codec.encode(plain).toString(Charsets.UTF_8)
        assertTrue(written.contains("\"version\":2") && !written.contains("\"series\""))
        assertEquals(emptyList<BackupSeries>(), codec.decode(written.toByteArray()).library.series)

        val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), "/title/1")
        val series = BackupSeries(
            StoredSeries(
                Series(id, "Title", "https://example.test/cover.jpg", "Author", listOf("Drama"), "en", "Synopsis", SeriesStatus.ONGOING, """{"slug":"t"}"""),
                followed = true, readingMode = GalleryReadingMode.VERTICAL, lastOpenedEntry = "/chapter/2",
            ),
            listOf(
                StoredSeriesEntry(SeriesEntry("/chapter/2", "Ch.2", 2f, "Group", 5L, """{"id":2}"""), sourceOrder = 0, firstSeenAtEpochMs = 6L, position = 3, length = 20),
                StoredSeriesEntry(SeriesEntry("/chapter/1", "Ch.1"), sourceOrder = 1, firstSeenAtEpochMs = 4L, read = true, position = 18, length = 18),
                StoredSeriesEntry(SeriesEntry("/chapter/0", "Dropped"), sourceOrder = -1, firstSeenAtEpochMs = 4L),
            ),
        )
        val withSeries = plain.copy(library = plain.library.copy(series = listOf(series)))
        val encoded = codec.encode(withSeries)
        assertTrue(encoded.toString(Charsets.UTF_8).contains("\"version\":3"))
        assertTrue(encoded.toString(Charsets.UTF_8).contains("\"coverUrl\":\"https://example.test/cover.jpg\""))
        assertEquals(listOf(series), codec.decode(encoded).library.series)
        assertFalse(encoded.toString(Charsets.UTF_8).contains("lastCheckedAt"))
        val withCheckTime = encoded.toString(Charsets.UTF_8).replace(""""followed":true""", """"followed":true,"lastCheckedAt":9""")
        assertTrue(withCheckTime.contains("lastCheckedAt"))
        assertEquals(listOf(series), codec.decode(withCheckTime.toByteArray()).library.series)
        val withMemo = encoded.toString(Charsets.UTF_8)
        val emptyMemo = withMemo.replace(""""memo":"{\"slug\":\"t\"}"""", """"memo":"{}"""")
        assertTrue(emptyMemo != withMemo)
        assertEquals(null, codec.decode(emptyMemo.toByteArray()).library.series.single().series.series.memo)
        val longMemo = withMemo.replace(""""memo":"{\"slug\":\"t\"}"""", """"memo":"{\"slug\":\"${"t".repeat(MAX_MEMO_LENGTH)}\"}"""")
        assertTrue(longMemo != withMemo)
        assertEquals(null, codec.decode(longMemo.toByteArray()).library.series.single().series.series.memo)
        assertFalse(encoded.toString(Charsets.UTF_8).contains("trustedExtensions"))
        val twice = withSeries.copy(library = withSeries.library.copy(series = listOf(series, series)))
        assertTrue(runCatching { codec.encode(twice) }.isFailure)
    }

    @Test fun `a series' check time is not carried by a backup, so a restored series is due (ADR 0015)`() {
        val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), "/title/1")
        val checked = BackupSeries(StoredSeries(Series(id, "Title"), followed = true, followedAtEpochMs = 123_456L, checkedAtEpochMs = 987_654_321L, attemptedAtEpochMs = 876_543_210L), emptyList())
        val plain = backup()

        val encoded = codec.encode(plain.copy(library = plain.library.copy(series = listOf(checked))))

        assertFalse(encoded.toString(Charsets.UTF_8).let { it.contains("987654321") || it.contains("876543210") })
        val restored = codec.decode(encoded).library.series.single().series
        assertEquals(Triple(123_456L, null, null), Triple(restored.followedAtEpochMs, restored.checkedAtEpochMs, restored.attemptedAtEpochMs))
    }

    @Test fun `a series' choice to download new chapters round trips and older backups restore with it off`() {
        val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), "/title/1")
        val series = BackupSeries(StoredSeries(Series(id, "Title"), followed = true, downloadNewChapters = true), emptyList())
        val encoded = codec.encode(backup().let { it.copy(library = it.library.copy(series = listOf(series))) }).toString(Charsets.UTF_8)

        assertEquals(listOf(series), codec.decode(encoded.toByteArray()).library.series)
        val older = encoded.replace("\"downloadNewChapters\":true,", "")
        assertTrue(older != encoded)
        assertFalse(codec.decode(older.toByteArray()).library.series.single().series.downloadNewChapters)
    }

    @Test fun `a backup the app writes is one it restores even for a series over the chapter limit (ADR 0024)`() {
        val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), "/title/1")
        fun entry(index: Int, order: Int, read: Boolean = false) =
            StoredSeriesEntry(SeriesEntry("/chapter/$index", "Ch.$index"), sourceOrder = order, firstSeenAtEpochMs = 1L, read = read)
        val entries = listOf(entry(-3, order = -1), entry(-2, order = -1), entry(-1, order = -1, read = true)) +
            List(MAX_BACKUP_SERIES_ENTRIES - 1) { entry(it, order = it) }
        val stored = StoredSeries(Series(id, "Title"), lastOpenedEntry = "/chapter/-3")
        val huge = backup().let { it.copy(library = it.library.copy(series = listOf(BackupSeries(stored, entries)))) }
        val restored = codec.decode(codec.encode(huge)).library.series.single().entries.map { it.entry.address }
        assertEquals(MAX_BACKUP_SERIES_ENTRIES, restored.size)
        assertEquals(listOf("/chapter/-3", "/chapter/-1", "/chapter/0"), restored.take(3))
        assertTrue("/chapter/-2" !in restored && "/chapter/${MAX_BACKUP_SERIES_ENTRIES - 2}" !in restored)
        val shuffled = huge.copy(library = huge.library.copy(series = listOf(BackupSeries(stored, entries.reversed()))))
        assertEquals(restored, codec.decode(codec.encode(shuffled)).library.series.single().entries.map { it.entry.address })

        val odd = backup().let { plain ->
            plain.copy(library = plain.library.copy(series = listOf(
                BackupSeries(StoredSeries(Series(id, " ")), listOf(entry(1, 0), entry(2, 1).let { it.copy(entry = it.entry.copy(address = "")) })),
                BackupSeries(StoredSeries(Series(SeriesId(id.source, ""), "No address")), emptyList()),
            )))
        }
        val written = codec.decode(codec.encode(odd)).library.series.single()
        assertEquals("/title/1" to listOf("/chapter/1"), written.series.series.title to written.entries.map { it.entry.address })
        val blankTitle = codec.encode(odd).toString(Charsets.UTF_8).replace("\"title\":\"/title/1\"", "\"title\":\" \"")
        assertTrue(blankTitle.contains("\"title\":\" \"") && runCatching { codec.decode(blankTitle.toByteArray()) }.isFailure)
    }

    @Test fun `decoding refuses a repo, site or series list one past its limit, and takes each at it (ADR 0024)`() {
        val source = SourceKey.parseOrThrow("custom_mihon_7")
        val full = backup().let { plain ->
            plain.copy(
                extensionRepos = List(256) { ExtensionRepo("https://r$it.example/repo", "R$it", "aa11") },
                library = plain.library.copy(series = List(10_000) { BackupSeries(StoredSeries(Series(SeriesId(source, "/t/$it"), "T$it")), emptyList()) }),
                customSources = List(256) {
                    val address = (SiteAddress.parse("s$it.example") as SiteAddressParse.Valid).address
                    SiteProfile(address.derivedSourceId, address, "S$it", "GELBOORU_02", addedAtEpochMs = 1L)
                },
            )
        }
        val decoded = codec.decode(codec.encode(full))
        assertEquals(listOf(256, 10_000, 256), listOf(decoded.extensionRepos.size, decoded.library.series.size, decoded.customSources.size))

        val root = DurableJson.parseToJsonElement(codec.encode(backup()).toString(Charsets.UTF_8)).jsonObject
        val library = root.getValue("library").jsonObject
        fun filled(count: Int) = JsonArray(List(count) { JsonObject(emptyMap()) })
        val overfull = mapOf(
            "extensionRepos" to JsonObject(root + ("extensionRepos" to filled(257))),
            "customSources" to JsonObject(root + ("customSources" to filled(257))),
            "series" to JsonObject(root + ("library" to JsonObject(library + ("series" to filled(10_001))))),
        )

        overfull.forEach { (list, document) ->
            assertEquals("Invalid backup list: $list", runCatching { codec.decode(document.toString().toByteArray()) }.exceptionOrNull()?.message)
        }
    }

    @Test fun `a series' shared-first-page flag is never backed up (ADR 0024)`() {
        val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), "/title/1")
        val series = BackupSeries(StoredSeries(Series(id, "Title"), chaptersShareFirstPage = true), emptyList())

        val encoded = codec.encode(backup().let { it.copy(library = it.library.copy(series = listOf(series))) })

        assertFalse(encoded.toString(Charsets.UTF_8).contains("chaptersShareFirstPage"))
        assertFalse(codec.decode(encoded).library.series.single().series.chaptersShareFirstPage)
    }

    @Test fun `rows of the retired For You history section are dropped on import (ADR 0024)`() {
        val plain = codec.encode(backup())
        val root = DurableJson.parseToJsonElement(plain.toString(Charsets.UTF_8)).jsonObject
        val library = root.getValue("library").jsonObject
        fun inSection(section: String): JsonObject {
            fun JsonArray.withRowIn() = JsonArray(this + JsonObject(single().jsonObject + ("section" to JsonPrimitive(section))))
            return JsonObject(root + mapOf(
                "readingPositions" to root.getValue("readingPositions").jsonArray.withRowIn(),
                "library" to JsonObject(library + ("watched" to library.getValue("watched").jsonArray.withRowIn())),
            ))
        }

        val restored = codec.decode(inSection("FYP").toString().toByteArray())

        assertEquals(codec.decode(plain).readingPositions, restored.readingPositions)
        assertEquals(codec.decode(plain).library.watched, restored.library.watched)
        assertTrue(runCatching { codec.decode(inSection("FUTURE").toString().toByteArray()) }.isFailure)
    }

    @Test fun `invalid versions malformed bytes unknown sources and deeply nested input are rejected`() {
        val invalid = listOf(
            byteArrayOf(0xc3.toByte(), 0x28),
            "{}".toByteArray(),
            ("[".repeat(65) + "]".repeat(65)).toByteArray(),
            codec.encode(backup()).toString(Charsets.UTF_8).replace("\"version\":2", "\"version\":11").toByteArray(),
            codec.encode(backup()).toString(Charsets.UTF_8).replace("\"PIXIV\"", "\"UNKNOWN\"").toByteArray(),
        )
        invalid.forEach { assertTrue(runCatching { codec.decode(it) }.isFailure) }
    }

    @Test fun `backups round trip video posts with variants and custom sources`() {
        val address = (SiteAddress.parse("safebooru.org") as SiteAddressParse.Valid).address
        val site = SiteProfile(address.derivedSourceId, address, "Safe & 'sound'", "GELBOORU_02", addedAtEpochMs = 1L)
        val post = Post(
            id = PostId(SourceKey.IWARA, "backup-contract"),
            preview = ImageRef("https://example.test/preview.mp4", null, "video/mp4", isAnimated = true),
            full = ImageRef(
                "https://example.test/full.mp4",
                null,
                "video/mp4",
                videoVariants = listOf(VideoVariant("https://example.test/480.mp4", height = 480, mime = "video/mp4")),
            ),
            pageUrl = "https://example.test/backup-contract",
            width = 1920,
            height = 1080,
            canonicalTags = listOf("a&b"),
            rawTags = listOf("a&b"),
            authorName = null,
            createdAtEpochMs = 1L,
            isVideo = true,
        )
        val backup = ProfileBackup(
            createdAtEpochMs = 1L,
            settings = AppSettings(oldSearchBar = true),
            library = BackupLibrary(emptyList(), emptyList(), listOf(post), emptyList()),
            statistics = LifetimeStatistics(activity = DailyActivity(watchedPostCount = 2L)),
            customSources = listOf(site),
        )

        val bytes = codec.encode(backup)
        val restored = codec.decode(bytes)
        assertEquals(post, restored.library.posts.single())
        assertEquals(true, restored.settings.oldSearchBar)
        assertEquals(2L, restored.statistics?.activity?.watchedPostCount)
        assertEquals(listOf(site), restored.customSources)
    }

    @Test fun `export can exclude history while retaining saved searches and checks stable settings`() = runTest {
        val harness = harness()
        harness.settings.updateSettings { backup().settings }
        harness.store.library = backup().library
        harness.pins.merge(backup().savedSearches)
        harness.positions.merge(backup().readingPositions)
        val exported = codec.decode(harness.service.export(includeRecents = false))
        assertTrue(exported.library.watched.isEmpty())
        assertTrue(exported.library.searches.isEmpty())
        assertTrue(exported.readingPositions.isEmpty())
        assertEquals(1, exported.savedSearches.size)
        assertEquals(1, (harness.service.preview(codec.encode(exported)) as BackupPreview.Profiles).preview.savedPostCount)
    }

    private fun encodedTree(backup: ProfileBackup): JsonObject =
        Json.parseToJsonElement(codec.encode(backup).toString(Charsets.UTF_8)).jsonObject

    private fun harness(settings: SettingsRepository = InMemorySettingsRepository()): Harness {
        val directory = temporary.newFolder()
        val store = FakeBackupStore()
        val pins = InMemorySavedSearchRepository()
        val positions = FileBackedReadingPositionRepository(directory)
        val journal = directory.resolve("restore.json")
        return Harness(settings, store, pins, positions, journal,
            ProfileBackupService(settings, store, pins, positions, journal, clock = { 100L }))
    }
}

private data class Harness(
    val settings: SettingsRepository,
    val store: FakeBackupStore,
    val pins: SavedSearchRepository,
    val positions: ReadingPositionRepository,
    val journal: java.io.File,
    val service: ProfileBackupService,
)

internal class FakeBackupStore : ProfileBackupStore {
    var library = BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList())
    var merges = 0
    override suspend fun snapshot(includeRecents: Boolean): BackupLibrary =
        if (includeRecents) library else library.copy(watched = emptyList(), searches = emptyList())
    override suspend fun merge(library: BackupLibrary): Int {
        merges += 1
        val added = library.codices.count { codex -> this.library.codices.none { it.codexId == codex.codexId } }
        this.library = library
        return added
    }
}

internal fun backup(): ProfileBackup {
    val post = Post(PostId(SourceKey.PIXIV, "42"), ImageRef("https://example.test/preview.jpg", null, "image/jpeg"),
        null, pageUrl = "https://example.test/artworks/42", width = 100, height = 100, canonicalTags = listOf("cat"),
        rawTags = listOf("cat"), authorName = "Artist", createdAtEpochMs = 1L, mediaCount = 5)
    val codex = Codex("legacy-codex", "Favorites", 2L,
        listOf(CodexAutomaticTag(SourceKey.PIXIV, "cat"), CodexAutomaticTag(SourceKey.PIXIV, "dog")))
    val settings = AppSettings(
        oldSearchBar = true,
        seriesUpdateInterval = SeriesUpdateInterval.HOURS_6,
        checkUpdatesOnWifiOnly = true,
        seriesDeleteAfterReading = true,
        codexLibrarySort = CodexLibrarySort.NEWEST,
        cache = CacheSettings(cacheFullImageOnSave = true),
        favoriteTagsByProfile = mapOf("profile-main" to listOf(FavoriteTagEntry(SourceKey.PIXIV, "cat"))),
        forYouBlacklistByProfile = mapOf("profile-main" to listOf(ForYouBlacklistEntry(SourceKey.PIXIV, listOf("hidden")))),
        followedCreators = listOf(FollowedCreator(CreatorProfile(SourceKey.PIXIV, "Artist", "3", uploadsQuery = "user:3"), "follow")),
    )
    return ProfileBackup(100L, RepositoryPolicies.normalizeSettings(settings),
        BackupLibrary(listOf(codex), listOf(CodexItem(codex.codexId, post.id, 3L)), listOf(post),
            listOf(LikedPost("profile-main", post.id, 3L, listOf("cat"))),
            listOf(RecentPostEntry(post, 4L, ViewerStreamSource.SEARCH, "search", maxViewedMediaNumber = 5)),
            listOf(search())),
        listOf(SavedSearchEntry("pin", "Cats or dogs", search(), 5L)),
        listOf(ReadingPosition(post.id, RecentPostSection.WATCHED, 4, 6L)),
    )
}

private fun forYouPin(id: String, tags: Map<SourceKey, List<String>>) = SavedSearchEntry(
    id, id,
    RecentSearchEntry(
        Query(QueryMode.Unified, tags.values.flatten().filter(String::isNotBlank), emptyList(), SortMode.TOP, null),
        "for_you:$id", 5L, kind = RecentSearchKind.UNIFIED, sources = tags.keys.toList(), sourceTags = tags,
    ),
    5L,
)

private fun search(): RecentSearchEntry {
    val terms = listOf(SearchTerm("cat"), SearchTerm("dog"))
    val query = Query(QueryMode.Source(SourceKey.PIXIV), terms, emptyList(), SortMode.NEWEST, null,
        listOf(SearchTermGroup(terms)))
    return RecentSearchEntry(query, "search", 5L)
}
