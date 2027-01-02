package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.withoutRetiredKeys
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.CodexAutomaticTag
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SearchTermGroup
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.fail
import org.junit.Test

class SourceIdentityGoldenTest {
    @Test
    fun `default settings file keeps its persisted bytes (ADR 0034)`() {
        assertGolden("settings-default.json", encodeSettingsFile(AppSettings()))
    }

    @Test
    fun `multi-source settings file keeps its persisted bytes (ADR 0034)`() {
        assertGolden("settings-multi-source.json", encodeSettingsFile(multiSourceSettings()))
    }

    @Test
    fun `multi-source backup keeps its encoded bytes (ADR 0034)`() {
        assertGolden("backup-multi-source.json", ProfileBackupCodec().encode(multiSourceBackup()).toString(Charsets.UTF_8))
    }

    private fun encodeSettingsFile(settings: AppSettings): String =
        DurableJson.encodeToString(SettingsDataStoreFile.serializer(), SettingsDataStoreFile.fromDomain(settings))

    private fun assertGolden(name: String, actual: String) {
        val expected = javaClass.classLoader.getResource("golden/source-identity/$name")?.readText()?.let { golden ->
            val stored = DurableJson.parseToJsonElement(golden).jsonObject
            assertEquals("$name is not the bytes its tree encodes to", golden, DurableJson.encodeToString(JsonElement.serializer(), stored))
            val current = stored.withoutRetiredKeys()
            assertNotEquals("$name lacks its retired keys", stored, current)
            DurableJson.encodeToString(JsonElement.serializer(), current)
        }
        if (expected != actual) {
            val written = File("build/golden-actual/source-identity/$name").apply {
                parentFile.mkdirs()
                writeText(actual)
            }
            fail("Golden $name ${if (expected == null) "is missing" else "differs"}; actual output: ${written.absolutePath}")
        }
    }
}

private val pixivCreator = CreatorProfile(SourceKey.PIXIV, "Artist", "3", "https://www.pixiv.net/users/3", "user:3")
private val gelbooruCreator = CreatorProfile(SourceKey.GELBOORU, "uploader", "uploader", null, "user:uploader")

private val pixivPost = Post(
    PostId(SourceKey.PIXIV, "42"), ImageRef("https://example.test/p/42.jpg", null, "image/jpeg"), null,
    pageUrl = "https://www.pixiv.net/artworks/42", width = 100, height = 120, canonicalTags = listOf("cat"),
    rawTags = listOf("cat"), authorName = "Artist", createdAtEpochMs = 1L, creatorProfile = pixivCreator, mediaCount = 2,
)
private val gelbooruPost = Post(
    PostId(SourceKey.GELBOORU, "100"), ImageRef("https://example.test/g/100.jpg", null, "image/jpeg"),
    ImageRef("https://example.test/g/100-full.png", null, "image/png"),
    pageUrl = "https://gelbooru.com/index.php?page=post&s=view&id=100", width = 800, height = 600,
    canonicalTags = listOf("cat_ears", "blue_sky"), rawTags = listOf("cat_ears", "blue_sky"), authorName = "uploader",
    createdAtEpochMs = 2L, creatorProfiles = listOf(gelbooruCreator),
)
private val danbooruPost = Post(
    PostId(SourceKey.DANBOORU, "7"), ImageRef("https://example.test/d/7.jpg", null, "image/jpeg"), null,
    pageUrl = "https://danbooru.donmai.us/posts/7", width = 64, height = 64, canonicalTags = listOf("cat_ears"),
    rawTags = listOf("cat_ears"), authorName = null, createdAtEpochMs = 3L,
)
private val rule34Post = Post(
    PostId(SourceKey.RULE34XXX, "9"), ImageRef("https://example.test/r/9.jpg", null, "image/jpeg"), null,
    pageUrl = "https://rule34.xxx/index.php?page=post&s=view&id=9", width = 10, height = 10,
    canonicalTags = listOf("tail"), rawTags = listOf("tail"), authorName = null, createdAtEpochMs = 4L,
)

