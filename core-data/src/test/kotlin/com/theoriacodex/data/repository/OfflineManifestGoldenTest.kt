package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.PostStorageCodec
import com.theoriacodex.data.storage.assertStoredFormat
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoVariant
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

internal class OfflineManifestGoldenTest : FileBackedRepositoryTestFixture() {
    @Test
    fun `new manifests keep the version 3 bytes`() = runTest {
        val directory = tempDir("manifest-golden-write")
        OfflineMediaStore(directory).save(source, source.media, "codex:b") { _, file -> file.writeText("bytes"); null }
        OfflineMediaStore(directory).retain(source.id, "codex:a")
        val folder = directory.listFiles().orEmpty().single(File::isDirectory)
        val generation = folder.listFiles().orEmpty().single(File::isDirectory)
        val actual = folder.resolve("manifest.json").readText().replace(jsonPath(generation), GENERATION)
        assertEquals(golden(), actual)
    }

    @Test
    fun `an installed version 3 manifest loads unchanged`() = runTest {
        val directory = tempDir("manifest-golden-read")
        val folder = File(directory, FOLDER)
        val generation = File(folder, "8d4c1d1e-5f43-4d0e-9a59-0f0b5e3f6a01").apply { mkdirs() }
        source.media.indices.forEach { File(generation, "$it.png").writeText("bytes") }
        folder.resolve("manifest.json").writeText(golden().replace(GENERATION, jsonPath(generation)))

        val store = OfflineMediaStore(directory)
        val loaded = requireNotNull(store.find(source.id))
        assertEquals(source.media.indices.map { File(generation, "$it.png").absolutePath }, loaded.media.map { it.localPath })
        assertEquals(loaded.media.first(), loaded.full)
        assertEquals(source, store.withoutOfflineLocations(loaded))
        assertEquals(mapOf("codex:a" to setOf(source.id), "codex:b" to setOf(source.id)), store.snapshot.value!!.postsByOwner)
    }

    @Test
    fun `the version 3 manifest goldens pin every stored key`() {
        val generation = "/offline/8d4c1d1e"
        val offlineMedia = source.media.mapIndexed { index, ref -> ref.copy(localPath = "$generation/$index.png") }
        val offline = source.copy(preview = offlineMedia[0], full = offlineMedia[0], media = offlineMedia)
        assertStoredFormat(
            golden("kotlinx-full.json") to fullManifest(),
            golden("v3.json").replace(GENERATION, generation) to OfflineManifest(
                3, PostStorageCodec.encode(offline), PostStorageCodec.encode(source), listOf("codex:a", "codex:b"), listOf(5L, 5L),
            ),
            golden("kotlinx-gallery.json") to galleryManifest(),
            golden("kotlinx-video.json") to videoManifest(),
            golden("kotlinx-labelled.json") to labelledManifest(),
            golden("kotlinx-stand-in.json") to standInManifest(),
            golden("kotlinx-page-size.json") to pageSizeManifest(),
            golden("kotlinx-series-tag.json") to seriesTagManifest(),
            golden("kotlinx-animated-cover.json") to animatedCoverManifest(),
        )
    }

    private fun galleryManifest(): OfflineManifest {
        val gallery = PostStorageCodec.encode(
            Post(
                id = PostId(SourceKey.NHENTAI, "7"),
                preview = ImageRef("https://example.test/7-thumb.jpg", null, "image/jpeg"),
                full = null, media = emptyList(), pageUrl = "https://example.test/g/7", width = null, height = null,
                canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
                title = "Gallery", galleryLengthUnknown = true,
            ),
        )
        return OfflineManifest(3, gallery, gallery, listOf("codex:a"), emptyList())
    }

    private fun seriesTagManifest(): OfflineManifest {
        val post = PostStorageCodec.encode(
            Post(
                id = PostId(SourceKey.DANBOORU, "8"),
                preview = ImageRef("https://example.test/8.jpg", null, "image/jpeg"),
                full = null, media = emptyList(), pageUrl = "https://example.test/posts/8", width = null, height = null,
                canonicalTags = listOf("chainsaw_man"), rawTags = listOf("chainsaw_man"), authorName = null, createdAtEpochMs = null,
                taxonomy = listOf(PostTaxonomyTerm("chainsaw_man", namesSeries = true)),
            ),
        )
        return OfflineManifest(3, post, post, listOf("codex:a"), emptyList())
    }

    private fun labelledManifest(): OfflineManifest {
        val episode = PostStorageCodec.encode(
            Post(
                id = PostId(SourceKey.NHENTAI, "11"),
                preview = ImageRef("https://example.test/11.jpg", null, "image/jpeg"),
                full = null,
                media = listOf(
                    ImageRef(null, "/offline/0.m3u8", "application/vnd.apple.mpegurl", label = "1080p"),
                    ImageRef(null, "/offline/1.vtt", "text/vtt", label = "en"),
                ),
                pageUrl = "https://example.test/e/11", width = null, height = null,
                canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
                title = "Episode",
            ),
        )
        return OfflineManifest(3, episode, episode, listOf("codex:a"), listOf(5L, 5L))
    }

