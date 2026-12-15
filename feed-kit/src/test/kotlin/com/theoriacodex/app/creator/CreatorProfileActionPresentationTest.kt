package com.theoriacodex.app.creator

import com.theoriacodex.domain.adapter.CreatorBrowsing
import com.theoriacodex.domain.adapter.CreatorPostsSourceAdapter
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.credentials.SourceCredentialsProvider
import com.theoriacodex.sources.gelbooru.GelbooruSite
import com.theoriacodex.sources.gelbooru.GelbooruSourceAdapter
import com.theoriacodex.sources.hitomi.HitomiSourceAdapter
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.iwara.IwaraSourceAdapter
import com.theoriacodex.sources.nhentai.NhentaiSourceAdapter
import com.theoriacodex.sources.pixiv.PixivSourceAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CreatorProfileActionPresentationTest {
    private val adapters: Map<SourceKey, CreatorPostsSourceAdapter> = mapOf(
        SourceKey.PIXIV to PixivSourceAdapter(OfflineHttp, NoCredentials),
        SourceKey.GELBOORU to GelbooruSourceAdapter(GelbooruSite.GELBOORU, OfflineHttp) as CreatorPostsSourceAdapter,
        SourceKey.HITOMI to HitomiSourceAdapter(OfflineHttp),
        SourceKey.IWARA to IwaraSourceAdapter(OfflineHttp),
        SourceKey.NHENTAI to NhentaiSourceAdapter(OfflineHttp),
    )
    private val creatorBrowsing = CreatorBrowsing(adapters - SourceKey.NHENTAI)

    @Test
    fun `each source's adapter decides which creator profiles are browseable`() {
        val browsing = CreatorBrowsing(adapters)
        fun browseable(profile: CreatorProfile) = browseableCreatorProfile(profile, browsing) != null

        assertTrue(browseable(CreatorProfile(SourceKey.NHENTAI, "darkmaya", profileId = "darkmaya", uploadsQuery = "artist:darkmaya")))
        assertFalse(browseable(CreatorProfile(SourceKey.NHENTAI, "alice", profileId = "42", profileUrl = "https://nhentai.net/users/42/alice")))
        assertFalse(browseable(CreatorProfile(SourceKey.NHENTAI, "darkmaya", uploadsQuery = "artist:darkmaya")))
        assertTrue(browseable(CreatorProfile(SourceKey.PIXIV, "Creator", profileId = "42")))
        assertTrue(browseable(CreatorProfile(SourceKey.IWARA, "creator", profileId = "creator")))
        assertFalse(browseable(CreatorProfile(SourceKey.HITOMI, "Artist One", profileId = "Artist One", uploadsQuery = "artist:Artist One")))
        assertFalse(browseable(CreatorProfile(SourceKey.GELBOORU, "179338", profileId = "179338")))
        assertTrue(browseable(CreatorProfile(SourceKey.GELBOORU, "artist", profileId = "179338", uploadsQuery = "user:artist")))
    }

    @Test
    fun `nhentai artist exposes profile action when adapter supports creator browsing`() {
        val profile = CreatorProfile(
            source = SourceKey.NHENTAI,
            displayName = "darkmaya",
            profileId = "darkmaya",
            uploadsQuery = "artist:darkmaya",
        )
        val post = samplePost(SourceKey.NHENTAI, "darkmaya", profile)

        val actions = creatorProfileActions(post, CreatorBrowsing(adapters))

        assertEquals(listOf("darkmaya"), actions.map { it.label })
        assertEquals(profile, actions.single().profile)
        assertFalse(actions.single().requiresLegacyResolution)
    }

    @Test
    fun `creatorButtonLabel uses browseable creator profile name when present`() {
        val post = samplePost(
            source = SourceKey.PIXIV,
            authorName = "fallback_author",
            creatorProfile = CreatorProfile(
                source = SourceKey.PIXIV,
                displayName = "profile_name",
                profileId = "201823",
                uploadsQuery = "201823",
            ),
        )

        assertEquals("profile_name", creatorButtonLabel(post, creatorBrowsing))
    }

    @Test
    fun `creatorButtonLabel falls back to author name for supported sources`() {
        val post = samplePost(
            source = SourceKey.IWARA,
            authorName = "saved_author",
            creatorProfile = null,
        )

        assertEquals("saved_author", creatorButtonLabel(post, creatorBrowsing))
    }

    @Test
    fun `creatorButtonLabel hides unsupported sources`() {
        val post = samplePost(
            source = SourceKey.NHENTAI,
            authorName = "someone",
            creatorProfile = null,
        )

        assertNull(creatorButtonLabel(post, creatorBrowsing))
    }

    @Test
    fun `creator presentation follows the supplied operational capability set`() {
        val profile = CreatorProfile(
            source = SourceKey.PIXIV,
            displayName = "Creator",
            profileId = "42",
            uploadsQuery = "42",
        )
        val post = samplePost(
            source = SourceKey.PIXIV,
            authorName = "Creator",
            creatorProfile = profile,
        )

        assertNull(browseableCreatorProfile(profile, CreatorBrowsing.Empty))
        assertTrue(creatorProfileActions(post, CreatorBrowsing.Empty).isEmpty())
        assertEquals("Creator", creatorButtonLabel(post, CreatorBrowsing(adapters.filterKeys { it == SourceKey.PIXIV })))
    }

    @Test
    fun `creator actions expose every exact distinct hitomi artist`() {
        val first = CreatorProfile(
            source = SourceKey.HITOMI,
            displayName = "Artist One",
            profileId = "artist-one",
            uploadsQuery = "artist:artist-one",
        )
        val second = CreatorProfile(
            source = SourceKey.HITOMI,
            displayName = "Artist Two",
            profileId = "artist-two",
            uploadsQuery = "artist:artist-two",
        )
        val post = samplePost(
            source = SourceKey.HITOMI,
            authorName = "legacy",
            creatorProfile = first,
            creatorProfiles = listOf(first, second, first),
        )

        val actions = creatorProfileActions(post, creatorBrowsing)

        assertEquals(listOf(first, second), actions.map(CreatorProfileAction::profile))
        assertEquals(listOf("Artist One", "Artist Two"), actions.map(CreatorProfileAction::label))
        assertTrue(actions.none(CreatorProfileAction::requiresLegacyResolution))
    }

    @Test
    fun `hitomi creator actions require the exact canonical profile contract`() {
        val valid = CreatorProfile(
            source = SourceKey.HITOMI,
            displayName = "Artist One",
            profileId = "artist one",
            uploadsQuery = "artist:artist one",
        )
        val malformedUnicode = "\uD800"
        val invalidProfiles = listOf(
            valid.copy(uploadsQuery = "artist:someone else"),
            valid.copy(profileId = "Artist One", uploadsQuery = "artist:Artist One"),
            valid.copy(profileId = "artist/one", uploadsQuery = "artist:artist/one"),
            valid.copy(profileId = malformedUnicode, uploadsQuery = "artist:$malformedUnicode"),
        )

        assertEquals(valid, browseableCreatorProfile(valid, creatorBrowsing))
        invalidProfiles.forEach { profile ->
            assertNull(profile.toString(), browseableCreatorProfile(profile, creatorBrowsing))
        }

        val post = samplePost(
            source = SourceKey.HITOMI,
            authorName = "Not actionable",
            creatorProfile = null,
            creatorProfiles = invalidProfiles,
        )
        assertTrue(creatorProfileActions(post, creatorBrowsing).isEmpty())
    }

    @Test
    fun `legacy creator action exists only when it has a usable label`() {
        val legacy = samplePost(
            source = SourceKey.HITOMI,
            authorName = "Legacy Artist",
            creatorProfile = null,
            creatorProfiles = emptyList(),
        )
        val empty = samplePost(
            source = SourceKey.HITOMI,
            authorName = "   ",
            creatorProfile = null,
            creatorProfiles = emptyList(),
        )

        assertEquals("Legacy Artist", creatorProfileActions(legacy, creatorBrowsing).single().label)
        assertTrue(creatorProfileActions(legacy, creatorBrowsing).single().requiresLegacyResolution)
        assertTrue(creatorProfileActions(empty, creatorBrowsing).isEmpty())
    }

    @Test
    fun `invalid explicit profiles do not create a dead creator action`() {
        val post = samplePost(
            source = SourceKey.HITOMI,
            authorName = "Not actionable",
            creatorProfile = null,
            creatorProfiles = listOf(
                CreatorProfile(
                    source = SourceKey.HITOMI,
                    displayName = "Missing query",
                    uploadsQuery = null,
                ),
            ),
        )

        val gelbooruWithoutQuery = CreatorProfile(
            source = SourceKey.GELBOORU,
            displayName = "179338",
            profileId = "179338",
            uploadsQuery = null,
        )

        assertTrue(creatorProfileActions(post, creatorBrowsing).isEmpty())
        assertNull(browseableCreatorProfile(gelbooruWithoutQuery, creatorBrowsing))
    }

    private fun samplePost(
        source: SourceKey,
        authorName: String?,
        creatorProfile: CreatorProfile?,
        creatorProfiles: List<CreatorProfile> = listOfNotNull(creatorProfile),
    ): Post {
        return Post(
            id = PostId(source = source, sourcePostId = "1"),
            preview = ImageRef(url = "https://example.com/1.jpg", localPath = null, mime = "image/jpeg"),
            full = ImageRef(url = "https://example.com/full/1.jpg", localPath = null, mime = "image/jpeg"),
            pageUrl = "https://example.com/post/1",
            width = 100,
            height = 100,
            canonicalTags = emptyList(),
            rawTags = emptyList(),
            authorName = authorName,
            createdAtEpochMs = 1L,
            creatorProfile = creatorProfile,
            creatorProfiles = creatorProfiles,
        )
    }
}

private object OfflineHttp : SourceHttpClient {
    override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
        error("No network in this test")

    override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
        error("No network in this test")
}

private object NoCredentials : SourceCredentialsProvider {
    override suspend fun getPixivTokens(): PixivAuthTokens? = null

    override suspend fun savePixivTokens(tokens: PixivAuthTokens) = Unit

    override suspend fun clearPixivTokens() = Unit
}