private fun multiSourceSettings(): AppSettings = RepositoryPolicies.normalizeSettings(
    AppSettings(
        runtime = SourceWeightSettings.updateWeights(
            SourceRuntimeSettings(enabledSources = setOf(SourceKey.DANBOORU, SourceKey.PIXIV, SourceKey.GELBOORU)),
            setOf(SourceKey.PIXIV, SourceKey.RULE34XXX),
            mapOf(SourceKey.PIXIV to 0.7, SourceKey.RULE34XXX to 0.3),
        ),
        favoriteTagsByProfile = mapOf(
            "profile-main" to listOf(
                FavoriteTagEntry(SourceKey.GELBOORU, listOf("cat ears", "fox ears"), "Ears"),
                FavoriteTagEntry(SourceKey.PIXIV, listOf("猫")),
            ),
        ),
        forYouBlacklistByProfile = mapOf("profile-main" to listOf(ForYouBlacklistEntry(SourceKey.DANBOORU, listOf("hidden")))),
        followedCreators = listOf(FollowedCreator(pixivCreator, "follow-1"), FollowedCreator(gelbooruCreator, "follow-2")),
    ),
)

private fun multiSourceBackup(): ProfileBackup {
    val posts = listOf(pixivPost, gelbooruPost, danbooruPost, rule34Post)
    val codex = Codex(
        "legacy-codex", "Favorites", 5L,
        CodexLikesPolicy.normalizeAutomaticTags(
            listOf(
                CodexAutomaticTag(SourceKey.RULE34XXX, "tail"),
                CodexAutomaticTag(SourceKey.GELBOORU, "cat_ears"),
                CodexAutomaticTag(SourceKey.PIXIV, "cat"),
                CodexAutomaticTag(SourceKey.DANBOORU, "cat_ears", groupIndex = 1),
            ),
        ),
    )
    val unified = unifiedSearch()
    return ProfileBackup(
        createdAtEpochMs = 100L,
        settings = multiSourceSettings(),
        library = BackupLibrary(
            codices = listOf(codex),
            items = posts.mapIndexed { index, post -> CodexItem(codex.codexId, post.id, 10L + index) },
            posts = posts,
            likes = listOf(
                LikedPost("profile-main", gelbooruPost.id, 20L, listOf("cat_ears")),
                LikedPost("profile-main", pixivPost.id, 21L, listOf("cat")),
            ),
            watched = listOf(RecentPostEntry(danbooruPost, 30L, ViewerStreamSource.SEARCH, unified.queryHash)),
            searches = listOf(unified),
        ),
        savedSearches = listOf(SavedSearchEntry("pin", "Cats", unified, 40L)),
        readingPositions = listOf(ReadingPosition(pixivPost.id, RecentPostSection.WATCHED, 2, 50L)),
        statistics = LifetimeStatistics(
            activity = DailyActivity(watchedPostCount = 4L, searchCount = 2L),
            watchedBySource = mapOf(SourceKey.GELBOORU to 1L, SourceKey.PIXIV to 3L),
            watchedByTag = mapOf(StatisticsTagKey(SourceKey.GELBOORU, "cat_ears") to 2L),
            searchesBySource = mapOf(SourceKey.DANBOORU to 1L, SourceKey.PIXIV to 1L),
        ),
    )
}

private fun unifiedSearch(): RecentSearchEntry {
    val terms = listOf(SearchTerm("cat"))
    val query = Query(QueryMode.Unified, terms, emptyList(), SortMode.NEWEST, null, listOf(SearchTermGroup(terms)))
    return RecentSearchEntry(
        query = query,
        queryHash = "unified-cats",
        searchedAtEpochMs = 60L,
        sources = listOf(SourceKey.PIXIV, SourceKey.GELBOORU),
        sourceTags = mapOf(SourceKey.GELBOORU to listOf("cat_ears"), SourceKey.PIXIV to listOf("猫")),
    )
}