    private fun standInManifest(): OfflineManifest {
        val listing = PostStorageCodec.encode(
            Post(
                id = PostId(SourceKey.RULE34VIDEO, "12"),
                preview = ImageRef("https://example.test/12.jpg", null, "image/jpeg"),
                full = null, media = listOf(ImageRef("https://example.test/12-preview.mp4", null, "video/mp4", isStandIn = true)),
                pageUrl = "https://example.test/video/12/", width = null, height = null,
                canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
                title = "Stand-in", isVideo = true,
            ),
        )
        return OfflineManifest(3, listing, listing, listOf("codex:a"), emptyList())
    }

    private fun pageSizeManifest(): OfflineManifest {
        val sized = PostStorageCodec.encode(
            Post(
                id = PostId(SourceKey.NHENTAI, "14"),
                preview = ImageRef("https://example.test/14.jpg", null, "image/jpeg"),
                full = null, media = listOf(ImageRef("https://example.test/14/1.webp", null, "image/webp", width = 1280, height = 1810)),
                pageUrl = "https://example.test/g/14", width = null, height = null,
                canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
                title = "Sized pages",
            ),
        )
        return OfflineManifest(3, sized, sized, listOf("codex:a"), emptyList())
    }

    private fun animatedCoverManifest(): OfflineManifest {
        val cover = PostStorageCodec.encode(
            Post(
                id = PostId(SourceKey.HITOMI, "13"),
                preview = ImageRef(
                    "https://example.test/13.gif", null, "image/gif",
                    isAnimated = true, thumbnailUrl = "https://example.test/13-thumb.webp",
                ),
                full = null, media = emptyList(), pageUrl = "https://example.test/g/13", width = null, height = null,
                canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
                title = "Animated cover",
            ),
        )
        return OfflineManifest(3, cover, cover, listOf("codex:a"), emptyList())
    }

    private fun videoManifest(): OfflineManifest {
        val video = PostStorageCodec.encode(
            Post(
                id = PostId(SourceKey.RULE34VIDEO, "9"),
                preview = ImageRef("https://example.test/9.jpg", null, "image/jpeg"),
                full = null, media = emptyList(), pageUrl = "https://example.test/video/9/", width = null, height = null,
                canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
                title = "Video", isVideo = true,
            ),
        )
        return OfflineManifest(3, video, video, listOf("codex:a"), emptyList())
    }

    private fun fullManifest(): OfflineManifest {
        val variant = VideoVariant("https://example.test/42-720.mp4", height = 720, original = true, mime = "video/mp4")
        val full = source.copy(
            preview = source.preview.copy(localPath = "/offline/thumb.jpg"),
            full = source.full?.copy(localPath = "/offline/full.mp4"),
            media = source.media.map { it.copy(localPath = "/offline/${it.url?.substringAfterLast('/')}", videoVariants = listOf(variant)) },
            durationMs = 4_500L,
            contentHash = "0123456789abcdef0123456789abcdef",
        )
        return OfflineManifest(
            3,
            PostStorageCodec.encode(full.copy(preview = full.media[0], full = full.media[0])),
            PostStorageCodec.encode(full),
            listOf("codex:a"),
            listOf(5L, 5L),
        )
    }

    private fun jsonPath(file: File) = file.absolutePath.replace("\\", "\\\\")

    private fun golden(name: String = "v3.json"): String =
        checkNotNull(javaClass.classLoader.getResource("golden/offline-manifest/$name")) { "Missing golden" }.readText().trimEnd()

    private companion object {
        const val GENERATION = "\$GENERATION"
        const val FOLDER = "085f8d98b58407021b860be805e79130750967159f5f9b05b3e1b8ea48ecf801"
        val creator = CreatorProfile(SourceKey.PIXIV, "Artist", "7", "https://www.pixiv.net/users/7", "user:7")
        val source = Post(
            id = PostId(SourceKey.PIXIV, "42"),
            preview = ImageRef("https://example.test/42-thumb.jpg", null, "image/jpeg", progressiveUrls = listOf("https://example.test/42-small.jpg")),
            full = ImageRef(
                "https://example.test/42-p0.png", null, "image/png",
                videoVariants = listOf(VideoVariant("https://example.test/42-480.mp4", height = 480, mime = "video/mp4")),
            ),
            media = listOf(
                ImageRef("https://example.test/42-p0.png", null, "image/png", fallbackUrls = listOf("https://mirror.test/42-p0.png")),
                ImageRef("https://example.test/42-p1.png", null, "image/png", thumbnailUrl = "https://example.test/42-p1-thumb.jpg"),
            ),
            pageUrl = "https://www.pixiv.net/artworks/42",
            width = 1200,
            height = 1600,
            canonicalTags = listOf("cat"),
            rawTags = listOf("cat", "猫"),
            authorName = "Artist",
            createdAtEpochMs = 1_700_000_000_000L,
            title = "Cat & <friends>",
            creatorProfile = creator,
            durationMs = null,
            mediaCount = 2,
            taxonomy = listOf(PostTaxonomyTerm("cat", SearchFacet.TAG, "general", 12, translation = "neko")),
            creatorProfiles = listOf(creator),
        )
    }
}
