package com.theoriacodex.data.storage

import com.theoriacodex.data.repository.encodeBackupPost
import com.theoriacodex.data.repository.episodePost
import com.theoriacodex.data.repository.mergeSparsePost
import com.theoriacodex.domain.model.CommentHint
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.MediaTrack
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoVariant
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PostStorageRecordsTest {
    @Test
    fun `versioned storage record round trips every supported Post field (ADR 0038)`() {
        val post = samplePost()
        val record = PostStorageCodec.encode(post)
        val json = DurableJson.encodeToString(record)
        val reconstructedRecord = DurableJson.decodeFromString<PostStorageRecord>(json)

        assertTrue(json.contains("\"schemaVersion\":1"))
        assertEquals(CURRENT_POST_STORAGE_SCHEMA_VERSION, record.schemaVersion)
        assertEquals(post, PostStorageCodec.decode(reconstructedRecord))
    }

    @Test
    fun `a page's size is stored when both edges are known, and absent in older files (ADR 0345)`() {
        val sized = samplePost().copy(media = listOf(ImageRef("https://example.com/1.webp", null, "image/webp", width = 800, height = 5000)))
        val json = DurableJson.encodeToString(PostStorageCodec.encode(sized))
        assertTrue(json, "\"width\":800" in json && "\"height\":5000" in json)
        assertEquals(sized, PostStorageCodec.decode(DurableJson.decodeFromString<PostStorageRecord>(json)))
        val older = json.replace(",\"width\":800", "").replace(",\"height\":5000", "")
        assertEquals(null to null, PostStorageCodec.decode(DurableJson.decodeFromString<PostStorageRecord>(older))?.media?.single()?.let { it.width to it.height })
        val half = json.replace(",\"height\":5000", "")
        assertEquals(null to null, PostStorageCodec.decode(DurableJson.decodeFromString<PostStorageRecord>(half))?.media?.single()?.let { it.width to it.height })
    }

    @Test
    fun `a page without a size keeps the stored one only while it names the same file (ADR 0345)`() {
        val stored = ImageRef("https://example.com/1.webp", null, "image/webp", width = 800, height = 5000)
        val post = samplePost().copy(media = listOf(stored))
        val unsized = stored.copy(width = null, height = null)

        assertEquals(stored, mergeSparsePost(existing = post, incoming = post.copy(media = listOf(unsized))).media.single())
        val moved = unsized.copy(url = "https://example.com/other.webp")
        assertEquals(moved, mergeSparsePost(existing = post, incoming = post.copy(media = listOf(moved))).media.single())
        val resized = stored.copy(width = 400, height = 600)
        assertEquals(resized, mergeSparsePost(existing = post, incoming = post.copy(media = listOf(resized))).media.single())
    }

    @Test
    fun `a media label is stored when set, omitted when null, and absent in older files (ADR 0038)`() {
        val post = samplePost()
        val labelled = post.copy(media = listOf(ImageRef(null, "/o/0", "text/vtt", label = "en")))
        val json = DurableJson.encodeToString(PostStorageCodec.encode(labelled))
        assertTrue(json, "\"label\":\"en\"" in json)
        assertEquals(labelled, PostStorageCodec.decode(DurableJson.decodeFromString<PostStorageRecord>(json)))
        val unlabelled = DurableJson.encodeToString(PostStorageCodec.encode(labelled.copy(media = listOf(ImageRef(null, "/o/0", "text/vtt")))))
        assertTrue(unlabelled, "label" !in unlabelled)
        assertNull(PostStorageCodec.decode(DurableJson.decodeFromString<PostStorageRecord>(unlabelled))?.media?.single()?.label)
    }

    @Test
    fun `an episode's streams reach no stored or backed-up record`() {
        val stream = MediaStream(
            "https://video.test/master.m3u8", "1080p · Server A", "application/x-mpegURL",
            headers = mapOf("Referer" to "https://host.test/"), subtitles = listOf(MediaTrack("https://subs.test/en.vtt", "English")),
        )
        val series = Series(SeriesId(SourceKey.parseOrThrow("custom_aniyomi_1"), "/anime/1"), "Anime")
        val episode = episodePost(series, SeriesEntry("/e/1", "Episode 1"), "https://covers.test/1.jpg", listOf(stream))

        val written = listOf(
            DurableJson.encodeToString(PostStorageCodec.encode(episode)),
            encodeBackupPost(episode).toString(),
        )
        written.forEach { json -> listOf("video.test", "Server A", "mpegURL", "host.test", "subs.test").forEach { assertTrue(json, it !in json) } }
        val stored = PostStorageCodec.decode(DurableJson.decodeFromString<PostStorageRecord>(written.first()))
        assertTrue(checkNotNull(stored).media.all { it.streams.isEmpty() })
    }

    @Test
    fun `the stored post record keeps the file hash and never the comment hint, origin or picture hash (ADR 0006)`() {
        val listed = samplePost().copy(
            contentHash = "0123456789abcdef0123456789abcdef",
            commentHint = CommentHint(count = 7_319),
            originUrl = "https://origin.test/status/1",
            pictureHash = 0x1234_5678_9ABC_DEF0L,
        )
        fun keys(element: JsonElement): List<String> = when (element) {
            is JsonObject -> element.keys.toList() + element.values.flatMap(::keys)
            is JsonArray -> element.flatMap(::keys)
            else -> emptyList()
        }

        val written = DurableJson.encodeToString(PostStorageCodec.encode(listed))
        val stored = checkNotNull(PostStorageCodec.decode(DurableJson.decodeFromString<PostStorageRecord>(written)))

        assertEquals(emptySet<String>(), keys(DurableJson.parseToJsonElement(written)).toSet() intersect setOf("commentHint", "originUrl", "pictureHash"))
        assertEquals(emptyList<String>(), listOf("origin.test", "7319", "${listed.pictureHash}").filter { it in written })
        assertEquals(listOf("0123456789abcdef0123456789abcdef", null, null, null),
            listOf(stored.contentHash, stored.commentHint, stored.originUrl, stored.pictureHash))
    }

    @Test
    fun `a gallery of unknown length keeps its flag, and other records stay as they were (ADR 0006, 0038)`() {
        val gallery = samplePost().copy(galleryLengthUnknown = true)
        val stored = DurableJson.decodeFromString<PostStorageRecord>(DurableJson.encodeToString(PostStorageCodec.encode(gallery)))

        assertEquals(gallery, PostStorageCodec.decode(stored))
        assertTrue("galleryLengthUnknown" !in DurableJson.encodeToString(PostStorageCodec.encode(samplePost())))
    }

    @Test
    fun `nhentai and hitomi listings saved before the gallery flag read as galleries of unknown length (ADR 0009)`() {
        fun saved(source: String, extra: String = "") = PostStorageCodec.decode(
            DurableJson.decodeFromString<PostStorageRecord>(
                """{"source":"$source","sourcePostId":"1","previewUrl":"https://example.com/t.jpg","media":[]$extra,"schemaVersion":1}""",
            ),
        )

        assertTrue(requireNotNull(saved("NHENTAI")).galleryLengthUnknown)
        assertTrue(requireNotNull(saved("HITOMI")).galleryLengthUnknown)
        assertTrue(!requireNotNull(saved("NHENTAI", ""","mediaCount":3""")).galleryLengthUnknown)
        assertTrue(!requireNotNull(saved("IWARA")).galleryLengthUnknown)
    }

    @Test
    fun `iwara and kvs listings saved before the video flag read as videos, and other records stay as they were (ADR 0009)`() {
        fun saved(source: String) = requireNotNull(
            PostStorageCodec.decode(
                DurableJson.decodeFromString<PostStorageRecord>(
                    """{"source":"$source","sourcePostId":"1","previewUrl":"https://example.com/t.jpg","media":[],"schemaVersion":1}""",
                ),
            ),
        )

        listOf("IWARA", "RULE34VIDEO", "RULE34GEN").forEach { source -> assertTrue(source, saved(source).isVideo) }
        assertTrue(!saved("GELBOORU").isVideo)
        val video = samplePost().copy(isVideo = true)
        assertEquals(video, PostStorageCodec.decode(DurableJson.decodeFromString(DurableJson.encodeToString(PostStorageCodec.encode(video)))))
        assertTrue("isVideo" !in DurableJson.encodeToString(PostStorageCodec.encode(samplePost())))
    }

    @Test
    fun `nhentai and hitomi records saved before fallback urls keep their copies as fallbacks (ADR 0038)`() {
        fun legacyRecord(source: String) = DurableJson.decodeFromString<PostStorageRecord>(
            """
            {
              "source": "$source",
              "sourcePostId": "1",
              "previewUrl": "https://example.com/thumb.webp",
              "previewProgressiveUrls": ["https://example.com/thumb2.webp"],
              "fullUrl": "https://example.com/1.webp",
              "fullProgressiveUrls": ["https://example.com/1.webp", "https://example.com/1.jpg"],
              "media": [{
                "url": "https://example.com/1.webp",
                "progressiveUrls": ["https://example.com/1.webp", "https://example.com/1.jpg"],
                "isAnimated": false
              }],
              "schemaVersion": 1
            }
            """.trimIndent(),
        )
        val copies = listOf("https://example.com/1.webp", "https://example.com/1.jpg")

        listOf("NHENTAI", "HITOMI").forEach { source ->
            val post = requireNotNull(PostStorageCodec.decode(legacyRecord(source)))

            assertEquals(emptyList<String>(), post.full?.progressiveUrls)
            assertEquals(copies, post.full?.fallbackUrls)
            assertEquals(copies, post.media.single().fallbackUrls)
            assertEquals(emptyList<String>(), post.media.single().progressiveUrls)
            assertEquals(listOf("https://example.com/thumb2.webp"), post.preview.fallbackUrls)
        }

        val booru = requireNotNull(PostStorageCodec.decode(legacyRecord("GELBOORU")))
        assertEquals(copies, booru.full?.progressiveUrls)
        assertEquals(emptyList<String>(), booru.full?.fallbackUrls)
    }

    @Test
    fun `an explicit fallback field is never reinterpreted (ADR 0038)`() {
        val post = samplePost().copy(
            id = PostId(SourceKey.NHENTAI, "1"),
            media = listOf(ImageRef("https://example.com/1.webp", null, "image/webp", progressiveUrls = listOf("https://example.com/small.webp"))),
        )

        val decoded = PostStorageCodec.decode(DurableJson.decodeFromString<PostStorageRecord>(DurableJson.encodeToString(PostStorageCodec.encode(post))))

        assertEquals(post.media, decoded?.media)
    }

    @Test
    fun `a refreshed page's animation flag replaces the stored one unless the page names no file (ADR 0023)`() {
        val stored = samplePost().let { post -> post.copy(media = post.media.map { it.copy(isAnimated = true) }) }
        val refreshed = stored.copy(media = stored.media.map { it.copy(isAnimated = false) })

        assertTrue(!mergeSparsePost(existing = stored, incoming = refreshed).media.single().isAnimated)
        val unnamed = refreshed.copy(media = refreshed.media.map { it.copy(url = null, localPath = null) })
        assertTrue(mergeSparsePost(existing = stored, incoming = unnamed).media.single().isAnimated)
    }

    @Test
    fun `a listing's stand-in clip never replaces a stored real file, and a real file replaces a stored clip (ADR 0320)`() {
        val real = ImageRef("https://example.com/full.mp4", null, "video/mp4")
        val clip = ImageRef("https://example.com/preview.mp4", null, "video/mp4", isStandIn = true)
        val resolved = samplePost().copy(full = real, media = listOf(real))
        val listing = resolved.copy(full = null, media = listOf(clip))

        assertEquals(listOf(real), mergeSparsePost(existing = resolved, incoming = listing).media)
        assertEquals(listOf(real), mergeSparsePost(existing = listing, incoming = resolved).media)
        val unmarkedRow = listing.copy(media = listOf(clip.copy(isStandIn = false)))
        assertEquals(listOf(clip), mergeSparsePost(existing = unmarkedRow, incoming = listing).media)
        val longerListing = listing.copy(media = listOf(clip, clip.copy(url = "https://example.com/second.mp4")))
        assertEquals(listOf(real), mergeSparsePost(existing = resolved, incoming = longerListing).media)
    }

    @Test
    fun `a looked-up post that names only its full file leaves no stand-in clip behind, in either merge direction (ADR 0320)`() {
        val real = ImageRef("https://example.com/full.mp4", null, "video/mp4")
        val clip = ImageRef(
            "https://example.com/preview.mp4", null, "video/mp4",
            fallbackUrls = listOf("https://mirror.example.com/preview.mp4"), isStandIn = true,
        )
        val listing = samplePost().copy(full = null, media = listOf(clip, clip.copy(url = "https://example.com/second.mp4")))
        val fullOnly = listing.copy(full = real, media = emptyList())
        val withMedia = listing.copy(full = real, media = listOf(real))

        assertEquals(emptyList<ImageRef>(), mergeSparsePost(existing = listing, incoming = fullOnly).media)
        assertEquals(emptyList<ImageRef>(), mergeSparsePost(existing = fullOnly, incoming = listing).media)
        assertEquals(listOf(real), mergeSparsePost(existing = listing, incoming = withMedia).media)
    }

    @Test
    fun `a ref without the mark keeps a stored clip's mark only while it names the same clip (ADR 0320)`() {
        val clip = ImageRef("https://example.com/preview.mp4", null, "video/mp4", isStandIn = true)
        val listing = samplePost().copy(full = null, media = listOf(clip))
        val oldBackup = listing.copy(media = listOf(clip.copy(isStandIn = false)))
        val real = ImageRef("https://example.com/full.mp4", null, "video/mp4")

        assertEquals(listOf(clip), mergeSparsePost(existing = listing, incoming = oldBackup).media)
        assertEquals(
            listOf(clip),
            mergeSparsePost(existing = listing, incoming = listing.copy(media = listOf(ImageRef(null, null, null)))).media,
        )
        assertEquals(listOf(real), mergeSparsePost(existing = listing, incoming = listing.copy(media = listOf(real))).media)
    }

    @Test
    fun `merging a ref without a thumbnail keeps the stored one (ADR 0023)`() {
        val stored = samplePost()
        val sparse = stored.copy(media = stored.media.map { it.copy(thumbnailUrl = null) })

        val merged = mergeSparsePost(existing = stored, incoming = sparse)

        assertEquals("https://example.com/full-thumb.webp", merged.media.single().thumbnailUrl)
    }

    @Test
    fun `merging a snapshot without a hash keeps the stored hash only for the same file (ADR 0023)`() {
        val stored = samplePost()
        val sparse = stored.copy(contentHash = null)
        val replaced = sparse.copy(full = stored.full?.copy(url = "https://example.com/replaced.webp"))

        assertEquals(stored.contentHash, mergeSparsePost(existing = stored, incoming = sparse).contentHash)
        assertEquals(stored.contentHash, mergeSparsePost(existing = stored, incoming = sparse.copy(full = null)).contentHash)
        assertEquals(stored.contentHash, mergeSparsePost(existing = stored, incoming = sparse.copy(full = stored.full?.copy(url = null))).contentHash)
        assertNull(mergeSparsePost(existing = stored, incoming = replaced).contentHash)
    }

    @Test
    fun `merging tags without counts or translations keeps the stored ones (ADR 0023)`() {
        val stored = samplePost()
        val sparse = stored.copy(taxonomy = stored.taxonomy.map { it.copy(count = null, translation = null) })

        assertEquals(stored.taxonomy, mergeSparsePost(existing = stored, incoming = sparse).taxonomy)
    }

    @Test
    fun `merging creators without links keeps the stored links (ADR 0023)`() {
        val stored = samplePost()
        val sparse = stored.copy(creatorProfiles = stored.creatorProfiles.map { it.copy(profileUrl = null, uploadsQuery = null) })

        assertEquals(stored.creatorProfiles, mergeSparsePost(existing = stored, incoming = sparse).creatorProfiles)
    }

    @Test
    fun `merging present tag and creator values replaces the stored ones`() {
        val stored = samplePost()
        val (artist, landscape) = stored.taxonomy
        val creator = stored.creatorProfiles.single()
        val incoming = stored.copy(
            taxonomy = listOf(landscape.copy(translation = "scenery"), artist.copy(count = 43)),
            creatorProfiles = listOf(creator.copy(profileUrl = "https://example.com/artist-new")),
        )

        val merged = mergeSparsePost(existing = stored, incoming = incoming)

        assertEquals(incoming.taxonomy, merged.taxonomy)
        assertEquals(incoming.creatorProfiles, merged.creatorProfiles)
    }

    @Test
    fun `stored video renditions survive a merge only while the full file's address is absent or unchanged (ADR 0023)`() {
        val renditions = listOf(VideoVariant("https://example.com/720.mp4", height = 720))
        val stored = samplePost().let { it.copy(full = it.full!!.copy(videoVariants = renditions)) }
        val sparse = stored.copy(full = stored.full!!.copy(videoVariants = emptyList()))
        val moved = sparse.copy(full = sparse.full!!.copy(url = "https://example.com/replaced.mp4"))

        assertEquals(renditions, mergeSparsePost(existing = stored, incoming = sparse).full!!.videoVariants)
        assertEquals(renditions, mergeSparsePost(existing = stored, incoming = sparse.copy(full = sparse.full!!.copy(url = null))).full!!.videoVariants)
        assertEquals(emptyList<VideoVariant>(), mergeSparsePost(existing = stored, incoming = moved).full!!.videoVariants)
        val own = listOf(VideoVariant("https://example.com/480.mp4", height = 480))
        assertEquals(own, mergeSparsePost(existing = stored, incoming = moved.copy(full = moved.full!!.copy(videoVariants = own))).full!!.videoVariants)
        assertEquals(own, mergeSparsePost(existing = stored, incoming = sparse.copy(full = sparse.full!!.copy(videoVariants = own))).full!!.videoVariants)
    }

    @Test
    fun `a creator from another source replaces the stored profile whole (ADR 0023)`() {
        val stored = samplePost()
        val other = CreatorProfile(source = SourceKey.GELBOORU, displayName = "someone", profileId = stored.creatorProfile!!.profileId)

        assertEquals(other, mergeSparsePost(existing = stored, incoming = stored.copy(creatorProfile = other)).creatorProfile)
    }

    @Test
    fun `a merge lists incoming entries first, then stored entries the snapshot lacks (ADR 0023)`() {
        val stored = samplePost().copy(canonicalTags = listOf("a", "b", "c"))

        assertEquals(listOf("c", "d", "a", "b"), mergeSparsePost(existing = stored, incoming = stored.copy(canonicalTags = listOf("c", "d"))).canonicalTags)
        val mirrored = stored.copy(full = stored.full!!.copy(fallbackUrls = listOf("https://other.example.com/full.webp")))
        assertEquals(
            listOf("https://other.example.com/full.webp") + stored.full!!.fallbackUrls,
            mergeSparsePost(existing = stored, incoming = mirrored).full!!.fallbackUrls,
        )
    }

    @Test
    fun `pre-versioned storage record retains safe typed fallbacks (ADR 0038)`() {
        val legacyJson =
            """
            {
              "source": "PIXIV",
              "sourcePostId": "legacy",
              "previewUrl": "https://example.com/preview.jpg",
              "previewLocalPath": null,
              "previewMime": "image/jpeg",
              "fullUrl": null,
              "fullLocalPath": null,
              "fullMime": null,
              "pageUrl": null,
              "width": null,
              "height": null,
              "canonicalTags": ["landscape"],
              "rawTags": [],
              "authorName": "artist",
              "createdAtEpochMs": 1,
              "creatorProfile": {
                "source": "PIXIV",
                "displayName": "artist",
                "profileId": "artist-id"
              }
            }
            """.trimIndent()

        val record = DurableJson.decodeFromString<PostStorageRecord>(legacyJson)
        val post = PostStorageCodec.decode(record)

        assertEquals(null, record.schemaVersion)
        assertEquals(listOf(PostTaxonomyTerm("landscape")), post?.taxonomy)
        assertEquals(listOf("artist"), post?.creatorProfiles?.map(CreatorProfile::displayName))
        assertEquals(emptyList<String>(), post?.preview?.progressiveUrls)
        assertEquals(false, post?.preview?.isAnimated)
    }

    @Test
    fun `pixiv payloads written before paired taxonomy decode with translations`() {
        val legacy = samplePost().copy(
            canonicalTags = listOf("風景", "scenery"),
            rawTags = listOf("風景"),
            taxonomy = listOf(PostTaxonomyTerm("風景"), PostTaxonomyTerm("scenery")),
        )

        val decoded = PostStorageCodec.decode(PostStorageCodec.encode(legacy))

        assertEquals(listOf(PostTaxonomyTerm("風景", translation = "scenery")), decoded?.taxonomy)
    }

    @Test
    fun `legacy video posts without variant fields decode with empty video variants`() {
        val legacy = """{
            "source":"IWARA","sourcePostId":"legacy-video",
            "previewUrl":"https://example.test/preview.mp4","previewMime":"video/mp4",
            "fullUrl":"https://example.test/full.mp4","fullMime":"video/mp4",
            "media":[{"url":"https://example.test/gallery.webm","mime":"video/webm"}]
        }""".trimIndent()
        val restored = requireNotNull(PostStorageCodec.decode(DurableJson.decodeFromString(PostStorageRecord.serializer(), legacy)))
        assertEquals("https://example.test/preview.mp4", restored.preview.url)
        assertEquals("https://example.test/full.mp4", restored.full?.url)
        assertEquals("https://example.test/gallery.webm", restored.media.single().url)
        assertEquals(emptyList<VideoVariant>(), restored.preview.videoVariants)
        assertEquals(emptyList<VideoVariant>(), restored.full?.videoVariants)
        assertEquals(emptyList<VideoVariant>(), restored.media.single().videoVariants)
    }

    @Test
    fun `unknown explicit storage version fails closed (ADR 0038)`() {
        val future = PostStorageCodec.encode(samplePost()).copy(schemaVersion = 99)

        assertNull(PostStorageCodec.decode(future))
    }

    private fun samplePost(): Post {
        val creator = CreatorProfile(
            source = SourceKey.PIXIV,
            displayName = "artist",
            profileId = "artist-id",
            profileUrl = "https://example.com/artist",
            uploadsQuery = "artist-id",
        )
        val media = ImageRef(
            url = "https://example.com/full.webp",
            localPath = null,
            mime = "image/webp",
            progressiveUrls = listOf("https://example.com/sample.webp"),
            fallbackUrls = listOf("https://mirror.example.com/full.webp"),
            isAnimated = true,
            thumbnailUrl = "https://example.com/full-thumb.webp",
        )
        return Post(
            id = PostId(SourceKey.PIXIV, "42"),
            preview = ImageRef(
                url = "https://example.com/preview.jpg",
                localPath = "/cache/preview.jpg",
                mime = "image/jpeg",
                progressiveUrls = listOf("https://example.com/preview-small.jpg"),
                isAnimated = false,
            ),
            full = media.copy(thumbnailUrl = null),
            media = listOf(media),
            pageUrl = "https://example.com/post/42",
            width = 1200,
            height = 800,
            canonicalTags = listOf("landscape"),
            rawTags = listOf("Landscape"),
            authorName = "artist",
            createdAtEpochMs = 123L,
            title = "Sample",
            creatorProfile = creator,
            durationMs = 456L,
            mediaCount = 1,
            taxonomy = listOf(
                PostTaxonomyTerm(
                    value = "artist",
                    count = 42,
                    facet = SearchFacet.ARTIST,
                    sourceNamespace = "user",
                ),
                PostTaxonomyTerm(value = "Landscape", translation = "landscape"),
            ),
            creatorProfiles = listOf(creator),
            contentHash = "0123456789abcdef0123456789abcdef",
        )
    }
}
