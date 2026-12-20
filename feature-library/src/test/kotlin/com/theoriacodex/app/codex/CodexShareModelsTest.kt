package com.theoriacodex.app.codex

import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodexShareModelsTest {
    @Test
    fun `document budgets and portable media reject oversized and credential-bearing input`() {
        assertNull(parseCodexShareFile(" ".repeat(CODEX_SHARE_MAX_BYTES + 1)))
        assertNull(parseCodexShareFile("""{"version":2,"title":"Many","posts":[${"{},".repeat(CODEX_SHARE_MAX_POSTS)}{}]}"""))
        assertNull(parseCodexShareFile("""{"version":2.5,"title":"Future","posts":[]}"""))
        val source = samplePost(SourceKey.PIXIV, "42").copy(
            preview = ImageRef("https://example.test/preview.jpg", "/private/preview.jpg", "image/jpeg"),
            full = ImageRef("https://example.test/full.jpg?token=secret", "/private/full.jpg", "image/jpeg"),
            pageUrl = "https://name:secret@example.test/post/42",
        )
        val encoded = encodeCodexShareFile("Portable", listOf(source))
        assertFalse(encoded.contains("secret"))
        assertFalse(encoded.contains("/private"))
        val restored = codexSharePostSnapshot(parseCodexShareFile(encoded)!!.posts!!.single())!!
        assertNull(restored.full)
        assertNull(restored.pageUrl)
        assertEquals(source.preview.url, restored.preview.url)
    }

    @Test
    fun `a shared Codex nested past the depth limit is refused (ADR 0147)`() {
        fun nested(depth: Int) = "{\"version\":2,\"title\":\"Deep\",\"posts\":[],\"extra\":${"[".repeat(depth - 1)}${"]".repeat(depth - 1)}}"

        assertEquals("Deep", parseCodexShareFile(nested(64))?.title)
        assertEquals(CodexShareRead.Invalid, readCodexShareFile(nested(65)))
    }

    @Test
    fun `v1 share JSON keeps source id compatibility without a snapshot`() {
        val parsed = parseCodexShareFile(
            """
                {
                  "version": 1,
                  "title": "Legacy favorites",
                  "posts": [
                    {"source": "pixiv", "sourcePostId": "42"},
                    {"source": "GELBOORU", "sourcePostId": "99"}
                  ]
                }
            """.trimIndent(),
        )!!

        assertEquals(1, parsed.version)
        assertEquals("Legacy favorites", parsed.title)
        assertEquals(
            listOf(
                PostId(source = SourceKey.PIXIV, sourcePostId = "42"),
                PostId(source = SourceKey.GELBOORU, sourcePostId = "99"),
            ),
            parsed.posts.orEmpty().mapNotNull(::codexSharePostId),
        )
        assertTrue(parsed.posts.orEmpty().all { post -> post.snapshot == null })
        assertTrue(parsed.posts.orEmpty().all { post -> codexSharePostSnapshot(post) == null })
    }

    @Test
    fun `v2 share JSON round trips complete ordered post snapshots`() {
        val original = detailedPost()
        val other = samplePost(SourceKey.GELBOORU, "99")
        val encoded = encodeCodexShareFile(title = "Offline", posts = listOf(original, other))
        val parsed = parseCodexShareFile(encoded)!!

        assertEquals("Offline", parsed.title)
        assertEquals(listOf(original.id, other.id), parsed.posts.orEmpty().mapNotNull(::codexSharePostId))
        assertTrue(parsed.posts.orEmpty().all { post -> post.snapshot != null })
        val restored = codexSharePostSnapshot(parsed.posts.orEmpty().first())
        val expected = original.copy(
            preview = original.preview.copy(localPath = null),
            full = original.full?.copy(localPath = null),
            media = original.media.map { media -> media.copy(localPath = null) },
        )

        assertEquals(2, parsed.version)
        assertEquals(expected, restored)
        assertFalse(encoded.contains("/tmp/page-1.jpg"))
        assertNull(restored?.full?.localPath)
        assertTrue(restored?.media.orEmpty().all { media -> media.localPath == null })
        assertEquals(
            original.media.map(ImageRef::url),
            restored?.media?.map(ImageRef::url),
        )
        assertTrue(restored?.media?.get(1)?.isAnimated == true)
        assertEquals(original.taxonomy, restored?.taxonomy)
        assertEquals(original.creatorProfiles, restored?.creatorProfiles)
    }

    @Test
    fun `a shared listing's stand-in clip keeps its mark, and only a marked ref writes the key (ADR 0320)`() {
        val clip = ImageRef(url = "https://example.com/preview.mp4", localPath = null, mime = "video/mp4", isStandIn = true)
        val listing = samplePost(SourceKey.RULE34VIDEO, "5").copy(media = listOf(clip))

        val encoded = encodeCodexShareFile(title = "Clips", posts = listOf(listing))
        val restored = codexSharePostSnapshot(parseCodexShareFile(encoded)!!.posts!!.single())

        assertEquals(listOf(clip), restored?.media)
        assertEquals(1, Regex("isStandIn").findAll(encoded).count())
        val markedPreview = encodeCodexShareFile(title = "Clips", posts = listOf(listing.copy(preview = clip, full = clip)))
        val read = codexSharePostSnapshot(parseCodexShareFile(markedPreview)!!.posts!!.single())
        assertEquals(false, read?.preview?.isStandIn)
        assertEquals(false, read?.full?.isStandIn)
    }

    @Test
    fun `gallery share files written before fallback urls keep their copies as fallbacks`() {
        fun restored(source: String) = codexSharePostSnapshot(
            parseCodexShareFile(
                """
                {"version": 2, "posts": [{"source": "$source", "sourcePostId": "1", "snapshot": {
                  "preview": {"url": "https://example.com/thumb.webp"},
                  "media": [{"url": "https://example.com/1.webp", "progressiveUrls": ["https://example.com/1.jpg"]}]
                }}]}
                """.trimIndent(),
            )!!.posts!!.single(),
        )!!.media.single()

        val gallery = restored("nhentai")
        assertEquals(emptyList<String>(), gallery.progressiveUrls)
        assertEquals(listOf("https://example.com/1.jpg"), gallery.fallbackUrls)
        assertEquals(listOf("https://example.com/1.jpg"), restored("gelbooru").progressiveUrls)
    }

    @Test
    fun `a shared gallery listing with no pages reads as a gallery of unknown length (ADR 0009)`() {
        fun restored(source: String) = codexSharePostSnapshot(
            parseCodexShareFile(
                """{"version": 2, "posts": [{"source": "$source", "sourcePostId": "1", "snapshot": {"preview": {"url": "https://example.com/t.webp"}}}]}""",
            )!!.posts!!.single(),
        )!!

        assertTrue(restored("nhentai").galleryLengthUnknown)
        assertFalse(restored("gelbooru").galleryLengthUnknown)
        assertTrue(restored("iwara").isVideo)
        assertFalse(restored("gelbooru").isVideo)
    }

    @Test
    fun `malformed optional snapshot values are dropped without losing the v1 id`() {
        val parsed = parseCodexShareFile(
            malformedSnapshotJson(),
        )!!
        val entry = parsed.posts.orEmpty().single()

        val restored = codexSharePostSnapshot(entry)

        assertEquals(PostId(SourceKey.PIXIV, "42"), codexSharePostId(entry))
        assertNotNull(restored)
        assertEquals("https://example.com/preview.webp", restored?.preview?.url)
        assertEquals(
            listOf("https://example.com/preview-small.webp"),
            restored?.preview?.progressiveUrls,
        )
        assertFalse(restored?.preview?.isAnimated ?: true)
        assertNull(restored?.full)
        assertEquals(listOf("https://example.com/page.webp"), restored?.media?.map(ImageRef::url))
        assertEquals(listOf("general"), restored?.canonicalTags)
        assertEquals(listOf("general"), restored?.rawTags)
        assertEquals(
            listOf(PostTaxonomyTerm(value = "general")),
            restored?.taxonomy,
        )
        assertEquals("Valid creator", restored?.creatorProfile?.displayName)
        assertEquals(SourceKey.PIXIV, restored?.creatorProfile?.source)
        assertEquals(listOf("Valid creator"), restored?.creatorProfiles?.map(CreatorProfile::displayName))
        assertNull(restored?.durationMs)
        assertNull(restored?.mediaCount)
        assertNull(restored?.pageUrl)
        assertNull(restored?.width)
        assertNull(restored?.height)
    }

    @Test
    fun `snapshot without a usable preview falls back to source resolution`() {
        val entry = CodexSharePost(
            source = "PIXIV",
            sourcePostId = "42",
            snapshot = CodexSharePostSnapshot(
                preview = CodexShareImageRef(url = " ", localPath = null),
            ),
        )

        assertEquals(PostId(SourceKey.PIXIV, "42"), codexSharePostId(entry))
        assertNull(codexSharePostSnapshot(entry))
    }

    @Test
    fun `wrong shaped optional JSON is ignored while valid post data survives`() {
        val parsed = parseCodexShareFile(
            """
                {
                  "version": 2,
                  "title": "Tolerant import",
                  "posts": [
                    17,
                    {
                      "source": "PIXIV",
                      "sourcePostId": "42",
                      "snapshot": {
                        "preview": {
                          "url": "https://example.com/preview.webp",
                          "localPath": "/private/device/cache/preview.webp",
                          "progressiveUrls": {"unexpected": true},
                          "isAnimated": "yes"
                        },
                        "full": {"localPath": "/private/device/cache/full.webp"},
                        "media": {"unexpected": true},
                        "width": [],
                        "height": false,
                        "canonicalTags": ["general"],
                        "rawTags": 42,
                        "taxonomy": {"value": "must-not-fallback"},
                        "creatorProfile": "unexpected",
                        "creatorProfiles": true,
                        "createdAtEpochMs": "yesterday",
                        "durationMs": "oops",
                        "mediaCount": {}
                      }
                    }
                  ]
                }
            """.trimIndent(),
        )!!

        val entry = parsed.posts.orEmpty().single()
        val restored = codexSharePostSnapshot(entry)

        assertEquals(PostId(SourceKey.PIXIV, "42"), codexSharePostId(entry))
        assertNotNull(restored)
        assertEquals("https://example.com/preview.webp", restored?.preview?.url)
        assertNull(restored?.preview?.localPath)
        assertNull(restored?.full)
        assertTrue(restored?.media.orEmpty().isEmpty())
        assertEquals(listOf("general"), restored?.canonicalTags)
        assertTrue(restored?.taxonomy.orEmpty().isEmpty())
        assertNull(restored?.durationMs)
        assertNull(restored?.mediaCount)
        assertNull(restored?.width)
        assertNull(restored?.height)
    }

    @Test
    fun `taxonomy distinguishes missing legacy data from explicit empty typed data`() {
        val parsed = parseCodexShareFile(
            """
                {
                  "version": 2,
                  "title": "Taxonomy semantics",
                  "posts": [
                    {
                      "source": "PIXIV",
                      "sourcePostId": "legacy",
                      "snapshot": {
                        "preview": {"url": "https://example.com/legacy.webp"},
                        "canonicalTags": ["legacy tag"]
                      }
                    },
                    {
                      "source": "PIXIV",
                      "sourcePostId": "typed-empty",
                      "snapshot": {
                        "preview": {"url": "https://example.com/typed.webp"},
                        "canonicalTags": ["flat tag"],
                        "taxonomy": []
                      }
                    },
                    {
                      "source": "PIXIV",
                      "sourcePostId": "typed-invalid",
                      "snapshot": {
                        "preview": {"url": "https://example.com/invalid.webp"},
                        "canonicalTags": ["flat tag"],
                        "taxonomy": [{"value": "artist", "facet": "not-a-facet"}]
                      }
                    }
                  ]
                }
            """.trimIndent(),
        )!!
        val restoredById = parsed.posts.orEmpty()
            .mapNotNull(::codexSharePostSnapshot)
            .associateBy { post -> post.id.sourcePostId }

        assertEquals(
            listOf(PostTaxonomyTerm(value = "legacy tag")),
            restoredById.getValue("legacy").taxonomy,
        )
        assertTrue(restoredById.getValue("typed-empty").taxonomy.isEmpty())
        assertTrue(restoredById.getValue("typed-invalid").taxonomy.isEmpty())
    }

    @Test
    fun `duplicate selection upgrades an earlier id-only entry to a later usable snapshot`() {
        val idOnly = CodexSharePost(source = "PIXIV", sourcePostId = "42")
        val withSnapshot = buildCodexShareFile(
            title = "Duplicate",
            posts = listOf(samplePost(SourceKey.PIXIV, "42")),
        ).posts.orEmpty().single()

        val selected = selectCodexShareEntries(listOf(idOnly, withSnapshot))

        assertEquals(1, selected.size)
        assertEquals(withSnapshot, selected.single().first)
        assertEquals(PostId(SourceKey.PIXIV, "42"), selected.single().second)
    }

    @Test
    fun `import keeps a stored post over the file's snapshot and asks a provider last (ADR 0243)`() = runTest {
        val snapshot = samplePost(SourceKey.PIXIV, "42")
        val entry = buildCodexShareFile("Import", listOf(snapshot)).posts.orEmpty().single()
        var sourceReads = 0
        val source = suspend { sourceReads++; snapshot.copy(title = "Source") }
        val stored = suspend { snapshot.copy(title = "Stored") }
        assertEquals("Stored", resolveCodexShareImportPost(entry, stored, source)?.title)
        assertEquals(snapshot, resolveCodexShareImportPost(entry, { null }, source))
        assertEquals(0, sourceReads)
        val idOnly = CodexSharePost(source = "PIXIV", sourcePostId = "42")
        assertEquals("Source", resolveCodexShareImportPost(idOnly, { null }, source)?.title)
        assertEquals(1, sourceReads)
    }

    @Test
    fun `parses share post ids case-insensitively and rejects invalid entries`() {
        assertEquals(
            PostId(source = SourceKey.RULE34VIDEO, sourcePostId = "abc"),
            codexSharePostId(CodexSharePost(source = " rule34video ", sourcePostId = " abc ")),
        )
        assertNull(codexSharePostId(CodexSharePost(source = "unknown", sourcePostId = "1")))
        assertNull(codexSharePostId(CodexSharePost(source = "PIXIV", sourcePostId = " ")))
        assertNull(codexSharePostId(CodexSharePost(source = null, sourcePostId = "1")))
    }

    @Test
    fun `imported post ids cannot leave a request path or a cache file name (ADR 0243)`() {
        listOf("../../files/x", "1/2", "1\\2", "1?tags=x", "1#x", "%2e%2e", ".", "..", "1&id=2", "1 2").forEach { id ->
            assertNull(id, codexSharePostId(CodexSharePost(source = "DANBOORU", sourcePostId = id)))
        }
        listOf("123", "a1B2-c_3", "illust_p0", "v1.2").forEach { id ->
            assertEquals(id, PostId(SourceKey.DANBOORU, id), codexSharePostId(CodexSharePost(source = "DANBOORU", sourcePostId = id)))
        }
    }

    @Test
    fun `sanitizes export names for filesystem output`() {
        assertEquals("my_codex_2026", sanitizeCodexExportName(" My Codex! 2026 "))
        assertEquals("codex", sanitizeCodexExportName("..."))
    }

    private fun detailedPost(): Post {
        val primaryCreator = CreatorProfile(
            source = SourceKey.NHENTAI,
            displayName = "Primary artist",
            profileId = "primary-artist",
            profileUrl = "https://example.com/artist/primary",
            uploadsQuery = "artist:primary-artist",
        )
        val secondCreator = CreatorProfile(
            source = SourceKey.NHENTAI,
            displayName = "Second artist",
            profileId = "second-artist",
            profileUrl = "https://example.com/artist/second",
            uploadsQuery = "artist:second-artist",
        )
        val media = detailedMedia()
        return Post(
            id = PostId(source = SourceKey.NHENTAI, sourcePostId = "123"),
            preview = ImageRef(
                url = "https://example.com/preview.webp",
                localPath = null,
                mime = "image/webp",
                progressiveUrls = listOf("https://example.com/preview-small.webp"),
                isAnimated = true,
            ),
            full = media.first(),
            media = media,
            pageUrl = "https://example.com/post/123",
            width = 1200,
            height = 1800,
            canonicalTags = listOf("animated", "primary artist"),
            rawTags = listOf("animated", "primary artist", "english"),
            taxonomy = listOf(
                PostTaxonomyTerm(value = "animated"),
                PostTaxonomyTerm(
                    value = "primary artist",
                    facet = SearchFacet.ARTIST,
                    sourceNamespace = "artist",
                ),
                PostTaxonomyTerm(
                    value = "english",
                    facet = SearchFacet.LANGUAGE,
                    sourceNamespace = "language",
                ),
            ),
            authorName = "Primary artist",
            createdAtEpochMs = 1_710_000_000_000L,
            title = "Mixed media gallery",
            creatorProfile = primaryCreator,
            creatorProfiles = listOf(primaryCreator, secondCreator),
            durationMs = 12_345L,
            mediaCount = 3,
        )
    }

    private fun samplePost(source: SourceKey, sourcePostId: String): Post {
        return Post(
            id = PostId(source = source, sourcePostId = sourcePostId),
            preview = ImageRef(url = "https://example.com/preview.jpg", localPath = null, mime = "image/jpeg"),
            full = null,
            media = emptyList(),
            pageUrl = "https://example.com/post/$sourcePostId",
            width = null,
            height = null,
            canonicalTags = emptyList(),
            rawTags = emptyList(),
            authorName = null,
            createdAtEpochMs = null,
            title = null,
        )
    }

    private fun malformedSnapshotJson(): String =
        """
            {
              "version": 2,
              "title": "Defensive",
              "posts": [
                {
                  "source": " pixiv ",
                  "sourcePostId": " 42 ",
                  "snapshot": {
                    "preview": {
                      "url": " https://example.com/preview.webp ",
                      "progressiveUrls": [null, " ", "https://example.com/preview-small.webp"]
                    },
                    "full": {"url": " ", "localPath": " "},
                    "media": [
                      null,
                      {"url": " ", "localPath": " "},
                      {"url": "https://example.com/page.webp", "isAnimated": true}
                    ],
                    "pageUrl": " ",
                    "width": -1,
                    "height": 0,
                    "canonicalTags": [null, " general ", "general"],
                    "taxonomy": [
                      null,
                      {"value": " ", "facet": "TAG"},
                      {"value": "artist", "facet": "not-a-facet"},
                      {"value": " general "}
                    ],
                    "authorName": " ",
                    "createdAtEpochMs": -1,
                    "title": " ",
                    "creatorProfile": {"source": "PIXIV", "displayName": " "},
                    "creatorProfiles": [
                      null,
                      {"source": "unknown", "displayName": " Dropped creator "},
                      {"displayName": " Valid creator "}
                    ],
                    "durationMs": -1,
                    "mediaCount": 0
                  }
                }
              ]
            }
        """.trimIndent()


    private fun detailedMedia(): List<ImageRef> =
        listOf(
            ImageRef(
                url = "https://example.com/page-1.jpg",
                localPath = "/tmp/page-1.jpg",
                mime = "image/jpeg",
                progressiveUrls = listOf("https://example.com/page-1-small.jpg"),
                fallbackUrls = listOf("https://mirror.example.com/page-1.jpg"),
                isAnimated = false,
            ),
            ImageRef(
                url = "https://example.com/page-2.webp",
                localPath = null,
                mime = "image/webp",
                progressiveUrls = listOf(
                    "https://example.com/page-2-small.webp",
                    "https://example.com/page-2-medium.webp",
                ),
                isAnimated = true,
            ),
            ImageRef(
                url = "https://example.com/video.mp4",
                localPath = null,
                mime = "video/mp4",
                isAnimated = false,
            ),
        )
}
